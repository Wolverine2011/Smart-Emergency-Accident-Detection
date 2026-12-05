package com.marwadi.smartaccidentdetection.service

import org.junit.Assert.*
import org.junit.Test

class SpeedQualityTest {
    @Test fun acceptsAccurateFreshMeasuredSpeed() {
        assertEquals(72f, SpeedQuality().accept(1100, 1000, 8f, 20f, 0.5f)!!, 0.01f)
    }
    @Test fun rejectsMissingAndPoorAccuracy() {
        for (accuracy in listOf(null, 3f, Float.NaN, -1f))
            assertNull(SpeedQuality().accept(1100, 1000, 8f, 20f, accuracy))
        assertNull(SpeedQuality().accept(1100, 1000, 50f, 20f, 1f))
    }
    @Test fun rejectsStaleFutureDuplicateAndOutOfOrderSamples() {
        val quality = SpeedQuality()
        assertNull(quality.accept(10000, 1000, 8f, 20f, 1f))
        assertNull(quality.accept(10000, 10001, 8f, 20f, 1f))
        assertNotNull(quality.accept(10000, 9999, 8f, 20f, 1f))
        assertNull(quality.accept(10001, 9999, 8f, 20f, 1f))
        assertNull(quality.accept(10001, 9998, 8f, 20f, 1f))
    }
    @Test fun livePolicyNeedsFiveSecondsOfContinuousEvidence() {
        val policy = TripAlertPolicy(sustainedMillis = 5000, maxSampleGapMillis = 3000)
        policy.next(0, 75f, 60, 5)
        for (t in 1000L..4000L step 1000) assertNull(policy.next(t, 75f, 60, 5))
        assertEquals(TripAlertPolicy.Event.OVERSPEED, policy.next(5000, 75f, 60, 5))
        assertNull(policy.next(6000, 75f, 60, 5))
    }
    @Test fun missingSamplesAndChangedLimitRestartSustainedWindow() {
        val policy = TripAlertPolicy(sustainedMillis = 5000, maxSampleGapMillis = 3000)
        policy.next(0, 80f, 60, 5)
        assertNull(policy.next(4000, 80f, 60, 5))
        assertNull(policy.next(5000, 80f, 60, 5))
        assertNull(policy.next(6000, 80f, 70, 5))
        assertNull(policy.next(8000, 80f, 70, 5))
        assertNull(policy.next(10000, 80f, 70, 5))
        assertEquals(TripAlertPolicy.Event.OVERSPEED, policy.next(11000, 80f, 70, 5))
    }
}
