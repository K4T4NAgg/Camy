package com.webcampro

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import kotlin.concurrent.thread

class VideoEncoder private constructor(
    private val codec: MediaCodec,
    val surface: Surface,
    val fps: Int,
    private val onFrame: (ByteArray, Boolean) -> Unit
) {
    @Volatile var config = ByteArray(0)
        private set
    @Volatile private var running = true
    private val drain = thread(name = "encoder") { loop() }

    companion object {
        fun create(wanted: Int, onFrame: (ByteArray, Boolean) -> Unit): VideoEncoder =
            try {
                build(wanted, onFrame)
            } catch (e: Exception) {
                if (wanted == 30) throw e
                build(30, onFrame)
            }

        private fun build(fps: Int, onFrame: (ByteArray, Boolean) -> Unit): VideoEncoder {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, if (fps == 60) 12_000_000 else 8_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger("max-bframes", 0)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = codec.createInputSurface()
                codec.start()
                return VideoEncoder(codec, surface, fps, onFrame)
            } catch (e: Exception) {
                codec.release()
                throw e
            }
        }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            try {
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0) {
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buffer.get(data)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        config = data
                    } else {
                        onFrame(data, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                    }
                }
                codec.releaseOutputBuffer(index, false)
            } catch (e: IllegalStateException) {
                break
            }
        }
    }

    fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: IllegalStateException) { }
    }

    fun stop() {
        running = false
        drain.join(1000)
        try { codec.stop() } catch (_: IllegalStateException) { }
        codec.release()
        surface.release()
    }
}
