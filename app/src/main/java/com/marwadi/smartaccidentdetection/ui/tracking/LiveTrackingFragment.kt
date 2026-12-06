package com.marwadi.smartaccidentdetection.ui.tracking

import android.content.Intent
import com.marwadi.smartaccidentdetection.service.SosLocationProvider
import com.marwadi.smartaccidentdetection.ui.family.FamilyActivity
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.*
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.FragmentLiveTrackingBinding
import com.marwadi.smartaccidentdetection.service.LiveTrackingService
import com.marwadi.smartaccidentdetection.ui.trip.TripSummaryActivity
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

class LiveTrackingFragment : Fragment() {
    private var _binding: FragmentLiveTrackingBinding? = null
    private val binding get() = _binding!!
    private lateinit var prefs: AppPreferences
    private var rendering = false
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (_binding != null) {
            when {
                ready() -> beginTrip()
                SosLocationProvider.hasPermission(requireContext()) && FamilyRepository.protectedContacts().isNotEmpty() -> {
                    Toast.makeText(requireContext(), "Sharing on the family dashboard. Allow SMS in app settings to send texts.", Toast.LENGTH_LONG).show()
                    beginTrip()
                }
                else -> {
                    renderSwitch(false)
                    MaterialAlertDialogBuilder(requireContext()).setTitle("Trip sharing permissions")
                        .setMessage("Allow location for this trip. Sharing with phone contacts also needs SMS permission.")
                        .setPositiveButton("App settings") { _, _ ->
                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.fromParts("package", requireContext().packageName, null)))
                        }.setNegativeButton("Cancel", null).show()
                }
            }
        }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLiveTrackingBinding.inflate(inflater, container, false)
        return binding.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = AppPreferences(requireContext())
        binding.seekSpeedLimit.progress = prefs.speedLimitKmh - 30
        showLimit(prefs.speedLimitKmh)
        renderSwitch(LiveTrackingService.isTracking.value)
        binding.toggleInterval.check(when(prefs.familyUpdateIntervalMinutes) {
            10 -> R.id.btnInterval10
            15 -> R.id.btnInterval15
            else -> R.id.btnInterval5
        })
        updateFamilyLabel()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                FamilyRepository.links.collect {
                    showLimit(prefs.speedLimitKmh)
                    updateFamilyLabel()
                }
            }
        }
        binding.btnChooseFamily.setOnClickListener { chooseFamily() }
        binding.toggleInterval.addOnButtonCheckedListener { _, id, checked ->
            if (checked) prefs.familyUpdateIntervalMinutes = when(id) {
                R.id.btnInterval10 -> 10
                R.id.btnInterval15 -> 15
                else -> 5
            }
        }
        binding.switchLiveTracking.setOnCheckedChangeListener { _, checked ->
            if (rendering) return@setOnCheckedChangeListener
            if (!checked) {
                LiveTrackingService.stopTracking(requireContext())
            } else if ((prefs.familyContactIds.isEmpty() && FamilyRepository.protectedContacts().isEmpty())) {
                renderSwitch(false)
                chooseFamily(startAfterSave = true)
            } else if (!ready()) {
                renderSwitch(false)
                permissions.launch(tripPermissions())
            } else beginTrip()
        }
        binding.btnRetryLocation.setOnClickListener {
            if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", requireContext().packageName, null)))
            else if (!SosLocationProvider.enabled(requireContext()))
                startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            else LiveTrackingService.refreshLocation(requireContext())
        }
        binding.btnCheckIn.setOnClickListener { LiveTrackingService.checkIn(requireContext()) }
        binding.seekSpeedLimit.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                showLimit(progress + 30)
                if (fromUser) prefs.speedLimitKmh = progress + 30
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
        listOf(binding.btnChooseFamily, binding.btnCheckIn).forEach { it.springPress() }
        binding.trackingContent.staggerIn()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveTrackingService.state.collect { state ->
                    if (_binding == null) return@collect
                    renderSwitch(state.tripActive)
                    val data = state.location
                    val fresh = state.locationFresh && LiveTrackingService.isFresh(data)
                    val speed = if (fresh) data?.speedKmh else null
                    binding.tvCurrentSpeed.text = speed?.toInt()?.toString() ?: getString(R.string.trip_speed_unknown)
                    binding.speedDial.setSpeed(speed)
                    binding.tvCurrentSpeed.setTextColor(ContextCompat.getColor(requireContext(),
                        if (speed != null && speed > FamilyRepository.effectiveLimit(prefs.speedLimitKmh)) R.color.speed_danger else R.color.text_primary))
                    val preciseAllowed = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    binding.btnRetryLocation.visibility = if (state.tripActive && (!fresh || !preciseAllowed)) View.VISIBLE else View.GONE
                    binding.btnRetryLocation.text = when {
                        !preciseAllowed -> "Enable precise location"
                        !SosLocationProvider.enabled(requireContext()) -> "Open location settings"
                        else -> "Find location again"
                    }
                    binding.tvTripStatus.text = state.locationStatus
                    binding.tvLiveAddress.text = if (data != null && fresh)
                        String.format(Locale.US, "%.5f, %.5f", data.lat, data.lng) else state.locationStatus
                    binding.tvLiveCoords.text = if (data != null)
                        "GPS ±${data.accuracyMetres.toInt()} m • ${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(data.timestamp))}" else getString(R.string.trip_coords_waiting)
                    binding.tvLastSpeedAlert.text = state.lastMessageStatus
                    binding.btnCheckIn.isEnabled = state.tripActive && fresh
                    renderTripMetrics(state)
                }
            }
        }
        // When a trip ends, hand off to its summary once, then forget it.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                LiveTrackingService.lastCompletedTrip.collect { trip ->
                    if (trip == null || _binding == null) return@collect
                    LiveTrackingService.consumeLastCompletedTrip()
                    startActivity(TripSummaryActivity.intent(requireContext(), trip))
                }
            }
        }
    }

    private fun renderTripMetrics(state: com.marwadi.smartaccidentdetection.data.model.TrackingState) {
        binding.liveScoreRing.setScore(state.driveScore)
        binding.tvStatDistance.text = if (state.distanceMetres < 1000) "${state.distanceMetres.toInt()} m" else String.format(Locale.US, "%.1f km", state.distanceMetres / 1000.0)
        binding.tvStatTopSpeed.text = if (state.speedHistory.isEmpty()) "—" else String.format(Locale.US, "%d km/h", state.maxSpeedKmh.toInt())
        binding.tvStatHarsh.text = state.harshEvents.toString()
        val overspeed = state.overspeedSeconds
        binding.tvStatOverspeed.text = if (overspeed >= 60) "${overspeed / 60}m ${overspeed % 60}s" else "${overspeed}s"
        binding.speedTrace.setValues(state.speedHistory)
        binding.speedTrace.setLineColor(ContextCompat.getColor(requireContext(),
            if (state.maxSpeedKmh > FamilyRepository.effectiveLimit(prefs.speedLimitKmh)) R.color.warn else R.color.accent))
    }

    private fun tripPermissions(): Array<String> {
        val needsSms = prefs.familyContactIds.isNotEmpty() || FamilyRepository.protectedContacts().any {
            com.marwadi.smartaccidentdetection.data.model.PhoneNumbers.normalize(it.phoneNumber) != null
        }
        val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (needsSms) permissions.add(Manifest.permission.SEND_SMS)
        return permissions.toTypedArray()
    }

    private fun ready() = SosLocationProvider.hasPermission(requireContext()) &&
        (Manifest.permission.SEND_SMS !in tripPermissions() ||
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED)

    private val locationSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (_binding != null && SosLocationProvider.hasPermission(requireContext()) && SosLocationProvider.enabled(requireContext())) beginTrip()
    }

    private fun beginTrip() {
        if (!SosLocationProvider.enabled(requireContext())) {
            renderSwitch(false)
            MaterialAlertDialogBuilder(requireContext()).setTitle("Turn on device location")
                .setMessage("Your phone needs location to share this trip.")
                .setPositiveButton("Location settings") { _, _ -> locationSettings.launch(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val valid = FamilyRepository.protectedContacts().isNotEmpty() || AppDatabase.getDatabase(requireContext()).contactDao().getActiveContacts()
                .any { it.id.toString() in prefs.familyContactIds }
            if (!valid) {
                renderSwitch(false)
                Toast.makeText(requireContext(), "Choose at least one current family contact", Toast.LENGTH_LONG).show()
                return@launch
            }
            try { LiveTrackingService.startTracking(requireContext()) }
            catch (_: Exception) {
                renderSwitch(false)
                Toast.makeText(requireContext(), "Could not start trip. Check location settings.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun renderSwitch(checked: Boolean) {
        rendering = true
        binding.switchLiveTracking.isChecked = checked
        rendering = false
    }
    private fun showLimit(requestedLimit: Int) {
        val limit = FamilyRepository.effectiveLimit(requestedLimit)
        binding.tvSpeedLimitBadge.text = "$limit km/h"
        binding.tvSpeedLimitValue.text = getString(R.string.trip_limit_body, limit)
        binding.speedDial.setThreshold(limit)
    }
    private fun updateFamilyLabel() {
        viewLifecycleOwner.lifecycleScope.launch {
            val selected = FamilyRepository.protectedContacts() + AppDatabase.getDatabase(requireContext()).contactDao().getActiveContacts()
                .filter { it.id.toString() in prefs.familyContactIds }
            if (_binding != null) binding.tvFamilyContacts.text = selected.joinToString { it.name }.ifBlank { getString(R.string.trip_circle_empty) }
        }
    }
    private fun chooseFamily(startAfterSave: Boolean = false) {
        viewLifecycleOwner.lifecycleScope.launch {
            val contacts = AppDatabase.getDatabase(requireContext()).contactDao().getActiveContacts()
            if (_binding == null) return@launch
            if (contacts.isEmpty()) {
                val parents = FamilyRepository.protectedContacts().joinToString { it.name }
                val message = if (parents.isEmpty())
                    "Connect a parent for live trip updates, or add an emergency contact in Contacts for SMS."
                else "Your linked family receives live trip updates: $parents. Add a contact in Contacts for additional SMS recipients."
                MaterialAlertDialogBuilder(requireContext()).setTitle("Trip sharing")
                    .setMessage(message)
                    .setPositiveButton("Family connections") { _, _ ->
                        startActivity(Intent(requireContext(), FamilyActivity::class.java))
                    }.setNegativeButton("Close", null).show()
                return@launch
            }
            val chosen = contacts.map { it.id.toString() in prefs.familyContactIds }.toBooleanArray()
            MaterialAlertDialogBuilder(requireContext()).setTitle("Who gets trip updates?")
                .setMultiChoiceItems(contacts.map { "${it.name} • ${it.phoneNumber}" }.toTypedArray(), chosen) { _, index, checked -> chosen[index] = checked }
                .setPositiveButton("Save circle") { _, _ ->
                    prefs.familyContactIds = contacts.filterIndexed { index, _ -> chosen[index] }.map { it.id.toString() }.toSet()
                    if (prefs.familyContactIds.isEmpty() && FamilyRepository.protectedContacts().isEmpty()) {
                        LiveTrackingService.stopTracking(requireContext())
                    } else if (startAfterSave || (LiveTrackingService.isTracking.value && !ready())) {
                        if (ready()) beginTrip() else permissions.launch(tripPermissions())
                    }
                    updateFamilyLabel()
                }.setNeutralButton("Family connections") { _, _ ->
                    startActivity(Intent(requireContext(), FamilyActivity::class.java))
                }.setNegativeButton("Cancel", null).show()
        }
    }
    override fun onDestroyView() { super.onDestroyView(); _binding = null }
}
