package com.marwadi.smartaccidentdetection.service

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Scores how smoothly a trip was driven, from data the app already collects:
 * GPS fixes from [LiveTrackingService] and the accelerometer.
 *
 * Deliberately pure and free of Android types so the scoring rules can be unit
 * tested. See `DriveScoreTest`.
 *
 * This is a smoothness score, not a safety certification, and the overspeed
 * component measures time above *the user's own* speed-alert setting — the app
 * has no road speed-limit data.
 */
object DriveScore {

    /** Below this, there is not enough driving to say anything meaningful. */
    const val MIN_DISTANCE_METRES = 500.0

    /** Penalties are expressed per this much distance, then scaled. */
    private const val REFERENCE_DISTANCE_METRES = 10_000.0

    private const val PENALTY_PER_HARSH_EVENT = 4.0
    private const val MAX_HARSH_PENALTY = 40.0
    private const val PENALTY_PER_OVERSPEED_SECOND = 0.5
    private const val MAX_OVERSPEED_PENALTY = 35.0
    private const val EXCESS_SPEED_MARGIN_KMH = 20
    private const val EXCESS_SPEED_PENALTY = 10.0

    /**
     * @return 0..100, or null when [distanceMetres] is under
     *   [MIN_DISTANCE_METRES]. Null means "not enough data" and must be shown
     *   as such — a zero would read as a terrible drive.
     */
    fun evaluate(
        distanceMetres: Double,
        harshAccelerations: Int,
        harshBrakes: Int,
        overspeedSeconds: Int,
        maxExcessKmh: Float
    ): Int? {
        if (distanceMetres < MIN_DISTANCE_METRES) return null

        // Normalise by distance so a long calm motorway run is not punished for
        // containing more events in absolute terms than a short city hop.
        val distanceFactor = REFERENCE_DISTANCE_METRES / distanceMetres.coerceAtLeast(1.0)

        val harshEvents = (harshAccelerations + harshBrakes).coerceAtLeast(0)
        val harshPenalty = (harshEvents * PENALTY_PER_HARSH_EVENT * distanceFactor)
            .coerceAtMost(MAX_HARSH_PENALTY)

        val overspeedPenalty =
            (overspeedSeconds.coerceAtLeast(0) * PENALTY_PER_OVERSPEED_SECOND * distanceFactor)
                .coerceAtMost(MAX_OVERSPEED_PENALTY)

        val excessPenalty = if (maxExcessKmh > EXCESS_SPEED_MARGIN_KMH) {
            EXCESS_SPEED_PENALTY
        } else {
            0.0
        }

        val score = 100.0 - harshPenalty - overspeedPenalty - excessPenalty
        return score.roundToInt().coerceIn(0, 100)
    }

    enum class Grade { EXCELLENT, GOOD, FAIR, NEEDS_CARE }

    fun gradeOf(score: Int): Grade = when {
        score >= 90 -> Grade.EXCELLENT
        score >= 75 -> Grade.GOOD
        score >= 60 -> Grade.FAIR
        else -> Grade.NEEDS_CARE
    }
}

/**
 * Accumulates samples over one trip and reports the metrics [DriveScore] needs.
 *
 * Also pure: callers hand it readings, it holds no Android references. The
 * caller is responsible for feeding it on a single thread.
 */
class TripMetricsAccumulator(initialLimitKmh: Int) {
    var currentLimitKmh = initialLimitKmh
        private set
    private var maxExcessKmh = 0f
    private var overspeedMillis = 0L

    private companion object {
        /**
         * Horizontal acceleration, in m/s², that counts as a harsh event.
         * Chosen around 0.35g, roughly the point an unrestrained bag slides off
         * a seat — firm enough to exclude normal driving.
         */
        const val HARSH_THRESHOLD_MS2 = 3.4f

        /** One event per this window, so a single bump is not counted repeatedly. */
        const val EVENT_DEBOUNCE_MS = 2_000L

        /** Low-pass weight used to track the gravity vector. */
        const val GRAVITY_SMOOTHING = 0.85f

        /** GPS fixes further apart than this are treated as a gap, not travel. */
        const val MAX_FIX_GAP_MS = 30_000L
    }

    var distanceMetres: Double = 0.0
        private set
    var maxSpeedKmh: Float = 0f
        private set
    val overspeedSeconds: Int get() = (overspeedMillis / 1000).toInt()
    var harshAccelerations: Int = 0
        private set
    var harshBrakes: Int = 0
        private set

    val harshEvents: Int get() = harshAccelerations + harshBrakes

    /** Rolling speed trace for the sparkline, newest last. */
    private val speedTrace = ArrayList<Float>()

    private var lastFixTimestamp: Long? = null
    private var lastSpeedKmh: Float? = null
    private var lastEventTimestamp = 0L

    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f
    private var gravityInitialised = false

    fun speedHistory(): List<Float> = speedTrace.toList()

    /**
     * @param distanceSinceLastFixMetres straight-line distance from the previous
     *   fix, as computed by `Location.distanceTo`.
     * @param speedKmh null when GPS gave no reliable speed.
     */
    fun addLocationSample(
        timestampMs: Long,
        distanceSinceLastFixMetres: Float,
        speedKmh: Float?,
        effectiveLimitKmh: Int = currentLimitKmh
    ) {
        currentLimitKmh = effectiveLimitKmh
        val previousTimestamp = lastFixTimestamp
        val elapsed = if (previousTimestamp == null) 0L else timestampMs - previousTimestamp
        lastFixTimestamp = timestampMs

        // Ignore distance across a long gap: the phone may have been in a tunnel
        // or had GPS off, and a straight line across it would be fiction.
        if (previousTimestamp != null && elapsed in 1..MAX_FIX_GAP_MS &&
            distanceSinceLastFixMetres.isFinite() && distanceSinceLastFixMetres >= 0f
        ) {
            distanceMetres += distanceSinceLastFixMetres.toDouble()
        }

        if (speedKmh != null && speedKmh.isFinite() && speedKmh >= 0f) {
            if (speedKmh > maxSpeedKmh) maxSpeedKmh = speedKmh
            speedTrace.add(speedKmh)
            if (speedTrace.size > 240) speedTrace.removeAt(0)
            maxExcessKmh = maxOf(maxExcessKmh, speedKmh - currentLimitKmh)
            if (speedKmh > currentLimitKmh && elapsed in 1..MAX_FIX_GAP_MS) {
                overspeedMillis += elapsed
            }
        }
        lastSpeedKmh = speedKmh ?: lastSpeedKmh
    }

    /**
     * Raw accelerometer reading, in m/s². Gravity is removed with a low-pass
     * filter so the device can sit at any angle.
     *
     * Acceleration and braking are told apart by whether GPS speed was rising
     * or falling, rather than by device orientation — the phone's heading
     * relative to travel is unknown, so a sign from the accelerometer alone
     * would be meaningless.
     */
    fun addAccelerationSample(timestampMs: Long, x: Float, y: Float, z: Float) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return

        if (!gravityInitialised) {
            gravityX = x; gravityY = y; gravityZ = z
            gravityInitialised = true
            return
        }
        gravityX = GRAVITY_SMOOTHING * gravityX + (1f - GRAVITY_SMOOTHING) * x
        gravityY = GRAVITY_SMOOTHING * gravityY + (1f - GRAVITY_SMOOTHING) * y
        gravityZ = GRAVITY_SMOOTHING * gravityZ + (1f - GRAVITY_SMOOTHING) * z

        val linearX = x - gravityX
        val linearY = y - gravityY
        val linearZ = z - gravityZ
        val magnitude = sqrt(linearX * linearX + linearY * linearY + linearZ * linearZ)

        if (magnitude < HARSH_THRESHOLD_MS2) return
        if (timestampMs - lastEventTimestamp < EVENT_DEBOUNCE_MS) return
        lastEventTimestamp = timestampMs

        val speedNow = lastSpeedKmh
        val previousSpeed = speedAtPreviousSample()
        when {
            speedNow == null || previousSpeed == null ->
                // No usable speed context; count it, but as the milder category.
                harshAccelerations++

            speedNow < previousSpeed - 1f -> harshBrakes++
            else -> harshAccelerations++
        }
    }

    private fun speedAtPreviousSample(): Float? =
        if (speedTrace.size >= 2) speedTrace[speedTrace.size - 2] else null

    fun score(): Int? = DriveScore.evaluate(
        distanceMetres = distanceMetres,
        harshAccelerations = harshAccelerations,
        harshBrakes = harshBrakes,
        overspeedSeconds = overspeedSeconds,
        maxExcessKmh = maxExcessKmh
    )

    /** True once there is enough distance for [score] to return a value. */
    fun hasEnoughData(): Boolean = distanceMetres >= DriveScore.MIN_DISTANCE_METRES

    /** Distance in km, for display. */
    fun distanceKm(): Double = distanceMetres / 1000.0
}
