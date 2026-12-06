package com.marwadi.smartaccidentdetection.service

import android.app.Service
import android.app.PendingIntent
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity
import kotlinx.coroutines.*

/** Keeps a user-started alert alive while its countdown and carrier callbacks run. */
class SosKeepAliveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 1005, Intent(this, SosCountdownActivity::class.java)
            .putExtra("sos_event_id", SosSession.state.value?.id ?: ""),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            startForeground(1005, NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
                .setSmallIcon(R.drawable.ic_warning).setContentTitle("SOS alert in progress")
                .setContentText("Countdown, location and emergency contact dispatch are active.")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build())
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:sos")
                .apply { acquire(120000) }
            scope.launch {
                SosSession.state.collect { if (it == null || it.result != null) stopSelf() }
            }
        } catch (_: Exception) { stopSelf() }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        scope.cancel()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }
}
