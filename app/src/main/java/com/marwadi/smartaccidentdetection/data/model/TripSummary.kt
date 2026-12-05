package com.marwadi.smartaccidentdetection.data.model

/**
 * What one completed family trip looked like.
 *
 * Stored as JSON in `SharedPreferences` rather than as a Room entity on
 * purpose: `AppDatabase` is at `version = 1` with no migration path and a bare
 * `.build()`, so adding a table would need a hand-written migration whose DDL
 * must match Room's expectation exactly or the database throws on open. Gson is
 * already a dependency and trip history is a small, bounded, non-critical list,
 * so JSON avoids putting the user's contacts and incident log at risk.
 *
 * @param score null when the trip was too short for [com.marwadi.smartaccidentdetection.service.DriveScore]
 *   to judge; render that as "not enough data", never as zero.
 */
data class TripSummary(
    val startedAt: Long,
    val endedAt: Long,
    val distanceMetres: Double,
    val maxSpeedKmh: Float,
    val overspeedSeconds: Int,
    val harshEvents: Int,
    val score: Int?,
    val speedLimitKmh: Int
) {
    val durationMillis: Long get() = (endedAt - startedAt).coerceAtLeast(0L)

    val distanceKm: Double get() = distanceMetres / 1000.0
}
