package com.marwadi.smartaccidentdetection.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/**
 * The Guardian Timer: "if I have not checked in within N minutes, alert my
 * contacts". Armed before a walk home, a solo ride, or any trip where nobody
 * would notice you had stopped moving.
 *
 * Built on [AlarmManager] rather than a foreground service, for two reasons.
 * An exact alarm survives the app's process being killed, which a service does
 * not reliably do; and a timer that uses no location while counting has no
 * honest Android 14 `foregroundServiceType` to declare.
 *
 * On expiry it hands off to [SosSession], so the user still gets the normal
 * cancellable countdown and the single existing dispatch path — the same one
 * crash detection uses. The timer never sends anything itself.
 *
 * **Limitation:** Android can refuse or defer exact alarms. When
 * [AlarmManager.canScheduleExactAlarms] is false the alarm falls back to an
 * inexact window and may fire late, so this is a best-effort reminder, not a
 * guarantee. [armedPreciselyOrNull] reports which kind was scheduled so the UI
 * can say so plainly.
 */
object GuardianTimerManager {

    const val ACTION_EXPIRED = "com.marwadi.smartaccidentdetection.GUARDIAN_EXPIRED"
    const val ACTION_SAFE = "com.marwadi.smartaccidentdetection.GUARDIAN_SAFE"
    const val NOTIFICATION_ID = 2101

    private const val REQUEST_ALARM = 71
    private const val REQUEST_SAFE = 72
    private const val REQUEST_OPEN = 73

    /** Inexact fallback window. */
    private val FALLBACK_WINDOW_MS = TimeUnit.MINUTES.toMillis(1)

    data class State(
        val armed: Boolean = false,
        val deadlineMillis: Long = 0L,
        /** False when the OS only allowed an inexact alarm. */
        val exact: Boolean = true
    ) {
        fun remainingMillis(now: Long = System.currentTimeMillis()): Long =
            (deadlineMillis - now).coerceAtLeast(0L)
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private var lastArmWasExact = true

    /** Null when disarmed; otherwise whether the scheduled alarm is exact. */
    fun armedPreciselyOrNull(): Boolean? =
        if (mutableState.value.armed) lastArmWasExact else null

    /** Re-reads the persisted deadline. Call on app start and when a screen opens. */
    fun refresh(context: Context) {
        val prefs = AppPreferences(context)
        val deadline = prefs.guardianDeadlineMillis
        val armed = deadline > System.currentTimeMillis()
        if (!armed && deadline != 0L) {
            // Deadline is in the past: either it fired, or the device was off
            // when it should have. Clear it rather than leave a stale timer.
            prefs.guardianDeadlineMillis = 0L
        }
        mutableState.value = State(
            armed = armed,
            deadlineMillis = if (armed) deadline else 0L,
            exact = lastArmWasExact
        )
    }

    fun arm(context: Context, minutes: Int) {
        val app = context.applicationContext
        val prefs = AppPreferences(app)
        val safeMinutes = minutes.coerceIn(5, 480)
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(safeMinutes.toLong())

        prefs.guardianMinutes = safeMinutes
        prefs.guardianDeadlineMillis = deadline

        lastArmWasExact = schedule(app, deadline)
        mutableState.value = State(armed = true, deadlineMillis = deadline, exact = lastArmWasExact)
        postNotification(app, deadline)
    }

    /** Pushes the deadline out without restarting the window. */
    fun extend(context: Context, extraMinutes: Int) {
        val app = context.applicationContext
        val prefs = AppPreferences(app)
        val current = prefs.guardianDeadlineMillis
        if (current <= System.currentTimeMillis()) return
        val deadline = current + TimeUnit.MINUTES.toMillis(extraMinutes.toLong().coerceIn(1, 120))
        prefs.guardianDeadlineMillis = deadline
        lastArmWasExact = schedule(app, deadline)
        mutableState.value = State(armed = true, deadlineMillis = deadline, exact = lastArmWasExact)
        postNotification(app, deadline)
    }

    /** "I'm safe": cancels the alarm and clears the notification. */
    fun disarm(context: Context) {
        val app = context.applicationContext
        AppPreferences(app).guardianDeadlineMillis = 0L
        alarmManager(app)?.cancel(alarmIntent(app))
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        mutableState.value = State()
    }

    /**
     * Called by [GuardianTimerReceiver] when the window closes.
     * Starts the standard SOS countdown so the user can still cancel.
     */
    fun onExpired(context: Context) {
        val app = context.applicationContext
        AppPreferences(app).guardianDeadlineMillis = 0L
        mutableState.value = State()
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** @return true if an exact alarm was accepted. */
    private fun schedule(context: Context, deadlineMillis: Long): Boolean {
        val manager = alarmManager(context) ?: return false
        val operation = alarmIntent(context)
        val canBeExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }
        return try {
            if (canBeExact) {
                // allowWhileIdle so Doze does not hold the alert until the next
                // maintenance window, which could be a long time.
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, deadlineMillis, operation
                )
                true
            } else {
                manager.setWindow(
                    AlarmManager.RTC_WAKEUP, deadlineMillis, FALLBACK_WINDOW_MS, operation
                )
                false
            }
        } catch (_: SecurityException) {
            // Exact-alarm permission revoked between the check and the call.
            runCatching {
                manager.setWindow(
                    AlarmManager.RTC_WAKEUP, deadlineMillis, FALLBACK_WINDOW_MS, operation
                )
            }
            false
        }
    }

    private fun alarmManager(context: Context): AlarmManager? =
        context.getSystemService(AlarmManager::class.java)

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_ALARM,
        Intent(context, GuardianTimerReceiver::class.java).setAction(ACTION_EXPIRED),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun postNotification(context: Context, deadlineMillis: Long) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(context, deadlineMillis)) }
    }

    private fun buildNotification(context: Context, deadlineMillis: Long): Notification {
        val safe = PendingIntent.getBroadcast(
            context,
            REQUEST_SAFE,
            Intent(context, GuardianTimerReceiver::class.java).setAction(ACTION_SAFE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, com.marwadi.smartaccidentdetection.ui.guardian.GuardianTimerActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val minutesLeft = ((deadlineMillis - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0L).toInt()
        return NotificationCompat.Builder(context, SmartAccidentApp.CHANNEL_PROTECTION_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(context.getString(R.string.guardian_notification_title))
            .setContentText(
                context.resources.getQuantityString(
                    R.plurals.guardian_notification_text, minutesLeft, minutesLeft
                )
            )
            // A countdown on the notification so the user can see the window
            // closing without opening the app.
            .setUsesChronometer(true)
            .setWhen(deadlineMillis)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(R.drawable.ic_shield, context.getString(R.string.guardian_safe_action), safe)
            .build()
    }
}
