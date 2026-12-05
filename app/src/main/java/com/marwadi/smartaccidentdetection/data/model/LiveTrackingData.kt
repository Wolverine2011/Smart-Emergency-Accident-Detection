package com.marwadi.smartaccidentdetection.data.model

data class LiveTrackingData(
    val lat: Double,
    val lng: Double,
    /** Null means GPS has not supplied a reliable speed; it never means stationary. */
    val speedKmh: Float?,
    val address: String = "",
    val timestamp: Long,
    val accuracyMetres: Float,
    val elapsedRealtimeMillis: Long
)

data class TrackingState(
    val protectionActive: Boolean = false,
    val tripActive: Boolean = false,
    val location: LiveTrackingData? = null,
    val locationFresh: Boolean = false,
    val locationStatus: String = "Start protection or a family trip to use GPS",
    val tripStartedAt: Long? = null,
    val lastMessageStatus: String = "No family messages sent this trip",
    val lastMessageAt: Long? = null,
    val lastOverspeedAt: Long? = null,
    val sendingMessage: Boolean = false,
    /** Live Drive Score for this trip; null until there is enough distance. */
    val driveScore: Int? = null,
    val distanceMetres: Double = 0.0,
    val maxSpeedKmh: Float = 0f,
    val overspeedSeconds: Int = 0,
    val harshEvents: Int = 0,
    /** GPS speed samples for this trip, oldest first. */
    val speedHistory: List<Float> = emptyList()
)
