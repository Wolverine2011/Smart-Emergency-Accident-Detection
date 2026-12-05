package com.marwadi.smartaccidentdetection.ui.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.data.pref.TripHistoryStore
import com.marwadi.smartaccidentdetection.databinding.FragmentDashboardBinding
import com.marwadi.smartaccidentdetection.service.AccidentDetectionService
import com.marwadi.smartaccidentdetection.service.GuardianTimerManager
import com.marwadi.smartaccidentdetection.service.SosLocationProvider
import com.marwadi.smartaccidentdetection.ui.about.AboutProjectActivity
import com.marwadi.smartaccidentdetection.ui.guardian.GuardianTimerActivity
import com.marwadi.smartaccidentdetection.ui.map.MapNearbyFragment
import com.marwadi.smartaccidentdetection.ui.medical.MedicalIdActivity
import com.marwadi.smartaccidentdetection.ui.simulator.CrashSimulatorActivity
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!
    private lateinit var prefs: AppPreferences
    private lateinit var tripHistory: TripHistoryStore

    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (_binding != null && ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            enableProtection()
        } else {
            context?.let {
                Toast.makeText(it, getString(R.string.toast_need_location), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = AppPreferences(requireContext())
        tripHistory = TripHistoryStore(requireContext())

        setupUI()
        setupListeners()
        fetchCurrentLocation()

        // Panels rise into place one after another on first appearance.
        binding.dashboardContent.staggerIn()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                AccidentDetectionService.running.collect { updateProtectionStatusUI() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                GuardianTimerManager.state.collect { renderGuardian(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateProtectionStatusUI()
        renderDriveScore()
        // The hold ring must not look half-filled after returning from the countdown.
        binding.btnManualSos.reset()
        GuardianTimerManager.refresh(requireContext())
    }

    private fun setupUI() {
        val name = prefs.userName.trim().substringBefore(" ")
        binding.tvWelcomeUser.text = if (name.isBlank()) {
            getString(R.string.dash_greeting_default)
        } else {
            getString(R.string.dash_greeting_named, name)
        }
        updateProtectionStatusUI()
        renderDriveScore()
    }

    /** Cross-fades the radar between idle and armed, and updates the copy. */
    private fun updateProtectionStatusUI() {
        if (_binding == null) return
        val isActive = AccidentDetectionService.isRunning

        binding.radarShield.setActive(isActive)
        if (isActive) {
            binding.tvProtectionTitle.text = getString(R.string.dash_monitoring_active_title)
            binding.tvProtectionSubtitle.text =
                getString(R.string.dash_monitoring_active_body, prefs.sensitivityLevel)
            binding.btnToggleProtection.text = getString(R.string.btn_stop_protection)
            binding.btnToggleProtection.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.glass_fill)
            binding.btnToggleProtection.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.text_primary)
            )
        } else {
            binding.tvProtectionTitle.text = getString(R.string.dash_monitoring_idle_title)
            binding.tvProtectionSubtitle.text = getString(R.string.dash_monitoring_idle_body)
            binding.btnToggleProtection.text = getString(R.string.btn_start_protection)
            binding.btnToggleProtection.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.accent)
            binding.btnToggleProtection.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.text_on_accent)
            )
        }
    }

    /**
     * Shows the average of recent trip scores. With no scored trips yet the ring
     * shows a dash rather than a zero, which would read as a terrible driver.
     */
    private fun renderDriveScore() {
        if (_binding == null) return
        val average = tripHistory.averageScore()
        val scored = tripHistory.all().count { it.score != null }
        binding.scoreRing.setScore(average)
        binding.scoreTrend.setValues(tripHistory.recentScores())
        binding.tvScoreBody.text = if (average == null) {
            getString(R.string.dash_score_empty)
        } else {
            getString(R.string.dash_score_average, scored)
        }
    }

    private fun renderGuardian(state: GuardianTimerManager.State) {
        if (_binding == null) return
        binding.tvGuardianState.text = if (state.armed) {
            getString(R.string.dash_guardian_armed, formatRemaining(state.remainingMillis()))
        } else {
            getString(R.string.dash_guardian_title)
        }
    }

    private fun formatRemaining(millis: Long): String {
        val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(millis)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "${minutes.coerceAtLeast(1)}m"
    }

    private fun setupListeners() {
        binding.btnToggleProtection.setOnClickListener {
            if (AccidentDetectionService.isRunning) {
                AccidentDetectionService.stopService(requireContext())
                Toast.makeText(
                    requireContext(), getString(R.string.toast_monitoring_off), Toast.LENGTH_SHORT
                ).show()
            } else if (ContextCompat.checkSelfPermission(
                    requireContext(), Manifest.permission.ACCESS_FINE_LOCATION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                locationPermission.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } else {
                enableProtection()
            }
            updateProtectionStatusUI()
        }

        // Requires a deliberate hold, so a pocket tap cannot raise an alert.
        binding.btnManualSos.setOnActivatedListener {
            startActivity(
                Intent(requireContext(), SosCountdownActivity::class.java).apply {
                    putExtra(SosCountdownActivity.EXTRA_G_FORCE, 0.0f)
                    putExtra(SosCountdownActivity.EXTRA_IS_SIMULATION, false)
                }
            )
        }

        binding.cardGuardian.setOnClickListener {
            startActivity(Intent(requireContext(), GuardianTimerActivity::class.java))
        }
        binding.cardMedicalId.setOnClickListener {
            startActivity(Intent(requireContext(), MedicalIdActivity::class.java))
        }
        binding.cardSimulator.setOnClickListener {
            startActivity(Intent(requireContext(), CrashSimulatorActivity::class.java))
        }
        binding.btnNearby.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .setCustomAnimations(R.anim.screen_enter, R.anim.screen_exit)
                .replace(R.id.fragment_container, MapNearbyFragment())
                .addToBackStack("nearby")
                .commit()
        }
        binding.btnAboutProject.setOnClickListener {
            startActivity(Intent(requireContext(), AboutProjectActivity::class.java))
        }

        binding.btnDial108.setOnClickListener { dialNumber("108") }
        binding.btnDial100.setOnClickListener { dialNumber("100") }
        binding.btnDial112.setOnClickListener { dialNumber("112") }

        applyPressFeedback()
    }

    private fun applyPressFeedback() {
        listOf(
            binding.btnToggleProtection, binding.btnNearby, binding.btnAboutProject,
            binding.btnDial108, binding.btnDial100, binding.btnDial112,
            binding.cardGuardian, binding.cardMedicalId, binding.cardSimulator
        ).forEach { it.springPress() }
    }

    private fun dialNumber(number: String) {
        val intent = Intent(Intent.ACTION_DIAL).apply {
            data = Uri.parse("tel:$number")
        }
        startActivity(intent)
    }

    @SuppressLint("MissingPermission")
    private fun fetchCurrentLocation() {
        val app = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val fix = SosLocationProvider.freshFix(app)
            _binding?.tvCurrentAddress?.text =
                fix?.description() ?: getString(R.string.dash_location_unavailable)
        }
    }

    private fun enableProtection() {
        try {
            AccidentDetectionService.startService(requireContext())
        } catch (_: Exception) {
            Toast.makeText(
                requireContext(), getString(R.string.toast_protection_failed), Toast.LENGTH_LONG
            ).show()
        }
    }

    fun refreshLocation() {
        if (_binding != null) fetchCurrentLocation()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
