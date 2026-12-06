package com.marwadi.smartaccidentdetection.service

import android.content.Context
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import android.app.NotificationManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** The countdown belongs to the alert, so navigating away does not abandon it. */
object SosSession {
    data class Event(val id: String, val impact: Float, val practice: Boolean,
        val deadline: Long, val remaining: Int, val dispatching: Boolean = false,
        val result: SosDispatchResult? = null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow<Event?>(null)
    val state = mutable.asStateFlow()
    private var timer: Job? = null
    private var vibrator: Vibrator? = null

    fun start(context: Context, impact: Float, practice: Boolean): Event {
        mutable.value?.takeIf { it.result == null }?.let { active ->
            if (!active.practice || practice) return active
            timer?.cancel()
            silence(active.id)
        }
        val app = context.applicationContext
        val prefs = AppPreferences(app)
        val deadline = SystemClock.elapsedRealtime() + prefs.countdownSeconds * 1000L
        val event = Event(UUID.randomUUID().toString(), impact, practice, deadline, prefs.countdownSeconds)
        mutable.value = event
        if (!practice) runCatching {
            androidx.core.content.ContextCompat.startForegroundService(app,
                android.content.Intent(app, SosKeepAliveService::class.java))
        }
        if (prefs.isSirenEnabled) SosAlarmController.start(app, prefs.sosSoundChoice, event.id)
        @Suppress("DEPRECATION")
        vibrator = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 300, 600, 700), 0)) }
        timer = scope.launch {
            val tracking = if (practice) null else launch {
                SosLocationProvider.updates(app).catch { e -> android.util.Log.w("SOS", "Location updates interrupted", e) }
                    .collect { /* Updates are cached by the provider for dispatch. */ }
            }
            while (SystemClock.elapsedRealtime() < deadline) {
                mutable.value = event.copy(remaining = SosSafety.secondsRemaining(deadline, SystemClock.elapsedRealtime()))
                delay(200)
            }
            tracking?.cancel()
            silence(event.id)
            mutable.value = event.copy(remaining = 0, dispatching = true)
            val result = SosDispatcher(app).dispatchSos(impact, practice)
            if (mutable.value?.id == event.id) mutable.value = event.copy(remaining = 0, result = result)
            app.getSystemService(NotificationManager::class.java).cancel(1003)
        }
        return event
    }

    fun cancel(context: Context, id: String): Boolean {
        val event = mutable.value ?: return false
        if (event.id != id || event.dispatching || event.result != null) return false
        timer?.cancel()
        silence(id)
        mutable.value = null
        val app = context.applicationContext
        app.getSystemService(NotificationManager::class.java).cancel(1003)
        scope.launch(Dispatchers.IO) {
            AppDatabase.getDatabase(app).accidentDao().insertRecord(AccidentRecord(
                latitude = 0.0, longitude = 0.0, address = "Cancelled before SOS dispatch",
                impactGForce = event.impact, status = "Cancelled by User", cancelReason = "User confirmed safe"))
        }
        return true
    }
    private fun silence(id: String) {
        SosAlarmController.stop(id)
        runCatching { vibrator?.cancel() }
    }
}
