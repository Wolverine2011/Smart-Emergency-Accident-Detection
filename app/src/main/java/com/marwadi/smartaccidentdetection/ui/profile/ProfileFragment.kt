package com.marwadi.smartaccidentdetection.ui.profile
import com.marwadi.smartaccidentdetection.service.LiveTrackingService
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.ui.family.LoginActivity
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.material.dialog.MaterialAlertDialogBuilder

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.model.PhoneNumbers
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.FragmentProfileBinding
import com.marwadi.smartaccidentdetection.service.AccidentDetectionService
import com.marwadi.smartaccidentdetection.service.SosAlarmPlayer
import com.marwadi.smartaccidentdetection.ui.medical.MedicalIdActivity
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import com.marwadi.smartaccidentdetection.ui.widget.tickHaptic
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ProfileFragment : Fragment() {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!
    private lateinit var prefs: AppPreferences
    private var preview: SosAlarmPlayer? = null
    private var previewJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = AppPreferences(requireContext())

        populateData()
        val family = com.google.android.material.button.MaterialButton(requireContext()).apply {
            text = if (com.marwadi.smartaccidentdetection.family.FamilyRepository.role == "parent") "Open family dashboard" else "Family connections"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(requireContext(), com.marwadi.smartaccidentdetection.ui.family.FamilyActivity::class.java)) }
        }
        binding.profileContent.addView(family, 1)
        setupListeners()
        binding.profileContent.staggerIn()
    }

    private fun populateData() {
        binding.etProfileName.setText(prefs.userName)
        binding.etProfilePhone.setText(if (FamilyRepository.ready) FamilyRepository.phone else prefs.userPhone)
        binding.etVehicleType.setText(prefs.vehicleType)
        binding.etBloodGroup.setText(prefs.bloodGroup)
        binding.etMedicalNotes.setText(prefs.medicalConditions.ifBlank { prefs.allergies })

        // SOS Sound Selection
        when (prefs.sosSoundChoice) {
            "alarm" -> binding.toggleSosSound.check(R.id.btnSoundAlarm)
            "emergency" -> binding.toggleSosSound.check(R.id.btnSoundEmergency)
            "beep" -> binding.toggleSosSound.check(R.id.btnSoundBeep)
            else -> binding.toggleSosSound.check(R.id.btnSoundSiren)
        }

        // Sensitivity
        binding.toggleSensitivity.check(
            when (prefs.sensitivityLevel) {
                "LOW" -> R.id.btnSensLow
                "HIGH" -> R.id.btnSensHigh
                else -> R.id.btnSensMed
            }
        )
        showSensitivity(binding.toggleSensitivity.checkedButtonId)

        // Countdown
        binding.toggleCountdown.check(
            when (prefs.countdownSeconds) {
                10 -> R.id.btnCount10
                30 -> R.id.btnCount30
                else -> R.id.btnCount15
            }
        )
        showCountdown(binding.toggleCountdown.checkedButtonId)

        binding.switchAutoCall.isChecked = prefs.isAutoCallEnabled
        binding.switchSiren.isChecked = prefs.isSirenEnabled
    }

    private fun showSensitivity(checkedId: Int) {
        binding.tvSensitivityValue.text = getString(
            when (checkedId) {
                R.id.btnSensLow -> R.string.profile_sens_low_value
                R.id.btnSensHigh -> R.string.profile_sens_high_value
                else -> R.string.profile_sens_medium_value
            }
        )
    }

    private fun showCountdown(checkedId: Int) {
        binding.tvCountdownValue.text = getString(R.string.profile_count_value, countdownFor(checkedId))
    }

    private fun countdownFor(checkedId: Int): Int = when (checkedId) {
        R.id.btnCount10 -> 10
        R.id.btnCount30 -> 30
        else -> 15
    }

    private fun setupListeners() {
        binding.btnAlertSettings.setOnClickListener {
            val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
                Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    android.net.Uri.parse("package:${requireContext().packageName}"))
            } else {
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, requireContext().packageName)
            }
            runCatching { startActivity(intent) }
        }
        binding.btnOpenMedicalId.setOnClickListener {
            startActivity(Intent(requireContext(), MedicalIdActivity::class.java))
        }
        binding.btnPreviewSound.setOnClickListener {
            previewJob?.cancel()
            preview?.stop()
            preview = SosAlarmPlayer(requireContext())
            val played = preview?.start(selectedSound(), boostVolume = false) == true
            if (!played) {
                Toast.makeText(requireContext(), getString(R.string.profile_sound_preview_failed), Toast.LENGTH_SHORT).show()
            }
            binding.btnPreviewSound.text = getString(R.string.profile_sound_playing)
            previewJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(2500)
                preview?.stop()
                _binding?.btnPreviewSound?.text = getString(R.string.profile_sound_preview)
            }
        }
        binding.toggleSensitivity.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (isChecked) {
                showSensitivity(checkedId)
                group.tickHaptic()
            }
        }
        binding.toggleCountdown.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (isChecked) {
                showCountdown(checkedId)
                group.tickHaptic()
            }
        }
        binding.toggleSosSound.addOnButtonCheckedListener { group, _, isChecked ->
            if (isChecked) group.tickHaptic()
        }

        binding.btnSaveProfile.setOnClickListener {
            val rawPhone = binding.etProfilePhone.text?.toString().orEmpty()
            val phone = if (rawPhone.isBlank()) "" else PhoneNumbers.normalize(rawPhone)
            if (phone == null) {
                binding.etProfilePhone.error = getString(R.string.profile_invalid_phone)
                return@setOnClickListener
            }
            viewLifecycleOwner.lifecycleScope.launch {
                binding.btnSaveProfile.isEnabled = false
                try {
                    if (FamilyRepository.ready && phone != FamilyRepository.phone) FamilyRepository.updateContactPhone(phone)
                    saveProfile(phone)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    binding.etProfilePhone.error = e.localizedMessage ?: "Could not save your contact number"
                } finally { _binding?.btnSaveProfile?.isEnabled = true }
            }
        }

        binding.btnLogout.setOnClickListener {
            binding.btnLogout.tickHaptic()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Sign Out")
                .setMessage("Are you sure you want to sign out from your account?")
                .setPositiveButton("Sign Out") { _, _ ->
                    // 1. Stop background services
                    runCatching {
                        requireContext().stopService(Intent(requireContext(), AccidentDetectionService::class.java))
                        requireContext().stopService(Intent(requireContext(), LiveTrackingService::class.java))
                    }
                    // 2. Sign out from FamilyRepository & Firebase & Google
                    FamilyRepository.signOut()
                    runCatching {
                        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
                        GoogleSignIn.getClient(requireContext(), gso).signOut()
                    }

                    // 3. Clear activity stack and navigate to LoginActivity
                    val intent = Intent(requireContext(), LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(intent)
                    requireActivity().finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        listOf(
            binding.btnAlertSettings, binding.btnOpenMedicalId,
            binding.btnPreviewSound, binding.btnSaveProfile, binding.btnLogout
        ).forEach { it.springPress() }
    }

    override fun onDestroyView() {
        previewJob?.cancel()
        preview?.stop()
        super.onDestroyView()
        _binding = null
    }

    override fun onStop() {
        previewJob?.cancel()
        preview?.stop()
        _binding?.btnPreviewSound?.text = getString(R.string.profile_sound_preview)
        super.onStop()
    }

    private fun saveProfile(phone: String) {
        prefs.userName = binding.etProfileName.text?.toString()?.trim().orEmpty()
        prefs.userPhone = phone
        prefs.vehicleType = binding.etVehicleType.text?.toString()?.trim().orEmpty()
        prefs.bloodGroup = binding.etBloodGroup.text?.toString()?.trim().orEmpty()
        prefs.medicalConditions = binding.etMedicalNotes.text?.toString()?.trim().orEmpty()

        prefs.sosSoundChoice = selectedSound()
        prefs.sensitivityLevel = when (binding.toggleSensitivity.checkedButtonId) {
            R.id.btnSensLow -> "LOW"
            R.id.btnSensHigh -> "HIGH"
            else -> "MEDIUM"
        }
        prefs.countdownSeconds = countdownFor(binding.toggleCountdown.checkedButtonId)

        prefs.isAutoCallEnabled = binding.switchAutoCall.isChecked
        prefs.isSirenEnabled = binding.switchSiren.isChecked
        if (AccidentDetectionService.isRunning) {
            requireContext().startService(
                Intent(requireContext(), AccidentDetectionService::class.java).setAction("REFRESH_SETTINGS")
            )
        }

        binding.btnSaveProfile.tickHaptic()
        Toast.makeText(requireContext(), getString(R.string.profile_saved), Toast.LENGTH_SHORT).show()
    }

    private fun selectedSound(): String = when (binding.toggleSosSound.checkedButtonId) {
        R.id.btnSoundAlarm -> "alarm"
        R.id.btnSoundEmergency -> "emergency"
        R.id.btnSoundBeep -> "beep"
        else -> "siren"
    }
}
