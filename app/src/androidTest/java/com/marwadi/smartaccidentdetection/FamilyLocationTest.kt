package com.marwadi.smartaccidentdetection

import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.service.LiveTrackingService
import com.marwadi.smartaccidentdetection.ui.contacts.ContactsAdapter
import com.marwadi.smartaccidentdetection.ui.family.LoginActivity
import com.marwadi.smartaccidentdetection.ui.map.MapNearbyFragment
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FamilyLocationTest {
    @Test fun linkedGuardianPhoneFitsOnASmallScreen() {
        ActivityScenario.launch(LoginActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = ContactsAdapter(emptyList()) {}.onCreateViewHolder(FrameLayout(activity), 0)
                row.bind(EmergencyContact(id = -1, name = "Family guardian", phoneNumber = "+919876543210", relation = "Linked family"))
                val width = (300 * activity.resources.displayMetrics.density).toInt()
                row.itemView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                row.itemView.layout(0, 0, width, row.itemView.measuredHeight)
                val phone = row.itemView.findViewById<TextView>(R.id.tvContactPhone)
                assertEquals(1, phone.lineCount)
                assertEquals("Manage link", row.itemView.findViewById<TextView>(R.id.btnDeleteContact).text.toString())
            }
        }
    }

    // Run on a clean emulator with location permission granted and geo fix 70 22.
    @Test fun emulatorFixReachesNearbyAndActiveTrip() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("geoFixture") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(LoginActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.supportFragmentManager.beginTransaction().replace(android.R.id.content, MapNearbyFragment()).commitNow()
            }
            var available = false
            val deadline = SystemClock.elapsedRealtime() + 25_000
            while (!available && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { activity ->
                    available = activity.findViewById<View>(R.id.btnOpenInMaps).isEnabled &&
                        activity.findViewById<TextView>(R.id.tvLiveAddress).text.contains("22.00000")
                }
                SystemClock.sleep(250)
            }
            assertTrue("Nearby should offer Maps for the measured emulator fix", available)
            try {
                scenario.onActivity { LiveTrackingService.startTracking(it) }
                val until = SystemClock.elapsedRealtime() + 25_000
                while (!LiveTrackingService.isFresh(LiveTrackingService.trackingData.value) && SystemClock.elapsedRealtime() < until)
                    SystemClock.sleep(250)
                val point = LiveTrackingService.trackingData.value
                assertTrue(LiveTrackingService.isFresh(point))
                assertEquals(22.0, point!!.lat, 0.001)
                assertEquals(70.0, point.lng, 0.001)
            } finally { LiveTrackingService.stopTracking(app) }
        }
    }
}
