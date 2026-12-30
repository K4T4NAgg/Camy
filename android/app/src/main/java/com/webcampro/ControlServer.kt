package com.webcampro

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class Auth(private val pin: String) {
    // Un fallo frena a todos durante 1 s, para dificultar que adivinen el PIN.
    @Synchronized
    fun check(candidate: String?): Boolean {
        val ok = candidate != null && MessageDigest.isEqual(candidate.toByteArray(), pin.toByteArray())
        if (!ok) Thread.sleep(1000)
        return ok
    }
}

fun readLine(input: InputStream, max: Int = 4096): String? {
    val line = ByteArrayOutputStream()
    while (line.size() < max) {
        val b = input.read()
        if (b == -1) return null
        if (b == '\n'.code) return line.toString("UTF-8")
        line.write(b)
    }
    return null
}

class ControlServer(port: Int, private val auth: Auth, private val camera: CameraController) {
    private val server = ServerSocket(port)
    private val clients = CopyOnWriteArrayList<Socket>()

    fun start() = thread(name = "control-accept") {
        while (!server.isClosed) {
            try {
                val socket = server.accept()
                clients.add(socket)
                thread(name = "control-client") { serve(socket) }
            } catch (_: Exception) { }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 5000
            val input = socket.getInputStream()
            val out = socket.getOutputStream()
            fun reply(json: JSONObject) = out.write((json.toString() + "\n").toByteArray())

            val hello = JSONObject(readLine(input) ?: return)
            if (!auth.check(hello.optString("pin"))) {
                reply(JSONObject().put("ok", false).put("error", "PIN incorrecto"))
                return
            }
            reply(JSONObject().put("ok", true))
            socket.soTimeout = 0

            while (true) {
                val line = readLine(input) ?: break
                val answer = try {
                    handle(JSONObject(line))
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message)
                }
                reply(answer)
            }
        } catch (_: Exception) {
        } finally {
            clients.remove(socket)
            socket.close()
        }
    }

    private fun handle(msg: JSONObject): JSONObject {
        val ok = JSONObject().put("ok", true)
        when (msg.getString("cmd")) {
            "ping" -> {}
            "get_caps" -> ok.put("caps", camera.capabilities())
            "set_camera" -> ok.put("ok", camera.switchTo(msg.getString("id")))
            "zoom" -> camera.setZoom(msg.getDouble("value").toFloat())
            "focus" -> camera.setFocus(msg.getBoolean("auto"), msg.optDouble("value", 0.0).toFloat())
            "exposure" -> camera.setExposure(msg.getInt("value"))
            "torch" -> camera.setTorch(msg.getBoolean("on"))
            else -> ok.put("ok", false).put("error", "comando desconocido")
        }
        return ok
    }

    fun stop() {
        server.close()
        clients.forEach { it.close() }
    }
}
