package com.marwadi.smartaccidentdetection.ui.sos

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import com.marwadi.smartaccidentdetection.databinding.ActivitySosCountdownBinding
import com.marwadi.smartaccidentdetection.service.SosSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

class SosCountdownActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_G_FORCE = "extra_g_force"
        const val EXTRA_LATITUDE = "extra_latitude"
        const val EXTRA_LONGITUDE = "extra_longitude"
        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_IS_SIMULATION = "extra_is_simulation"
    }
    private lateinit var binding: ActivitySosCountdownBinding
    private var eventId = ""
    private var glow: ObjectAnimator? = null
    private var previousSeconds = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivitySosCountdownBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val savedId = savedInstanceState?.getString("event")
        val active = SosSession.state.value
        val requestedId = intent.getStringExtra("sos_event_id")
        if (requestedId != null && (requestedId != active?.id || active?.result != null)) { finish(); return }
        // Recreated screens must never start a second emergency.
        if (savedId != null && active?.id != savedId) { finish(); return }
        val event = if (active != null && (active.result == null || savedId == active.id)) active
            else SosSession.start(this, intent.getFloatExtra(EXTRA_G_FORCE, 0f),
                intent.getBooleanExtra(EXTRA_IS_SIMULATION, false))
        eventId = event.id
        binding.tvImpactGForce.text = if (event.impact > 0) String.format(Locale.US, "Possible impact: %.1fG", event.impact) else "Manual SOS"
        binding.tvLocationDisplay.text = "A fresh GPS fix is requested when the countdown ends."
        lifecycleScope.launch {
            AppDatabase.getDatabase(this@SosCountdownActivity).contactDao().getActiveContacts().let {
                binding.tvContactsTarget.text = if (event.practice) "Practice only • no messages or calls"
                    else "${it.size} enabled emergency contacts"
            }
        }
        binding.btnCancelSos.setOnClickListener { cancelOrClose() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = cancelOrClose()
        })
        lifecycleScope.launch {
            SosSession.state.collect { current ->
                if (current == null || current.id != eventId) { finish(); return@collect }
                binding.tvCountdownNumber.text = current.remaining.toString()
                if (previousSeconds != current.remaining && current.result == null) {
                    previousSeconds = current.remaining
                    binding.tvCountdownNumber.scaleX = 1.08f
                    binding.tvCountdownNumber.scaleY = 1.08f
                    binding.tvCountdownNumber.animate().scaleX(1f).scaleY(1f).setDuration(300).start()
                }
                when {
                    current.result != null -> {
                        glow?.cancel()
                        val result = current.result
                        binding.tvSosTitle.text = if (result.isSimulation) "Practice complete"
                            else if (result.contactsSent > 0) "SOS submitted" else "Check SOS status"
                        binding.tvSosSubtitle.text = result.summary()
                        binding.tvLocationDisplay.text = result.location?.description() ?: "No verified GPS location"
                        binding.btnCancelSos.text = "Done"
                    }
                    current.dispatching -> {
                        binding.tvSosTitle.text = if (current.practice) "Finishing practice…" else "Sending SOS…"
                        binding.tvSosSubtitle.text = if (current.practice) "No texts or calls will be made."
                            else "Getting a fresh GPS fix. Your phone will request the contact call and confirm SMS submission."
                        binding.btnCancelSos.text = "Call 108"
                    }
                    else -> {
                        binding.tvSosTitle.text = if (current.practice) "Practice SOS" else "Help is one countdown away"
                        binding.tvSosSubtitle.text = if (current.practice) "Try the alarm and cancel button. No one will be contacted."
                            else "We will text your location and request a call to your first emergency contact."
                        binding.btnCancelSos.text = "I’m safe • cancel SOS"
                    }
                }
            }
        }
    }
    private fun cancelOrClose() {
        val event = SosSession.state.value ?: run { finish(); return }
        if (event.result != null) { finish(); return }
        if (event.dispatching) {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:108")))
            return
        }
        // Cancellation takes effect immediately; a reason is optional.
        if (!SosSession.cancel(this, eventId)) return
        finish()
    }
    override fun onStart() {
        super.onStart()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        glow = ObjectAnimator.ofFloat(binding.viewSosGlowOuter, View.ALPHA, 0.18f, 0.45f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }
    override fun onStop() { glow?.cancel(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("event", eventId)
        super.onSaveInstanceState(outState)
    }
}

