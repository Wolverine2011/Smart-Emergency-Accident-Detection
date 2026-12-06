package com.marwadi.smartaccidentdetection.service

/** Monotonic-clock policy; independent of Android so safety edge cases can be tested. */
class TripAlertPolicy(
    private val sustainedMillis: Long = 10_000L,
    private val overspeedCooldownMillis: Long = 300_000L,
    private val minimumMessageGapMillis: Long = 60_000L,
    private val maxSampleGapMillis: Long = 10_000L
) {
    enum class Event { SNAPSHOT, OVERSPEED }

    private var lastSnapshot: Long? = null
    private var lastOverspeed: Long? = null
    private var lastCheckIn: Long? = null
    private var lastMessage: Long? = null
    private var overSince: Long? = null
    private var lastSample: Long? = null
    private var latched = false
    private var previousLimit: Int? = null

    fun next(now: Long, speedKmh: Float?, limitKmh: Int, intervalMinutes: Int): Event? {
        val sampleGap = lastSample?.let { now - it } ?: 0L
        if (lastSample != null && sampleGap <= 0) return null
        if (previousLimit != null && previousLimit != limitKmh) { overSince = null; latched = false }
        previousLimit = limitKmh
        lastSample = now
        if (sampleGap > maxSampleGapMillis || speedKmh == null || !speedKmh.isFinite() || speedKmh < 0) {
            overSince = null
        }
        if (speedKmh != null && speedKmh.isFinite() && speedKmh >= 0) {
            if (speedKmh <= limitKmh) {
                overSince = null
                latched = false
            } else if (speedKmh > limitKmh) {
                if (overSince == null) overSince = now
            }
        }
        if (!latched && overSince?.let { now - it >= sustainedMillis } == true &&
            lastOverspeed?.let { now - it < overspeedCooldownMillis } != true) {
            latched = true
            lastOverspeed = now
            lastMessage = now
            return Event.OVERSPEED
        }
        if (lastMessage?.let { now - it < minimumMessageGapMillis } == true) return null
        if (lastSnapshot == null || now - lastSnapshot!! >= intervalMinutes.coerceIn(5, 30) * 60_000L) {
            lastSnapshot = now
            lastMessage = now
            return Event.SNAPSHOT
        }
        return null
    }

    fun checkInAllowed(now: Long): Boolean {
        if (lastCheckIn?.let { now - it < minimumMessageGapMillis } == true) return false
        lastCheckIn = now
        lastMessage = now
        return true
    }

    fun locationUnavailable() {
        overSince = null
        lastSample = null
    }
}
