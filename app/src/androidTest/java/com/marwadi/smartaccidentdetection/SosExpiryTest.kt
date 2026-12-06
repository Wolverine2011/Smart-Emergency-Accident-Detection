package com.marwadi.smartaccidentdetection

import android.content.Context
import android.content.Intent
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.service.SosSession
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SosExpiryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 50_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(description, condition())
    }

    @Suppress("DEPRECATION")
    @Test fun countdownSubmitsOnceWithLocationAndHandlesLateGps() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sosFixture") == "true" &&
            Build.PRODUCT.startsWith("sdk_gphone"))
        val app = instrumentation.targetContext
        val dao = AppDatabase.getDatabase(app).contactDao()
        check(!FamilyRepository.ready && runBlocking { dao.getActiveContacts().isEmpty() })
        val contact = EmergencyContact(name = "Virtual SOS contact", phoneNumber = "+15555215584", relation = "Test")
        val id = runBlocking { dao.insertContact(contact) }
        val prefs = AppPreferences(app)
        val originalCall = prefs.isAutoCallEnabled
        val originalSiren = prefs.isSirenEnabled
        val originalTime = prefs.countdownSeconds
        val gps = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = LocationManager.GPS_PROVIDER
        val originalLocation = gps.isLocationEnabled
        val uri = "content query --uri content://sms/sent --projection body --where address='+15555215584'"
        fun sent() = shell(uri)
        fun count(text: String, label: String) = text.split(label).size - 1
        fun launch(practice: Boolean = false) = ActivityScenario.launch<SosCountdownActivity>(
            Intent(app, SosCountdownActivity::class.java).putExtra(SosCountdownActivity.EXTRA_IS_SIMULATION, practice))
        fun sample(lat: Double) {
            gps.setTestProviderLocation(provider, Location(provider).apply {
                latitude = lat
                longitude = 70.0
                accuracy = 4f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            })
        }
        try {
            prefs.isAutoCallEnabled = false
            prefs.isSirenEnabled = false
            prefs.countdownSeconds = 10
            val before = count(sent(), "EMERGENCY SOS:")
            launch().use { screen ->
                screen.onActivity { it.findViewById<View>(R.id.btnCancelSos).performClick() }
                assertNull(SosSession.state.value)
            }
            launch(practice = true).use {
                await("Practice expired") { SosSession.state.value?.result?.isSimulation == true }
            }
            assertEquals(before, count(sent(), "EMERGENCY SOS:"))
            shell("cmd location set-location-enabled true")
            gps.addTestProvider(provider, false, true, false, false, false, false, false,
                Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
            gps.setTestProviderEnabled(provider, true)
            sample(22.0)
            launch().use { screen ->
                val eventId = SosSession.state.value!!.id
                screen.recreate()
                assertEquals(eventId, SosSession.state.value!!.id)
                sample(22.002)
                await("SOS result after expiry") { SosSession.state.value?.result != null }
                val result = SosSession.state.value!!.result!!
                assertEquals(result.detail, 1, result.contactsSent)
                assertEquals(22.002, result.location!!.latitude, 0.00001)
                assertTrue(sent().contains("https://maps.google.com/?q=22.002,70.0"))
                assertEquals(before + 1, count(sent(), "EMERGENCY SOS:"))
            }
            val previousUpdates = count(sent(), "Emergency SOS location for")
            shell("cmd location set-location-enabled false")
            launch().use {
                await("Immediate emergency text with location unavailable") {
                    sent().contains("Current location unavailable.") && count(sent(), "EMERGENCY SOS:") == before + 2
                }
                shell("cmd location set-location-enabled true")
                await("Follow-up text with GPS") {
                    sample(22.003)
                    SosSession.state.value?.result != null
                }
                val result = SosSession.state.value!!.result!!
                assertTrue(result.detail, result.detail.contains("Location update: SMS sent"))
                assertTrue(sent().contains("https://maps.google.com/?q=22.003,70.0"))
                assertEquals(previousUpdates + 1, count(sent(), "Emergency SOS location for"))
                assertEquals(before + 2, count(sent(), "EMERGENCY SOS:"))
            }
        } finally {
            runCatching { gps.removeTestProvider(provider) }
            shell("cmd location set-location-enabled $originalLocation")
            prefs.isAutoCallEnabled = originalCall
            prefs.isSirenEnabled = originalSiren
            prefs.countdownSeconds = originalTime
            runBlocking { dao.deleteContact(contact.copy(id = id)) }
        }
    }
}
