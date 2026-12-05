package com.marwadi.smartaccidentdetection.service

import com.marwadi.smartaccidentdetection.data.model.LiveTrackingData
import org.junit.Assert.*
import org.junit.Test

class FamilyMessageFormatterTest {
    private val fix = LiveTrackingData(22.0, 70.0, null, timestamp = 100_000,
        accuracyMetres = 10f, elapsedRealtimeMillis = 50_000)
    @Test fun unknownSpeedIsNotReportedAsZeroAndLinksAreSnapshots() {
        val message = FamilyMessageFormatter.create(FamilyMessageFormatter.Kind.UPDATE, "Sam", "Bike", 60, fix)
        assertTrue(message.contains("speed: unavailable"))
        assertTrue(message.contains("SMS snapshot; not a live map"))
        assertTrue(message.contains("q=22.000000,70.000000"))
    }
    @Test fun bikeAndCarOverspeedMessagesAreDistinct() {
        val bike = FamilyMessageFormatter.create(FamilyMessageFormatter.Kind.OVERSPEED, "Sam", "Motorcycle", 60, fix.copy(speedKmh = 75f))
        val car = FamilyMessageFormatter.create(FamilyMessageFormatter.Kind.OVERSPEED, "Sam", "Car", 80, fix.copy(speedKmh = 95f))
        assertTrue(bike.contains("bike exceeded their 60 km/h"))
        assertTrue(car.contains("car exceeded their 80 km/h"))
        assertTrue(bike.contains("75 km/h"))
    }
}
