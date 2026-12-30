package com.webcampro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var info: TextView
    private lateinit var pin: String

    private val refresh = object : Runnable {
        override fun run() {
            info.text = "PIN: $pin\n\nIP Wi-Fi:\n${addresses()}\n\n${StreamingService.status}"
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        info = findViewById(R.id.info)
        pin = loadPin()
        findViewById<Button>(R.id.start).setOnClickListener { requestAndStart() }
        findViewById<Button>(R.id.stop).setOnClickListener {
            stopService(Intent(this, StreamingService::class.java))
        }
    }

    override fun onResume() { super.onResume(); refresh.run() }

    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private fun loadPin(): String {
        val prefs = getSharedPreferences("webcam", Context.MODE_PRIVATE)
        prefs.getString("pin", null)?.let { return it }
        val created = (100000 + SecureRandom().nextInt(900000)).toString()
        prefs.edit().putString("pin", created).apply()
        return created
    }

    private fun requestAndStart() {
        val wanted = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) start() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
    }

    private fun start() {
        startForegroundService(Intent(this, StreamingService::class.java).putExtra("pin", pin))
    }

    private fun addresses(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .joinToString("\n") { it.hostAddress ?: "" }
    } catch (e: Exception) { "no disponible" }
}
