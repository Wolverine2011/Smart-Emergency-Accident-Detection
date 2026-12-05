package com.marwadi.smartaccidentdetection.service

import org.junit.Assert.assertEquals
import org.junit.Test

class TripMetricsTest {
    @Test fun subsecondFixesUseTheLimitInEffectAtTheTime() {
        val trip = TripMetricsAccumulator(80)
        trip.addLocationSample(0, 0f, 55f)
        trip.addLocationSample(500, 10f, 55f, 50)
        trip.addLocationSample(1250, 12f, 55f, 50)
        trip.addLocationSample(2250, 10f, 55f, 70)
        assertEquals(1, trip.overspeedSeconds)
        assertEquals(70, trip.currentLimitKmh)
    }
}
