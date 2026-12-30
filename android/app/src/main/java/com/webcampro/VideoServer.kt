package com.webcampro

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class VideoServer(
    port: Int,
    private val auth: Auth,
    private val requestKeyFrame: () -> Unit
) {
    private class Client(val socket: Socket) {
        val queue = LinkedBlockingQueue<ByteArray>(30)
        @Volatile var needsKey = true
    }

    private val server = ServerSocket(port)
    @Volatile private var client: Client? = null
    var config: () -> ByteArray = { ByteArray(0) }

    fun start() = thread(name = "video-accept") {
        while (!server.isClosed) {
            try {
                val socket = server.accept()
                socket.soTimeout = 5000
                if (!auth.check(readLine(socket.getInputStream())?.trim())) {
                    socket.close()
                    continue
                }
                socket.tcpNoDelay = true
                client?.socket?.close()
                val next = Client(socket)
                client = next
                thread(name = "video-send") { write(next) }
                requestKeyFrame()
            } catch (_: Exception) { }
        }
    }

    private fun write(c: Client) {
        try {
            val out = c.socket.getOutputStream()
            while (!c.socket.isClosed) {
                c.queue.poll(500, TimeUnit.MILLISECONDS)?.let { out.write(it) }
            }
        } catch (_: Exception) {
        } finally {
            c.socket.close()
        }
    }

    // Nunca bloquea al codificador: si la red va lenta, descarta hasta el próximo keyframe.
    fun send(data: ByteArray, key: Boolean) {
        val c = client ?: return
        if (c.needsKey) {
            if (!key) return
            c.queue.clear()
            c.queue.offer(config())
            c.needsKey = false
        }
        if (!c.queue.offer(data)) {
            c.needsKey = true
            requestKeyFrame()
        }
    }

    fun stop() {
        server.close()
        client?.socket?.close()
    }
}
