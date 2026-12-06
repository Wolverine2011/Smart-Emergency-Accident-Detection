package com.marwadi.smartaccidentdetection.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity

/**
 * Receives the Guardian Timer's alarm, and the "I'm safe" action from its
 * notification.
 *
 * When the window closes this does *not* send anything. It starts the normal
 * [SosSession] countdown and raises the same full-screen alert crash detection
 * uses, so the user still has their configured number of seconds to cancel.
 */
class GuardianTimerReceiver : BroadcastReceiver() {

    private companion object {
        const val SOS_NOTIFICATION_ID = 1003
        const val REQUEST_OPEN_COUNTDOWN = 9
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        when (intent?.action) {
            GuardianTimerManager.ACTION_SAFE -> GuardianTimerManager.disarm(app)
            GuardianTimerManager.ACTION_EXPIRED -> raiseMissedCheckIn(app)
        }
    }

    private fun raiseMissedCheckIn(context: Context) {
        GuardianTimerManager.onExpired(context)

        // An emergency already running takes precedence; never stack two.
        val existing = SosSession.state.value
        if (existing != null && !existing.practice && existing.result == null) return

        // impact = 0 marks this as a non-impact alert, exactly like a manual SOS,
        // so the outgoing message does not claim a crash was detected.
        val event = SosSession.start(context, impact = 0f, practice = false)

        val open = Intent(context, SosCountdownActivity::class.java).apply {
            putExtra("sos_event_id", event.id)
            putExtra(SosCountdownActivity.EXTRA_G_FORCE, 0f)
            putExtra(SosCountdownActivity.EXTRA_IS_SIMULATION, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            context, REQUEST_OPEN_COUNTDOWN, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val manager = context.getSystemService(NotificationManager::class.java)
        val builder = NotificationCompat.Builder(context, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
            .setSmallIcon(R.drawable.ic_warning)
            .setContentTitle(context.getString(R.string.guardian_missed_title))
            .setContentText(context.getString(R.string.guardian_missed_text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setTimeoutAfter((AppPreferences(context).countdownSeconds + 60) * 1000L)

        // Android 14 gates full-screen intents behind a per-app permission.
        if (manager != null && (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent())) {
            builder.setFullScreenIntent(pending, true)
        }
        runCatching { manager?.notify(SOS_NOTIFICATION_ID, builder.build()) }

        // Launching an activity from the background is restricted; only attempt
        // it when the app already has something on screen.
        if (SmartAccidentApp.visibleActivities > 0) {
            runCatching { context.startActivity(open) }
        }
    }
}
