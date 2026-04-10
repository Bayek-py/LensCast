package com.phonecam.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.phonecam.app.camera.CameraStreamManager
import com.phonecam.app.server.MjpegServer
import com.phonecam.app.server.StreamingService
import com.phonecam.app.ui.screens.CameraScreen
import com.phonecam.app.ui.theme.PhoneCamTheme

class MainActivity : ComponentActivity() {

    private lateinit var cameraManager: CameraStreamManager
    private var streamingService: StreamingService? = null
    private var serviceBound = false
    var permissionsGranted by mutableStateOf(false)
        private set
    private var pairingCode by mutableStateOf("")

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val localBinder = binder as StreamingService.LocalBinder
            streamingService = localBinder.getService()
            serviceBound = true
            pairingCode = localBinder.getService().getPairingCode()
            cameraManager.onFrameAvailable = { jpeg ->
                streamingService?.server?.pushFrame(jpeg)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            streamingService = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionsGranted = results.all { it.value }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        cameraManager = CameraStreamManager(this)

        setContent {
            PhoneCamTheme {
                CameraScreen(
                    cameraManager = cameraManager,
                    lifecycleOwner = this,
                    permissionsGranted = permissionsGranted,
                    onStartStreaming = ::startStreaming,
                    onStopStreaming = ::stopStreaming,
                    getClientCount = { streamingService?.server?.clientCount ?: 0 },
                    isStreaming = { streamingService?.server?.isStreaming == true },
                    pairingCode = pairingCode,
                    onPcTokenScanned = { token ->
                        streamingService?.setPcToken(token)
                    }
                )
            }
        }

        requestPermissions()
    }

    private fun requestPermissions() {
        val needed = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val notGranted = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (notGranted.isEmpty()) {
            permissionsGranted = true
        } else {
            permissionLauncher.launch(notGranted.toTypedArray())
        }
    }

    private fun startStreaming() {
        val intent = Intent(this, StreamingService::class.java).apply {
            putExtra("port", MjpegServer.DEFAULT_PORT)
        }
        startForegroundService(intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun stopStreaming() {
        cameraManager.onFrameAvailable = null
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        stopService(Intent(this, StreamingService::class.java))
        streamingService = null
        pairingCode = ""
    }

    override fun onDestroy() {
        stopStreaming()
        cameraManager.stop()
        super.onDestroy()
    }
}
