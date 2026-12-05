package com.marwadi.smartaccidentdetection.service

import com.marwadi.smartaccidentdetection.data.model.LiveTrackingData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FamilyMessageFormatter {
    enum class Kind { UPDATE, OVERSPEED, CHECK_IN }

    fun create(kind: Kind, userName: String, vehicleType: String, limit: Int, location: LiveTrackingData): String {
        val vehicle = if (vehicleType.contains("bike", true) || vehicleType.contains("two", true) ||
            vehicleType.contains("motorcycle", true)) "bike" else "car"
        val name = userName.trim().take(48).ifBlank { "Your family member" }
        val speed = location.speedKmh?.let { "${it.toInt()} km/h" } ?: "unavailable"
        val label = when (kind) {
            Kind.UPDATE -> "$name: $vehicle trip update."
            Kind.OVERSPEED -> "Speed alert: $name's $vehicle exceeded their $limit km/h alert setting."
            Kind.CHECK_IN -> "$name checked in: I'm safe on my $vehicle trip."
        }
        val whenText = SimpleDateFormat("dd MMM HH:mm:ss z", Locale.US).format(Date(location.timestamp))
        return "$label\nGPS speed: $speed.\nLocation at $whenText (+/-${location.accuracyMetres.toInt()}m):\n" +
            String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", location.lat, location.lng) +
            "\nSMS snapshot; not a live map."
    }
}
