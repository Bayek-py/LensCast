package com.phonecam.app.server

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.phonecam.app.MainActivity
import com.phonecam.app.PhoneCamApp
import java.io.IOException

class StreamingService : Service() {

    companion object {
        const val ACTION_STOP = "com.phonecam.app.STOP_STREAMING"
        private const val TAG = "StreamingService"
    }

    private val binder = LocalBinder()
    var server: MjpegServer? = null
        private set

    private var _pairingCode: String = ""

    fun getPairingCode(): String = _pairingCode

    fun setPcToken(token: String) {
        server?.pcToken = token
    }

    inner class LocalBinder : Binder() {
        fun getService(): StreamingService = this@StreamingService
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        // Generate a stable pairing code for this streaming session
        _pairingCode = (10000..99999).random().toString()

        // Create server early so it's ready before onBind/onServiceConnected
        try {
            server = MjpegServer(MjpegServer.DEFAULT_PORT).also {
                it.pairingCode = _pairingCode
                it.start()
            }
        } catch (e: IOException) {
            Log.e(TAG, "Port ${MjpegServer.DEFAULT_PORT} already in use", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            server?.stop()
            server = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        // Server already created in onCreate; just ensure foreground
        startForeground(1, buildNotification())
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val openApp = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, StreamingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, PhoneCamApp.CHANNEL_ID)
            .setContentTitle("LensCast")
            .setContentText("Camera is streaming")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }
}
