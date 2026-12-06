package com.marwadi.smartaccidentdetection.service

import android.location.Location

/** Movement between precise fixes can supply speed on phones that omit GNSS speed accuracy. */
internal class TripMotion {
    data class Reading(val speedKmh: Float?, val distanceMetres: Float)
    private val speedQuality = SpeedQuality()
    private val recent = ArrayDeque<Location>()
    private var distanceAnchor: Location? = null

    fun measure(location: Location, now: Long): Reading {
        val time = location.elapsedRealtimeNanos / 1_000_000
        val direct = speedQuality.accept(now, time, location.accuracy,
            location.speed.takeIf { location.hasSpeed() },
            location.speedAccuracyMetersPerSecond.takeIf { location.hasSpeedAccuracy() })
        while (recent.isNotEmpty() && time - recent.first().elapsedRealtimeNanos / 1_000_000 > 8_000)
            recent.removeFirst()
        val previous = recent.firstOrNull()
        val seconds = previous?.let { (location.elapsedRealtimeNanos - it.elapsedRealtimeNanos) / 1e9 }
        val estimate = if (previous != null && seconds != null && seconds >= 3.0) {
            val metres = previous.distanceTo(location)
            val uncertainty = previous.accuracy + location.accuracy
            (metres / seconds * 3.6).toFloat().takeIf { metres > uncertainty && it in 0f..400f }
        } else null
        recent.addLast(location)

        val anchor = distanceAnchor
        if (anchor == null) {
            distanceAnchor = location
            return Reading(direct ?: estimate, 0f)
        }
        val dt = (location.elapsedRealtimeNanos - anchor.elapsedRealtimeNanos) / 1e9
        val delta = anchor.distanceTo(location)
        val noise = maxOf(2f, anchor.accuracy + location.accuracy)
        if (dt !in 0.0..30.0 || delta > dt * 111.111 + noise) {
            distanceAnchor = location
            recent.clear()
            return Reading(direct, 0f)
        }
        if (delta <= noise) return Reading(direct ?: estimate, 0f)
        distanceAnchor = location
        return Reading(direct ?: estimate, delta)
    }
}
