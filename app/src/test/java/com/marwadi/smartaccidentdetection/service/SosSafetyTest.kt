package com.marwadi.smartaccidentdetection.service

import org.junit.Assert.*
import org.junit.Test

class SosSafetyTest {
    @Test fun staleFutureAndInventedFixesAreRejected() {
        assertFalse(SosLocationFix(0.0, 0.0, 100_000).isUsable(100_000))
        assertFalse(SosLocationFix(22.0, 70.0, 1).isUsable(600_002))
        assertTrue(SosLocationFix(22.0, 70.0, 1).isUsable(600_001))
        assertFalse(SosLocationFix(22.0, 70.0, 100_001).isUsable(100_000))
        assertFalse(SosLocationFix(Double.NaN, 70.0, 100_000).isUsable(100_000))
        assertFalse(SosLocationFix(91.0, 70.0, 100_000).isUsable(100_000))
        assertFalse(SosLocationFix(22.0, 70.0, 100_000, -1f).isUsable(100_000))
        assertTrue(SosLocationFix(0.0, 70.0, 100_000, 10f).isUsable(100_000))
    }
    @Test fun countdownNeverRestartsOrGoesNegative() {
        assertEquals(15, SosSafety.secondsRemaining(15_000, 0))
        assertEquals(1, SosSafety.secondsRemaining(15_000, 14_999))
        assertEquals(0, SosSafety.secondsRemaining(15_000, 15_000))
        assertEquals(0, SosSafety.secondsRemaining(15_000, 20_000))
    }
    @Test fun practiceSummaryDoesNotClaimMessagesWereSent() {
        assertEquals("Practice complete. No messages or calls were made.", SosDispatchResult(isSimulation = true).summary())
    }
}
