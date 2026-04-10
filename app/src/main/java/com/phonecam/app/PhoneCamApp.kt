package com.phonecam.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class PhoneCamApp : Application() {

    companion object {
        const val CHANNEL_ID = "phonecam_streaming"
    }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Camera Streaming",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active while camera is streaming"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
