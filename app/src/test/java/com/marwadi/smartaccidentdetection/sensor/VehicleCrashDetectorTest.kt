package com.marwadi.smartaccidentdetection.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.sqrt

class VehicleCrashDetectorTest {
    private val detector = VehicleCrashDetector(3.2f)

    private fun VehicleCrashDetector.motion(at: Long, totalG: Float): Float? {
        if (totalG < 1f) return motion(at, 0f, 0f, totalG)
        return motion(at, sqrt(totalG * totalG - 1f), 0f, 1f)
    }

    private fun drive(until: Long = 4_000, kmh: Float = 60f) {
        for (at in until - 3_000..until step 1_000) assertNull(detector.speed(at, kmh))
        assertNull(detector.motion(until, 1f))
    }

    private fun impact(at: Long = 4_500, peakG: Float = 5f) {
        assertNull(detector.motion(at, 2f))
        assertNull(detector.motion(at + 20, peakG))
        assertNull(detector.motion(at + 40, 2.5f))
        assertNull(detector.motion(at + 60, 1f))
    }

    private fun stopWithoutAlert() {
        assertNull(detector.speed(5_000, 4f))
        assertNull(detector.speed(6_000, 1f))
    }

    @Test fun sustainedImpactWhileDrivingThenSharpSpeedLossAlertsOnceWithPeak() {
        drive()
        impact()
        assertNull(detector.speed(5_000, 4f))
        assertEquals(5f, detector.speed(6_000, 1f)!!, 0.001f)
        assertNull(detector.speed(7_000, 0f))
        drive(until = 12_000)
        impact(at = 12_500)
        assertNull(detector.speed(13_000, 0f))
        assertNull(detector.speed(14_000, 0f))
        drive(until = 40_000)
        impact(at = 40_500)
        assertNull(detector.speed(41_000, 0f))
        assertEquals(5f, detector.speed(42_000, 0f)!!, 0.001f)
    }

    @Test fun parkedPhoneDroppedOnHardSurfaceDoesNotAlert() {
        drive(kmh = 0f)
        impact(peakG = 14f)
        stopWithoutAlert()
    }

    @Test fun phoneInFreeFallInsideBrakingCarDoesNotAlert() {
        drive()
        for (at in 4_280L..4_480L step 20) assertNull(detector.motion(at, 0.1f))
        impact(peakG = 12f)
        stopWithoutAlert()
    }

    @Test fun shortPotholeSpikeEvenWithSpeedLossDoesNotAlert() {
        drive()
        assertNull(detector.motion(4_500, 8f))
        assertNull(detector.motion(4_520, 1f))
        stopWithoutAlert()
    }

    @Test fun sensorGapsCannotTurnIsolatedSpikesIntoSustainedImpact() {
        drive()
        for (at in 4_200L..4_500L step 100) assertNull(detector.motion(at, 7f))
        stopWithoutAlert()
    }

    @Test fun sustainedVerticalBumpWhileBrakingWithPhoneOnItsSideDoesNotAlert() {
        for (at in 1_000L..4_000L step 1_000) detector.speed(at, 60f)
        detector.motion(4_480, 1f, 0f, 0f)
        for (at in 4_500L..4_580L step 20) assertNull(detector.motion(at, 4.5f, 0f, 0f))
        stopWithoutAlert()
    }

    @Test fun mountedPhoneOnItsSideCanDetectHorizontalImpact() {
        for (at in 1_000L..4_000L step 1_000) detector.speed(at, 50f)
        detector.motion(4_480, 1f, 0f, 0f)
        for (at in 4_500L..4_580L step 20) assertNull(detector.motion(at, 1f, 0f, 4f))
        assertNull(detector.speed(5_000, 0f))
        assertEquals(sqrt(17f), detector.speed(6_000, 0f)!!, 0.001f)
    }

    @Test fun roadBumpAtContinuingSpeedAndUnrelatedLaterStopDoNotAlert() {
        drive()
        impact()
        for (at in 5_000L..8_000L step 1_000) assertNull(detector.speed(at, 58f))
        assertNull(detector.speed(9_000, 0f))
        assertNull(detector.speed(10_000, 0f))
    }

    @Test fun hardBrakingAloneDoesNotAlert() {
        drive()
        for (at in 4_300L..4_700L step 20) assertNull(detector.motion(at, 1.5f))
        stopWithoutAlert()
    }

    @Test fun stalePreImpactSpeedDoesNotArm() {
        drive(until = 3_000)
        impact(at = 8_000)
        assertNull(detector.speed(9_000, 0f))
        assertNull(detector.speed(10_000, 0f))
    }

    @Test fun speedOutlierAndDuplicateFixCannotConfirm() {
        drive()
        impact()
        assertNull(detector.speed(5_000, 0f))
        assertNull(detector.speed(5_000, 0f))
        assertNull(detector.speed(6_000, 60f))
        assertNull(detector.speed(9_000, 0f))
    }

    @Test fun lateGpsFixShowingCarAlreadyStoppedBeforeImpactPreventsAlert() {
        drive()
        impact()
        assertNull(detector.speed(4_400, 1f))
        stopWithoutAlert()
    }

    @Test fun delayedPreImpactDrivingFixCanCompleteTheDrivingHistory() {
        detector.speed(2_000, 50f)
        detector.speed(3_000, 50f)
        detector.motion(4_480, 1f)
        impact()
        detector.speed(4_000, 50f)
        assertNull(detector.speed(5_000, 0f))
        assertEquals(5f, detector.speed(6_000, 0f)!!, 0.001f)
    }

    @Test fun missingSpeedEitherSideDoesNotAlert() {
        detector.motion(4_480, 1f)
        impact()
        stopWithoutAlert()
        drive(until = 12_000)
        impact(at = 12_500)
        assertNull(detector.speed(21_000, 0f))
        assertNull(detector.speed(22_000, 0f))
    }

    @Test fun sensitivityControlsRequiredPeak() {
        detector.peakThresholdG = 4.2f
        drive()
        impact(peakG = 3.5f)
        stopWithoutAlert()
    }
}
