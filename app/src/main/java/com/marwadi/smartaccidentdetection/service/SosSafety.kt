package com.marwadi.smartaccidentdetection.service

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A measured fix, never an invented map point. Kept Android-free for boundary tests. */
data class SosLocationFix(
    val latitude: Double,
    val longitude: Double,
    val timestampMillis: Long,
    val accuracyMetres: Float? = null
) {
    fun isUsable(nowMillis: Long, maxAgeMillis: Long = 600_000): Boolean =
        latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            !(latitude == 0.0 && longitude == 0.0) &&
            timestampMillis in 1..nowMillis && nowMillis - timestampMillis <= maxAgeMillis &&
            (accuracyMetres == null || (accuracyMetres.isFinite() && accuracyMetres >= 0))

    fun description(): String = buildString {
        append(String.format(Locale.US, "%.5f, %.5f", latitude, longitude))
        accuracyMetres?.let { append(" (±" + it.toInt() + "m)") }
        append(" at " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMillis)))
    }

    fun messageText(): String = "GPS fix: " + description() + "\nMap: https://maps.google.com/?q=" + latitude + "," + longitude
}

object SosSafety {
    fun phoneNumber(value: String): String? {
        val clean = value.replace(Regex("[\\s()\\-]"), "")
        val normalized = if (clean.matches(Regex("[6-9][0-9]{9}"))) "+91$clean" else clean
        return normalized.takeIf { it.matches(Regex("\\+[1-9][0-9]{7,14}")) }
    }

    fun secondsRemaining(deadlineElapsed: Long, nowElapsed: Long): Int =
        ((deadlineElapsed - nowElapsed).coerceAtLeast(0) + 999).div(1000).toInt()
}

data class SosDispatchResult(
    val contactsAttempted: Int = 0,
    val contactsSent: Int = 0,
    val contactsFailed: Int = 0,
    val contactsUnconfirmed: Int = 0,
    val callStatus: String = "No call requested",
    val isSimulation: Boolean = false,
    val detail: String = "",
    val location: SosLocationFix? = null
) {
    fun summary(): String = when {
        isSimulation -> "Practice complete. No messages or calls were made."
        detail.isNotBlank() -> detail
        else -> buildString {
            append("SMS sent: $contactsSent of $contactsAttempted.")
            if (contactsFailed > 0) append(" Failed: $contactsFailed.")
            if (contactsUnconfirmed > 0) append(" Awaiting confirmation: $contactsUnconfirmed.")
            append(" Delivery to recipients is not confirmed.\n$callStatus")
        }
    }
}
