package com.marwadi.smartaccidentdetection.ui.map

import android.content.Intent
import android.Manifest
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Job
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.marwadi.smartaccidentdetection.databinding.FragmentMapNearbyBinding
import com.marwadi.smartaccidentdetection.service.SosLocationFix
import com.marwadi.smartaccidentdetection.service.SosLocationProvider
import kotlinx.coroutines.launch

class MapNearbyFragment : Fragment() {
    private var _binding: FragmentMapNearbyBinding? = null
    private val binding get() = _binding!!
    private var fix: SosLocationFix? = null
    private var acquiring: Job? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (_binding != null) refresh()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMapNearbyBinding.inflate(inflater, container, false)
        return binding.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnRefreshLocation.setOnClickListener {
            when {
                !SosLocationProvider.hasPermission(requireContext()) -> {
                    if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION))
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + requireContext().packageName)))
                    else {
                        asked = true
                        permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                }
                !SosLocationProvider.enabled(requireContext()) -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                else -> refresh()
            }
        }
        binding.btnOpenInMaps.setOnClickListener {
            withLocation { location -> openMap("https://maps.google.com/?q=${location.latitude},${location.longitude}") }
        }
        binding.btnShareLocation.setOnClickListener {
            withLocation { location ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "My location snapshot:\n${location.messageText()}")
                }, "Share location"))
            }
        }
        binding.cardFindHospitals.setOnClickListener { openNearby("hospital+emergency") }
        binding.cardFindPolice.setOnClickListener { openNearby("police+station") }
    }
    private var asked = false
    override fun onResume() {
        super.onResume()
        refresh()
    }
    override fun onPause() {
        acquiring?.cancel()
        super.onPause()
    }
    private fun refresh(onFix: ((SosLocationFix) -> Unit)? = null) {
        acquiring?.cancel()
        val app = requireContext().applicationContext
        fix = null
        binding.btnOpenInMaps.isEnabled = false
        binding.btnShareLocation.isEnabled = false
        binding.tvLiveCoordinates.text = ""
        val permitted = SosLocationProvider.hasPermission(app)
        val enabled = SosLocationProvider.enabled(app)
        binding.btnRefreshLocation.text = when {
            !permitted -> "Allow location"
            !enabled -> "Open location settings"
            else -> "Refresh location"
        }
        binding.tvLiveAddress.text = when {
            !permitted -> "Allow location to find nearby services."
            !enabled -> "Device location is off."
            else -> "Finding your location…"
        }
        if (!permitted || !enabled) return
        acquiring = viewLifecycleOwner.lifecycleScope.launch {
            fix = SosLocationProvider.freshFix(app)
            binding.tvLiveAddress.text = fix?.description() ?: "Location unavailable. Move near a window or outdoors and tap Refresh location."
            binding.tvLiveCoordinates.text = if (fix == null) "" else "Measured location · sharing sends a snapshot"
            binding.btnOpenInMaps.isEnabled = fix != null
            binding.btnShareLocation.isEnabled = fix != null
            fix?.let { onFix?.invoke(it) }
        }
    }
    private fun withLocation(action: (SosLocationFix) -> Unit) {
        val current = fix?.takeIf { it.isUsable(System.currentTimeMillis(), 30_000) }
        if (current == null) refresh(action) else action(current)
    }
    private fun openNearby(query: String) {
        val center = fix?.takeIf { it.isUsable(System.currentTimeMillis(), 30_000) }
        val origin = center?.let { "${it.latitude},${it.longitude}" } ?: "0,0"
        openMap("geo:$origin?q=$query")
    }
    private fun openMap(uri: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
        catch (_: Exception) { Toast.makeText(requireContext(), "No maps app or browser is available", Toast.LENGTH_LONG).show() }
    }
    override fun onDestroyView() { super.onDestroyView(); _binding = null }
}

