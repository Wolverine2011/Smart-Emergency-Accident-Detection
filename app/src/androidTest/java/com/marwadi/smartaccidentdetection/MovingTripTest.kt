package com.marwadi.smartaccidentdetection

import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.data.pref.TripHistoryStore
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.service.LiveTrackingService
import com.marwadi.smartaccidentdetection.service.TripMotion
import com.marwadi.smartaccidentdetection.service.FamilySmsSender
import com.marwadi.smartaccidentdetection.service.FamilyMessageFormatter
import com.marwadi.smartaccidentdetection.data.model.LiveTrackingData
import com.marwadi.smartaccidentdetection.ui.family.LoginActivity
import com.marwadi.smartaccidentdetection.ui.tracking.LiveTrackingFragment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MovingTripTest {
    // Android Emulator routes inter-device SMS by console port. Exercise that transport
    // separately from the Trips UI, which requires a full international contact number.
    @Test fun sendFormattedTripMessagesToPeerEmulator() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("peerSms") == "true" &&
            Build.PRODUCT.startsWith("sdk_gphone"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val peer = EmergencyContact(name = "Virtual recipient", phoneNumber = "5586", relation = "Test")
        val point = LiveTrackingData(22.0, 70.0, 72f, timestamp = System.currentTimeMillis(),
            accuracyMetres = 4f, elapsedRealtimeMillis = SystemClock.elapsedRealtime())
        for (kind in FamilyMessageFormatter.Kind.entries) {
            val body = FamilyMessageFormatter.create(kind, "Virtual driver", "car", 50, point)
            val result = FamilySmsSender(app).send(listOf(peer), body)
            assertEquals(result.detail, 1, result.sent)
        }
    }

    @Test fun stationaryNoiseAndSignalGapsDoNotCreateSpeedOrDistance() {
        val motion = TripMotion()
        fun reading(second: Int, metres: Double) = motion.measure(Location("gps").apply {
            latitude = 22.0 + metres / 110_700
            longitude = 70.0
            accuracy = 5f
            elapsedRealtimeNanos = second * 1_000_000_000L
        }, second * 1000L)
        for (second in 1..15) {
            val fix = reading(second, if (second % 2 == 0) 4.0 else -4.0)
            assertEquals(0f, fix.distanceMetres, 0f)
            assertNull(fix.speedKmh)
        }
        val recovered = reading(60, 5000.0)
        assertEquals(0f, recovered.distanceMetres, 0f)
        assertNull(recovered.speedKmh)
        val jump = reading(61, 5500.0)
        assertEquals(0f, jump.distanceMetres, 0f)
        assertNull(jump.speedKmh)
    }
    /** Opt in on a clean Android Studio virtual modem with GPS mock permission and SEND_SMS. */
    @Suppress("DEPRECATION")
    @Test fun driveWithoutSpeedMetadataSharesAlertsAndSavesTheSummary() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("movingTrip") == "true" &&
            Build.PRODUCT.startsWith("sdk_gphone"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dao = AppDatabase.getDatabase(app).contactDao()
        val prefs = AppPreferences(app)
        check(!FamilyRepository.ready && runBlocking { dao.getActiveContacts().isEmpty() }) {
            "Use a signed-out test emulator with no contacts"
        }
        val history = TripHistoryStore(app)
        val previousTrips = history.all()
        val contact = EmergencyContact(name = "Virtual modem", phoneNumber = "+15555215586", relation = "Test")
        val id = runBlocking { dao.insertContact(contact) }
        val oldSelection = prefs.familyContactIds
        val oldLimit = prefs.speedLimitKmh
        val gps = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = LocationManager.GPS_PROVIDER
        try {
            prefs.familyContactIds = setOf(id.toString())
            prefs.speedLimitKmh = 50
            gps.addTestProvider(provider,false,true,false,false,false,false,false,Criteria.POWER_LOW,Criteria.ACCURACY_FINE)
            gps.setTestProviderEnabled(provider,true)
            fun sample(metres: Double) {
                gps.setTestProviderLocation(provider, Location(provider).apply {
                    latitude = 22.0 + metres / 110_700
                    longitude = 70.0
                    accuracy = 4f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
            }
            sample(0.0)
            ActivityScenario.launch(LoginActivity::class.java).use { screen ->
                screen.onActivity {
                    it.supportFragmentManager.beginTransaction().replace(android.R.id.content,LiveTrackingFragment()).commitNow()
                    it.findViewById<android.view.View>(R.id.switchLiveTracking).performClick()
                }
                val start = SystemClock.elapsedRealtime()
                var checkedIn = false
                var snapshotSent = false
                var checkInSent = false
                while (SystemClock.elapsedRealtime() - start < 37_000) {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    sample(elapsed / 1000.0 * 20.0)
                    val state = LiveTrackingService.state.value
                    snapshotSent = snapshotSent || state.lastMessageStatus.startsWith("Trip update · SMS sent")
                    checkInSent = checkInSent || state.lastMessageStatus.startsWith("Check-in · SMS sent")
                    if (snapshotSent && !checkedIn && elapsed > 3000) {
                        screen.onActivity { it.findViewById<android.view.View>(R.id.btnCheckIn).performClick() }
                        checkedIn = true
                    }
                    SystemClock.sleep(900)
                }
                val state = LiveTrackingService.state.value
                assertTrue("Trip active", state.tripActive)
                assertTrue("Measured distance ${state.distanceMetres}", state.distanceMetres in 500.0..880.0)
                assertTrue("Peak speed ${state.maxSpeedKmh}", state.maxSpeedKmh in 63f..83f)
                assertTrue("Time above limit ${state.overspeedSeconds}", state.overspeedSeconds >= 10)
                android.util.Log.i("MovingTripTest", "Distance ${state.distanceMetres.toInt()} m, peak ${state.maxSpeedKmh.toInt()} km/h, " +
                    "${state.overspeedSeconds} s over limit, score ${state.driveScore}")
                assertNotNull(state.driveScore)
                assertTrue(state.speedHistory.isNotEmpty())
                assertTrue("Snapshot SMS submitted: ${state.lastMessageStatus}", snapshotSent)
                assertTrue("Check-in SMS submitted", checkInSent)
                assertNotNull("Overspeed SMS submitted: ${state.lastMessageStatus}", state.lastOverspeedAt)
                screen.onActivity {
                    assertTrue(it.findViewById<TextView>(R.id.tvCurrentSpeed).text.toString().toInt() > 50)
                    it.findViewById<android.view.View>(R.id.switchLiveTracking).performClick()
                }
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (LiveTrackingService.isTracking.value && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
                assertFalse(LiveTrackingService.isTracking.value)
                val summary = TripHistoryStore(app).mostRecent()
                assertNotNull(summary)
                assertTrue(summary!!.distanceMetres >= 500)
                assertTrue(summary.overspeedSeconds >= 10)
                assertEquals(50, summary.speedLimitKmh)
            }
        } finally {
            LiveTrackingService.stopTracking(app)
            runCatching { gps.removeTestProvider(provider) }
            prefs.familyContactIds = oldSelection
            prefs.speedLimitKmh = oldLimit
            history.clear()
            previousTrips.asReversed().forEach(history::add)
            runBlocking { dao.deleteContact(contact.copy(id = id)) }
        }
    }
}
