package com.agyremote.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class AgyRemoteApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val keepAliveChannel = NotificationChannel(
            CHANNEL_KEEP_ALIVE,
            getString(R.string.channel_keepalive_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_keepalive_desc)
            setShowBadge(false)
        }

        val approvalChannel = NotificationChannel(
            CHANNEL_APPROVALS,
            getString(R.string.channel_approval_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_approval_desc)
            enableVibration(true)
        }

        val completionChannel = NotificationChannel(
            CHANNEL_COMPLETIONS,
            getString(R.string.channel_completion_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.channel_completion_desc)
        }

        manager.createNotificationChannels(
            listOf(keepAliveChannel, approvalChannel, completionChannel)
        )
    }

    companion object {
        const val CHANNEL_KEEP_ALIVE = "agy_keep_alive"
        const val CHANNEL_APPROVALS = "agy_approvals"
        const val CHANNEL_COMPLETIONS = "agy_completions"
    }
}
