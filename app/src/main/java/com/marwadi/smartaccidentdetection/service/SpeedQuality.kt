package com.marwadi.smartaccidentdetection.service

/** Reject uncertain, duplicate and stale GPS samples before the overspeed clock advances. */
class SpeedQuality {
    private var lastSampleMillis = -1L
    fun accept(now: Long, measuredAt: Long, accuracy: Float, speedMps: Float?, speedAccuracyMps: Float?): Float? {
        if (measuredAt <= lastSampleMillis || now - measuredAt !in 0..5000) return null
        lastSampleMillis = measuredAt
        if (!accuracy.isFinite() || accuracy !in 0f..35f) return null
        if (speedMps == null || !speedMps.isFinite() || speedMps !in 0f..111.111f) return null
        if (speedAccuracyMps == null || !speedAccuracyMps.isFinite() || speedAccuracyMps !in 0f..2f) return null
        return speedMps * 3.6f
    }
}
