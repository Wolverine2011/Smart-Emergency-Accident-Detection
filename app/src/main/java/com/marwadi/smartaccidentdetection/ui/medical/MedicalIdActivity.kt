package com.marwadi.smartaccidentdetection.ui.medical

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.ActivityMedicalIdBinding
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A card a bystander or paramedic can read off the phone.
 *
 * Shows over the lock screen, holds the screen on, and raises brightness to
 * full for the duration — the point is that someone else can read it without
 * needing to unlock anything or know how the app works.
 *
 * Everything shown comes from [AppPreferences] and the contacts table, so it
 * works with no network and no GPS.
 */
class MedicalIdActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMedicalIdBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMedicalIdBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        raiseBrightness()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.medicalScroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        populateProfile()
        loadContacts()

        binding.btnMedicalClose.setOnClickListener { finish() }
        binding.btnMedicalCall108.setOnClickListener { dial("108") }
        binding.btnMedicalCall108.springPress()
    }

    /** Full brightness for this window only; the system restores it on exit. */
    private fun raiseBrightness() {
        runCatching {
            window.attributes = window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            }
        }
    }

    private fun populateProfile() {
        val prefs = AppPreferences(this)
        val unknown = getString(R.string.medical_not_provided)
        binding.tvMedicalName.text = prefs.userName.ifBlank { unknown }
        binding.tvMedicalBlood.text = prefs.bloodGroup.ifBlank { unknown }
        binding.tvMedicalVehicle.text = prefs.vehicleType.ifBlank { unknown }
        binding.tvMedicalOwnPhone.text = prefs.userPhone.ifBlank { unknown }

        // Conditions and allergies are separate fields but one concern to a responder.
        val notes = listOf(prefs.medicalConditions, prefs.allergies)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        binding.tvMedicalNotes.text = notes.ifBlank { unknown }
    }

    private fun loadContacts() {
        lifecycleScope.launch {
            val contacts = withContext(Dispatchers.IO) {
                runCatching {
                    AppDatabase.getDatabase(this@MedicalIdActivity).contactDao().getActiveContacts()
                }.getOrDefault(emptyList())
            }
            if (contacts.isEmpty()) {
                binding.tvMedicalNoContacts.visibility = View.VISIBLE
                return@launch
            }
            binding.tvMedicalNoContacts.visibility = View.GONE
            binding.medicalContactList.removeAllViews()
            contacts.forEach { binding.medicalContactList.addView(contactRow(it)) }
        }
    }

    /**
     * One large call button per contact. Built in code rather than with a
     * RecyclerView because the list is short, always fully visible, and every
     * row needs to be a direct tap target.
     */
    private fun contactRow(contact: EmergencyContact): View {
        val density = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
        }

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        details.addView(
            TextView(this).apply {
                text = contact.name
                setTextColor(ContextCompat.getColor(this@MedicalIdActivity, R.color.medical_ink))
                textSize = 22f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        )
        details.addView(
            TextView(this).apply {
                text = buildString {
                    append(contact.phoneNumber)
                    if (contact.relation.isNotBlank()) append("  •  ").append(contact.relation)
                }
                setTextColor(
                    ContextCompat.getColor(this@MedicalIdActivity, R.color.medical_ink_soft)
                )
                textSize = 16f
            }
        )
        row.addView(details)

        row.addView(
            MaterialButton(this).apply {
                text = getString(R.string.contact_call)
                contentDescription = getString(R.string.medical_call_a11y, contact.name)
                setTextColor(
                    ContextCompat.getColor(this@MedicalIdActivity, R.color.medical_band_text)
                )
                backgroundTintList = ContextCompat.getColorStateList(
                    this@MedicalIdActivity, R.color.medical_band
                )
                cornerRadius = (16 * density).toInt()
                minimumHeight = (56 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, (56 * density).toInt()
                ).apply { marginStart = (12 * density).toInt() }
                setOnClickListener { dial(contact.phoneNumber) }
                springPress()
            }
        )
        return row
    }

    /**
     * Opens the dialer pre-filled rather than placing the call directly: a
     * stranger holding someone else's phone should get the chance to see the
     * number before it rings.
     */
    private fun dial(number: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        }
    }
}
