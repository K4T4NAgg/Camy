package com.webcampro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.*
import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject

class CameraController(context: Context) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var generation = 0

    @Volatile private var cameraId = manager.cameraIdList.firstOrNull {
        chars(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    } ?: manager.cameraIdList.first()

    private var zoom = 1f
    private var autoFocus = true
    private var focus = 0f
    private var exposure = 0
    private var torch = false

    private fun chars(id: String) = manager.getCameraCharacteristics(id)

    private fun fpsFor(id: String): Int {
        val c = chars(id)
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val frame = map?.getOutputMinFrameDuration(MediaCodec::class.java, Size(1920, 1080)) ?: 0L
        val has60 = ranges?.any { it.upper == 60 } == true
        return if (has60 && frame in 1L..16_700_000L) 60 else 30
    }

    private fun fpsRange(id: String, fps: Int): Range<Int>? =
        chars(id).get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.filter { it.upper == fps }
            ?.maxByOrNull { it.lower }

    fun preferredFps() = fpsFor(cameraId)

    fun start(target: Surface) {
        surface = target
        handler.post { open() }
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        close()
        val current = generation
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (current != generation) { camera.close(); return }
                    device = camera
                    createSession(camera, current)
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    StreamingService.status = "Error de cámara $error"
                }
            }, handler)
        } catch (e: Exception) {
            StreamingService.status = "Error: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(camera: CameraDevice, current: Int) {
        val target = surface ?: return
        try {
            camera.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (current != generation) return
                    session = s
                    apply()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    StreamingService.status = "La cámara $cameraId no admite 1080p"
                }
            }, handler)
        } catch (e: Exception) {
            StreamingService.status = "Error: ${e.message}"
        }
    }

    private fun apply() {
        val camera = device ?: return
        val s = session ?: return
        val target = surface ?: return
        try {
            val c = chars(cameraId)
            val b = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(target)
            fpsRange(cameraId, fpsFor(cameraId))?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }

            val ratio = if (Build.VERSION.SDK_INT >= 30) c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
            if (Build.VERSION.SDK_INT >= 30 && ratio != null) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceIn(ratio.lower, ratio.upper))
            } else {
                c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { full ->
                    val z = zoom.coerceAtLeast(1f)
                    val w = (full.width() / z).toInt()
                    val h = (full.height() / z).toInt()
                    val x = (full.width() - w) / 2
                    val y = (full.height() - h) / 2
                    b.set(CaptureRequest.SCALER_CROP_REGION, Rect(x, y, x + w, y + h))
                }
            }

            val minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            if (autoFocus || minFocus == 0f) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            } else {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focus * minFocus)
            }

            c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let {
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure.coerceIn(it.lower, it.upper))
            }
            if (c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) {
                b.set(CaptureRequest.FLASH_MODE,
                    if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            }
            s.setRepeatingRequest(b.build(), null, handler)
        } catch (e: Exception) {
            StreamingService.status = "Error: ${e.message}"
        }
    }

    fun setZoom(value: Float) = handler.post { zoom = value; apply() }
    fun setFocus(auto: Boolean, value: Float) = handler.post {
        autoFocus = auto; focus = value.coerceIn(0f, 1f); apply()
    }
    fun setExposure(value: Int) = handler.post { exposure = value; apply() }
    fun setTorch(on: Boolean) = handler.post { torch = on; apply() }

    fun switchTo(id: String): Boolean {
        if (id !in manager.cameraIdList) return false
        handler.post {
            cameraId = id
            zoom = 1f; autoFocus = true; exposure = 0; torch = false
            open()
        }
        return true
    }

    fun capabilities(): JSONObject {
        val lenses = JSONArray()
        for (id in manager.cameraIdList) {
            val c = chars(id)
            val front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            val mm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            lenses.put(JSONObject().put("id", id)
                .put("name", "${if (front) "Frontal" else "Trasera"} $id (${mm} mm)"))
        }
        val c = chars(cameraId)
        val ratio = if (Build.VERSION.SDK_INT >= 30) c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        val maxZoom = ratio?.upper ?: c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        val ev = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        return JSONObject()
            .put("cameras", lenses)
            .put("camera", cameraId)
            .put("fps", fpsFor(cameraId))
            .put("zoom_min", (ratio?.lower ?: 1f).toDouble())
            .put("zoom_max", maxZoom.toDouble())
            .put("ev_min", ev?.lower ?: 0)
            .put("ev_max", ev?.upper ?: 0)
            .put("torch", c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)
            .put("manual_focus", (c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f)
    }

    private fun close() {
        generation++
        session?.close(); session = null
        device?.close(); device = null
    }

    fun stop() {
        handler.post { close() }
        thread.quitSafely()
        thread.join(2000)
    }
}
