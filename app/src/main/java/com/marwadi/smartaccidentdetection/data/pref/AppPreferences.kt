package com.marwadi.smartaccidentdetection.data.pref

import android.content.Context
import android.content.SharedPreferences

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("smart_accident_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_PROTECTION_ACTIVE = "protection_active"
        private const val KEY_SENSITIVITY = "sensitivity_level" // "LOW", "MEDIUM", "HIGH"
        private const val KEY_COUNTDOWN_SECONDS = "countdown_seconds" // Default 15
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_USER_PHONE = "user_phone"
        private const val KEY_USER_BLOOD_GROUP = "user_blood_group"
        private const val KEY_ALLERGIES = "allergies"
        private const val KEY_MEDICAL_CONDITIONS = "medical_conditions"
        private const val KEY_VEHICLE_TYPE = "vehicle_type"
        private const val KEY_AUTO_CALL_ENABLED = "auto_call_enabled"
        private const val KEY_SIREN_ENABLED = "siren_enabled"
        private const val KEY_SOS_SOUND_CHOICE = "sos_sound_choice"
        private const val KEY_LIVE_TRACKING_ENABLED = "live_tracking_enabled"
        private const val KEY_SPEED_LIMIT_KMH = "speed_limit_kmh"
        private const val KEY_IS_LIVE_TRACKING_ACTIVE = "is_live_tracking_active"
        private const val KEY_GUARDIAN_MINUTES = "guardian_minutes"
        private const val KEY_GUARDIAN_DEADLINE = "guardian_deadline_millis"
    }

    var isProtectionActive: Boolean
        get() = prefs.getBoolean(KEY_PROTECTION_ACTIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_PROTECTION_ACTIVE, value).apply()

    var sensitivityLevel: String
        get() = prefs.getString(KEY_SENSITIVITY, "MEDIUM") ?: "MEDIUM"
        set(value) = prefs.edit().putString(KEY_SENSITIVITY, value).apply()

    // Acceleration threshold in Gs: (1g ≈ 9.8 m/s²)
    // Medium = 3.2G (approx 31.4 m/s²), High = 2.5G, Low = 4.2G
    val accelerationThresholdGForce: Float
        get() = when (sensitivityLevel) {
            "HIGH" -> 2.5f
            "LOW" -> 4.2f
            else -> 3.2f // MEDIUM
        }

    var countdownSeconds: Int
        get() = prefs.getInt(KEY_COUNTDOWN_SECONDS, 15).coerceIn(10, 60)
        set(value) = prefs.edit().putInt(KEY_COUNTDOWN_SECONDS, value.coerceIn(10, 60)).apply()

    var userName: String
        get() = prefs.getString(KEY_USER_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_NAME, value).apply()

    var userPhone: String
        get() = prefs.getString(KEY_USER_PHONE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_PHONE, value).apply()

    var bloodGroup: String
        get() = prefs.getString(KEY_USER_BLOOD_GROUP, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_BLOOD_GROUP, value).apply()

    var allergies: String
        get() = prefs.getString(KEY_ALLERGIES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ALLERGIES, value).apply()

    var medicalConditions: String
        get() = prefs.getString(KEY_MEDICAL_CONDITIONS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_MEDICAL_CONDITIONS, value).apply()

    var vehicleType: String
        get() = prefs.getString(KEY_VEHICLE_TYPE, "Two Wheeler (Motorcycle)") ?: "Two Wheeler (Motorcycle)"
        set(value) = prefs.edit().putString(KEY_VEHICLE_TYPE, value).apply()

    var isAutoCallEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CALL_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CALL_ENABLED, value).apply()

    var isSirenEnabled: Boolean
        get() = prefs.getBoolean(KEY_SIREN_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SIREN_ENABLED, value).apply()

    /** SOS sound choice: "alarm", "siren", "emergency", "beep" */
    var sosSoundChoice: String
        get() = prefs.getString(KEY_SOS_SOUND_CHOICE, "siren") ?: "siren"
        set(value) = prefs.edit().putString(KEY_SOS_SOUND_CHOICE, value).apply()

    var liveTrackingEnabled: Boolean
        get() = prefs.getBoolean(KEY_LIVE_TRACKING_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_TRACKING_ENABLED, value).apply()

    var speedLimitKmh: Int
        get() = prefs.getInt(KEY_SPEED_LIMIT_KMH, 60).coerceIn(30, 140)
        set(value) = prefs.edit().putInt(KEY_SPEED_LIMIT_KMH, value.coerceIn(30, 140)).apply()

    var isLiveTrackingActive: Boolean
        get() = prefs.getBoolean(KEY_IS_LIVE_TRACKING_ACTIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_LIVE_TRACKING_ACTIVE, value).apply()

    var familyContactIds: Set<String>
        get() = prefs.getStringSet("family_contact_ids", emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet("family_contact_ids", value.toSet()).apply()

    var familyUpdateIntervalMinutes: Int
        get() = prefs.getInt("family_update_interval_minutes", 5).coerceIn(5, 30)
        set(value) = prefs.edit().putInt("family_update_interval_minutes", value.coerceIn(5, 30)).apply()

    var sampleContactsCleaned: Boolean
        get() = prefs.getBoolean("sample_contacts_cleaned", false)
        set(value) = prefs.edit().putBoolean("sample_contacts_cleaned", value).apply()

    // ---- Guardian Timer (check-in dead-man's switch) ----------------------

    /** How long the armed check-in window lasts, in minutes. */
    var guardianMinutes: Int
        get() = prefs.getInt(KEY_GUARDIAN_MINUTES, 30).coerceIn(5, 480)
        set(value) = prefs.edit().putInt(KEY_GUARDIAN_MINUTES, value.coerceIn(5, 480)).apply()

    /**
     * Wall-clock time the armed timer expires, or 0 when disarmed.
     *
     * Deliberately `System.currentTimeMillis`-based rather than
     * `elapsedRealtime`, so an armed timer survives the process being killed.
     * The trade-off is that a large manual clock change confuses it, which is
     * far rarer than the app being evicted from memory.
     */
    var guardianDeadlineMillis: Long
        get() = prefs.getLong(KEY_GUARDIAN_DEADLINE, 0L)
        set(value) = prefs.edit().putLong(KEY_GUARDIAN_DEADLINE, value).apply()

    val isGuardianArmed: Boolean
        get() = guardianDeadlineMillis > System.currentTimeMillis()

    var lastKnownLatitude: Double
        get() = prefs.getString("last_known_lat", "0.0")?.toDoubleOrNull() ?: 0.0
        set(value) = prefs.edit().putString("last_known_lat", value.toString()).apply()

    var lastKnownLongitude: Double
        get() = prefs.getString("last_known_lng", "0.0")?.toDoubleOrNull() ?: 0.0
        set(value) = prefs.edit().putString("last_known_lng", value.toString()).apply()
}
