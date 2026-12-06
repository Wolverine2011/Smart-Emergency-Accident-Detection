package com.marwadi.smartaccidentdetection.service

import org.junit.Assert.*
import org.junit.Test

class TripAlertPolicyTest {
    @Test fun checkInCanFollowTheFirstSnapshotAndIntervalsRespectTheSelection() {
        for (interval in listOf(5,10,15)) {
            val policy = TripAlertPolicy()
            assertEquals(TripAlertPolicy.Event.SNAPSHOT, policy.next(0, 30f, 60, interval))
            assertTrue(policy.checkInAllowed(2000))
            assertFalse(policy.checkInAllowed(3000))
            val due = interval * 60_000L
            assertNull(policy.next(due - 1, 30f, 60, interval))
            assertEquals(TripAlertPolicy.Event.SNAPSHOT, policy.next(due, 30f, 60, interval))
        }
    }
    @Test fun firstFixAndPeriodicSnapshots() {
        val policy = TripAlertPolicy()
        assertEquals(TripAlertPolicy.Event.SNAPSHOT, policy.next(0, null, 60, 5))
        assertNull(policy.next(299_999, null, 60, 5))
        assertEquals(TripAlertPolicy.Event.SNAPSHOT, policy.next(300_000, null, 60, 5))
    }
    @Test fun overspeedRequiresContinuousSamplesAndDoesNotRepeatWhileLatched() {
        val policy = TripAlertPolicy()
        policy.next(0, 75f, 60, 5)
        assertNull(policy.next(9_000, 75f, 60, 5))
        assertEquals(TripAlertPolicy.Event.OVERSPEED, policy.next(10_000, 75f, 60, 5))
        assertNull(policy.next(20_000, 75f, 60, 5))
    }
    @Test fun shortSpikesAndUnknownSpeedDoNotTriggerAlerts() {
        val policy = TripAlertPolicy()
        policy.next(0, 75f, 60, 5)
        assertNull(policy.next(5_000, 60f, 60, 5))
        assertNull(policy.next(10_000, 75f, 60, 5))
        assertNull(policy.next(15_000, null, 60, 5))
        assertNull(policy.next(20_000, 75f, 60, 5))
        assertNull(policy.next(25_000, Float.NaN, 60, 5))
    }
    @Test fun staleGpsCannotCountAsSustainedSpeeding() {
        val policy = TripAlertPolicy()
        policy.next(0, 75f, 60, 5)
        assertNull(policy.next(20_000, 75f, 60, 5))
        policy.locationUnavailable()
        assertNull(policy.next(25_000, 75f, 60, 5))
    }
    @Test fun repeatedCheckInsHaveAMinuteGap() {
        val policy = TripAlertPolicy()
        assertTrue(policy.checkInAllowed(0))
        assertFalse(policy.checkInAllowed(59_999))
        assertTrue(policy.checkInAllowed(60_000))
    }
    @Test fun anotherOverspeedRequiresRecoveryAndFiveMinuteCooldown() {
        val policy = TripAlertPolicy()
        policy.next(0, 75f, 60, 30)
        assertEquals(TripAlertPolicy.Event.OVERSPEED, policy.next(10_000, 75f, 60, 30))
        policy.next(15_000, 50f, 60, 30)
        policy.next(20_000, 75f, 60, 30)
        assertNull(policy.next(30_000, 75f, 60, 30))
        policy.next(305_000, 75f, 60, 30)
        assertEquals(TripAlertPolicy.Event.OVERSPEED, policy.next(315_000, 75f, 60, 30))
    }
}
