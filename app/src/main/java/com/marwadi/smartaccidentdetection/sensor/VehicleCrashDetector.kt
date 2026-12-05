package com.marwadi.smartaccidentdetection.sensor

import java.util.ArrayDeque
import kotlin.math.sqrt

/**
 * Conservative, rule-based detector. Both input streams use milliseconds since boot.
 * A qualified impact opens a short window for independent GPS corroboration.
 * Thresholds are engineering heuristics, not calibrated crash probabilities.
 */
internal class VehicleCrashDetector(var peakThresholdG: Float) {
    private data class Speed(val time: Long, val kmh: Float)
    private data class Impact(val time: Long, val peakG: Float)

    private val speeds = ArrayDeque<Speed>()
    private var lastMotionAt = -1L
    private var lowGravitySince = -1L
    private var dropUntil = -1L
    private var pulseSince = -1L
    private var pulsePeak = 0f
    private var lateralImpact = false
    private var gravityAt = -1L
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f
    private var pending: Impact? = null
    private var cooldownUntil = -1L

    // Called only with speed measurements accepted by SpeedQuality.
    fun speed(time: Long, kmh: Float): Float? {
        if (time <= (speeds.peekLast()?.time ?: -1L) || !kmh.isFinite() || kmh < 0f) return null
        while (speeds.isNotEmpty() && time - speeds.first.time > 12_000) speeds.removeFirst()
        speeds.addLast(Speed(time, kmh))
        return confirmedImpact(time)
    }

    fun motion(time: Long, xG: Float, yG: Float, zG: Float): Float? {
        val squaredG = xG * xG + yG * yG + zG * zG
        val totalG = sqrt(squaredG)
        if (time <= lastMotionAt || !totalG.isFinite()) return null
        if (time - lastMotionAt > MAX_SENSOR_GAP_MS) {
            pulseSince = -1L
            lowGravitySince = -1L
        }
        lastMotionAt = time
        // Estimate the phone's vertical axis during ordinary motion, then hold it
        // through the impact. A purely vertical road bump can be large in any phone axis.
        if (totalG in 0.85f..1.15f) {
            val elapsed = time - gravityAt
            val weight = if (gravityAt < 0 || elapsed > 1_000) 1f else elapsed / (350f + elapsed)
            gravityX += weight * (xG - gravityX)
            gravityY += weight * (yG - gravityY)
            gravityZ += weight * (zG - gravityZ)
            gravityAt = time
        }
        if (totalG < 0.45f) {
            if (lowGravitySince < 0) lowGravitySince = time
            if (time - lowGravitySince >= 60) dropUntil = time + 800
        } else {
            lowGravitySince = -1L
        }
        if (time <= dropUntil || time <= cooldownUntil || totalG < 1.8f) {
            pulseSince = -1L
            return null
        }

        if (pulseSince < 0) {
            pulseSince = time
            pulsePeak = totalG
            lateralImpact = false
        }
        val gravitySquared = gravityX * gravityX + gravityY * gravityY + gravityZ * gravityZ
        if (!lateralImpact && gravityAt >= 0 && time - gravityAt <= 1_000 && gravitySquared > 0.6f) {
            val alongGravity = xG * gravityX + yG * gravityY + zG * gravityZ
            lateralImpact = squaredG - alongGravity * alongGravity / gravitySquared >= 1.3f * 1.3f
        }
        pulsePeak = maxOf(pulsePeak, totalG)
        if (time - pulseSince !in 40L..250L || pulsePeak < peakThresholdG || !lateralImpact) return null
        val current = pending
        if (current != null && current.time == pulseSince) {
            if (pulsePeak > current.peakG) pending = current.copy(peakG = pulsePeak)
        } else {
            if (current != null && time - current.time <= CONFIRM_WINDOW_MS &&
                drivingSpeedBefore(current.time) != null) return null
            pending = Impact(pulseSince, pulsePeak)
        }
        // Location callbacks and sensor callbacks can arrive in either order.
        return confirmedImpact(time)
    }

    private fun drivingSpeedBefore(impactAt: Long): Float? {
        val before = speeds.filter { impactAt - it.time in 1L..4_500L }
        val latest = before.lastOrNull() ?: return null
        if (impactAt - latest.time > 2_000 || latest.time - before.first().time < 2_000) return null
        if (before.size < 3 || before.zipWithNext().any { (a, b) -> b.time - a.time > 2_000 }) return null
        // The lowest recent speed prevents an earlier high speed masking braking before impact.
        return before.minOf { it.kmh }.takeIf { it >= 24f }
    }

    private fun confirmedImpact(time: Long): Float? {
        val impact = pending ?: return null
        if (time - impact.time > CONFIRM_WINDOW_MS) {
            pending = null
            return null
        }
        if ((speeds.peekLast()?.time ?: -1L) <= impact.time) return null
        // A fix measured before impact may arrive after the sensor callback.
        val baselineKmh = drivingSpeedBefore(impact.time) ?: return null
        var firstSlowAt = -1L
        for (fix in speeds) {
            val delay = fix.time - impact.time
            if (delay !in 1L..CONFIRM_WINDOW_MS) continue
            if (fix.kmh > baselineKmh * 0.45f || baselineKmh - fix.kmh < 20f) {
                firstSlowAt = -1L
                continue
            }
            if (firstSlowAt < 0 || fix.time - firstSlowAt > 2_000) {
                if (delay > 3_000) return null
                firstSlowAt = fix.time
            } else if (fix.time - firstSlowAt >= 500) {
                pending = null
                cooldownUntil = maxOf(time, fix.time) + 30_000
                return impact.peakG
            }
        }
        return null
    }

    private companion object {
        const val MAX_SENSOR_GAP_MS = 50L
        const val CONFIRM_WINDOW_MS = 5_000L
    }
}
