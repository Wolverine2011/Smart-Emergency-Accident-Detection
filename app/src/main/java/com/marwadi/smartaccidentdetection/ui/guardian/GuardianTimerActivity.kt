package com.marwadi.smartaccidentdetection.ui.guardian

import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.ActivityGuardianTimerBinding
import com.marwadi.smartaccidentdetection.service.GuardianTimerManager
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Arm, extend and cancel the Guardian Timer.
 *
 * The screen only drives [GuardianTimerManager]; it holds no timing state of
 * its own, so closing it does not disturb an armed timer.
 */
class GuardianTimerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGuardianTimerBinding
    private lateinit var prefs: AppPreferences

    /** Window length the ring is drawn against, so it drains proportionally. */
    private var armedWindowMillis = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityGuardianTimerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = AppPreferences(this)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.guardianScroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        binding.toggleGuardianDuration.check(segmentFor(prefs.guardianMinutes))
        binding.toggleGuardianDuration.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val minutes = minutesFor(checkedId)
            prefs.guardianMinutes = minutes
            if (!GuardianTimerManager.state.value.armed) renderIdle(minutes)
        }

        binding.btnGuardianArm.setOnClickListener { onArmOrDisarm() }
        binding.btnGuardianExtend.setOnClickListener {
            GuardianTimerManager.extend(this, EXTEND_MINUTES)
            armedWindowMillis += TimeUnit.MINUTES.toMillis(EXTEND_MINUTES.toLong())
        }
        binding.btnGuardianClose.setOnClickListener { finish() }

        listOf(binding.btnGuardianArm, binding.btnGuardianExtend, binding.btnGuardianClose)
            .forEach { it.springPress() }
        binding.guardianContent.staggerIn()

        GuardianTimerManager.refresh(this)
        observeState()
        startTicker()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                GuardianTimerManager.state.collect { state ->
                    if (state.armed) {
                        if (armedWindowMillis <= 0L) {
                            // Re-entering the screen with a timer already running:
                            // fall back to the configured window for the ring scale.
                            armedWindowMillis = TimeUnit.MINUTES
                                .toMillis(prefs.guardianMinutes.toLong())
                                .coerceAtLeast(state.remainingMillis())
                        }
                        renderArmed(state)
                    } else {
                        armedWindowMillis = 0L
                        renderIdle(prefs.guardianMinutes)
                    }
                }
            }
        }
    }

    /** Repaints the remaining time once a second while armed. */
    private fun startTicker() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    val state = GuardianTimerManager.state.value
                    if (state.armed) {
                        renderArmed(state)
                        if (state.remainingMillis() == 0L) GuardianTimerManager.refresh(
                            this@GuardianTimerActivity
                        )
                    }
                    delay(1_000)
                }
            }
        }
    }

    private fun onArmOrDisarm() {
        if (GuardianTimerManager.state.value.armed) {
            GuardianTimerManager.disarm(this)
            return
        }
        // Arming with nobody to alert would be a silent no-op at expiry.
        lifecycleScope.launch {
            val hasContacts = withContext(Dispatchers.IO) {
                runCatching {
                    AppDatabase.getDatabase(this@GuardianTimerActivity)
                        .contactDao().getActiveContacts().isNotEmpty()
                }.getOrDefault(false)
            }
            if (!hasContacts) {
                MaterialAlertDialogBuilder(this@GuardianTimerActivity)
                    .setTitle(R.string.guardian_title)
                    .setMessage(R.string.guardian_needs_contacts)
                    .setPositiveButton(R.string.summary_done, null)
                    .show()
                return@launch
            }
            val minutes = prefs.guardianMinutes
            armedWindowMillis = TimeUnit.MINUTES.toMillis(minutes.toLong())
            GuardianTimerManager.arm(this@GuardianTimerActivity, minutes)
        }
    }

    private fun renderIdle(minutes: Int) {
        binding.tvGuardianStateLabel.text = getString(R.string.guardian_idle_state)
        binding.tvGuardianRemaining.text = minutes.toString()
        binding.tvGuardianUnit.text = resources.getQuantityString(
            R.plurals.guardian_minutes_unit, minutes, minutes
        )
        binding.guardianRing.setTotalSeconds(SEGMENTS_IN_RING)
        binding.guardianRing.setFraction(1f, animate = false)
        binding.btnGuardianArm.text = getString(R.string.guardian_arm)
        binding.btnGuardianExtend.visibility = View.GONE
        binding.cardGuardianDuration.visibility = View.VISIBLE
        binding.tvGuardianNote.text = getString(R.string.guardian_exact_note)
    }

    private fun renderArmed(state: GuardianTimerManager.State) {
        val remaining = state.remainingMillis()
        binding.tvGuardianStateLabel.text = getString(R.string.guardian_armed_state)
        binding.tvGuardianRemaining.text = formatClock(remaining)
        binding.tvGuardianUnit.text = getString(R.string.guardian_remaining_unit)
        binding.guardianRing.setTotalSeconds(SEGMENTS_IN_RING)
        val window = armedWindowMillis.coerceAtLeast(1L)
        binding.guardianRing.setFraction((remaining.toFloat() / window).coerceIn(0f, 1f))
        binding.btnGuardianArm.text = getString(R.string.guardian_safe)
        binding.btnGuardianExtend.visibility = View.VISIBLE
        // Changing the window while armed would be ambiguous; hide the picker.
        binding.cardGuardianDuration.visibility = View.GONE
        binding.tvGuardianNote.text = if (state.exact) {
            getString(R.string.guardian_exact_note)
        } else {
            getString(R.string.guardian_inexact_warning)
        }
    }

    /** `h:mm` past an hour, otherwise plain minutes. */
    private fun formatClock(millis: Long): String {
        val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(millis)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) {
            String.format(java.util.Locale.US, "%d:%02d", hours, minutes)
        } else {
            // Round up, so "0" never shows while the timer is still running.
            (totalMinutes + if (millis % 60_000L > 0) 1 else 0).coerceAtLeast(0).toString()
        }
    }

    private fun segmentFor(minutes: Int): Int = when (minutes) {
        15 -> R.id.btnGuardian15
        60 -> R.id.btnGuardian60
        120 -> R.id.btnGuardian120
        else -> R.id.btnGuardian30
    }

    private fun minutesFor(checkedId: Int): Int = when (checkedId) {
        R.id.btnGuardian15 -> 15
        R.id.btnGuardian60 -> 60
        R.id.btnGuardian120 -> 120
        else -> 30
    }

    private companion object {
        const val EXTEND_MINUTES = 10

        /** Tick marks on the ring; the window is minutes, not seconds. */
        const val SEGMENTS_IN_RING = 30
    }
}
