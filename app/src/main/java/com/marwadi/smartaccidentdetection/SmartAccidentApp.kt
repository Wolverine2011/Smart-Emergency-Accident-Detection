package com.marwadi.smartaccidentdetection

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.app.Activity

class SmartAccidentApp : Application() {

    companion object {
        const val CHANNEL_PROTECTION_ID = "channel_accident_protection"
        const val CHANNEL_SOS_ALERT_ID = "channel_sos_emergency_alert"
        const val CHANNEL_LIVE_TRACKING_ID = "channel_live_tracking"
        lateinit var instance: SmartAccidentApp
            private set
        var visibleActivities = 0
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.marwadi.smartaccidentdetection.family.FamilyRepository.initialize(this)
        createNotificationChannels()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { visibleActivities++ }
            override fun onActivityStopped(activity: Activity) { visibleActivities = (visibleActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)

            // Low-priority ongoing notification for background monitoring service
            val protectionChannel = NotificationChannel(
                CHANNEL_PROTECTION_ID,
                "Accident Protection Status",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows persistent status while accident detection is active"
            }

            // High-priority emergency SOS channel with sound and vibration
            val sosChannel = NotificationChannel(
                CHANNEL_SOS_ALERT_ID,
                "Emergency SOS Alert",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Critical alerts triggered upon detecting a crash or emergency"
                enableVibration(true)
            }

            // Live tracking ongoing channel
            val liveTrackingChannel = NotificationChannel(
                CHANNEL_LIVE_TRACKING_ID,
                "Live Trip & Speed Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Real-time location and speed tracking notification"
            }

            notificationManager.createNotificationChannel(protectionChannel)
            notificationManager.createNotificationChannel(sosChannel)
            notificationManager.createNotificationChannel(liveTrackingChannel)
        }
    }
}
