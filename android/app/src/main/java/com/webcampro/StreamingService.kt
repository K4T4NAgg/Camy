package com.webcampro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class StreamingService : Service() {
    companion object {
        @Volatile var status = "Detenido"
    }

    private var camera: CameraController? = null
    private var encoder: VideoEncoder? = null
    private var video: VideoServer? = null
    private var control: ControlServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (camera != null) return START_NOT_STICKY
        val pin = intent?.getStringExtra("pin") ?: run { stopSelf(); return START_NOT_STICKY }
        try {
            showNotification()
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "webcampro:stream")
                .apply { acquire() }
            val auth = Auth(pin)
            val cam = CameraController(this)
            camera = cam
            val server = VideoServer(5000, auth) { encoder?.requestKeyFrame() }
            video = server
            val enc = VideoEncoder.create(cam.preferredFps()) { data, key -> server.send(data, key) }
            encoder = enc
            server.config = { enc.config }
            server.start()
            control = ControlServer(5001, auth, cam).also { it.start() }
            cam.start(enc.surface)
            status = "Transmitiendo 1920x1080 a ${enc.fps} fps"
        } catch (e: Exception) {
            status = "Error: ${e.message}"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("stream", "Cámara activa", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, "stream")
            .setContentTitle("WebcamPro usando la cámara")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onDestroy() {
        control?.stop()
        video?.stop()
        camera?.stop()
        encoder?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        if (!status.startsWith("Error")) status = "Detenido"
        super.onDestroy()
    }
}
