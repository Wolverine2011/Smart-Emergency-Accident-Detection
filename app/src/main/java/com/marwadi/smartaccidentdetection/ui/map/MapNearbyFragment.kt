package com.marwadi.smartaccidentdetection.ui.map

import android.content.Intent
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
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMapNearbyBinding.inflate(inflater, container, false)
        return binding.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            fix = SosLocationProvider.freshFix(app)
            _binding?.tvLiveAddress?.text = fix?.description() ?: "GPS unavailable. Enable location and try outdoors."
            _binding?.tvLiveCoordinates?.text = if (fix != null) "Measured location • sharing sends a snapshot" else "No verified coordinates"
        }
        binding.btnOpenInMaps.setOnClickListener {
            val location = verifiedFix() ?: return@setOnClickListener
            openMap("https://maps.google.com/?q=${location.latitude},${location.longitude}")
        }
        binding.btnShareLocation.setOnClickListener {
            val location = verifiedFix() ?: return@setOnClickListener
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "My location snapshot:\n${location.messageText()}")
            }, "Share location"))
        }
        binding.cardFindHospitals.setOnClickListener { openMap("geo:0,0?q=hospital+emergency") }
        binding.cardFindPolice.setOnClickListener { openMap("geo:0,0?q=police+station") }
    }
    private fun verifiedFix(): SosLocationFix? {
        val current = fix?.takeIf { it.isUsable(System.currentTimeMillis()) }
        if (current == null) {
            Toast.makeText(requireContext(), "No fresh GPS fix. Reopen Nearby after enabling location.", Toast.LENGTH_LONG).show()
        }
        return current
    }
    private fun openMap(uri: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
        catch (_: Exception) { Toast.makeText(requireContext(), "No maps app or browser is available", Toast.LENGTH_LONG).show() }
    }
    override fun onDestroyView() { super.onDestroyView(); _binding = null }
}

