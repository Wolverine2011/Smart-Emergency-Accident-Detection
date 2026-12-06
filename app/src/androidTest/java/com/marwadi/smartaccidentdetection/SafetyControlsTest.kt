package com.marwadi.smartaccidentdetection

import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.service.GuardianTimerManager
import com.marwadi.smartaccidentdetection.service.AccidentDetectionService
import com.marwadi.smartaccidentdetection.service.SosSession
import com.marwadi.smartaccidentdetection.ui.contacts.ContactsFragment
import com.marwadi.smartaccidentdetection.ui.dashboard.DashboardFragment
import com.marwadi.smartaccidentdetection.ui.history.HistoryFragment
import com.marwadi.smartaccidentdetection.ui.map.MapNearbyFragment
import com.marwadi.smartaccidentdetection.ui.family.LoginActivity
import com.marwadi.smartaccidentdetection.ui.guardian.GuardianTimerActivity
import com.marwadi.smartaccidentdetection.ui.medical.MedicalIdActivity
import com.marwadi.smartaccidentdetection.ui.profile.ProfileFragment
import com.marwadi.smartaccidentdetection.ui.simulator.CrashSimulatorActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafetyControlsTest {
    private fun await(description: String, check: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 8_000
        while (!check() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100)
        assertTrue(description, check())
    }

    @Test fun dashboardProtectionNearbyHistoryAndEmergencyDialButtons() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sosFixture") == "true" &&
            Build.PRODUCT.startsWith("sdk_gphone"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = IntentFilter(Intent.ACTION_DIAL).apply { addDataScheme("tel") }
        val dialer = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(0, null), true)
        try {
            ActivityScenario.launch(LoginActivity::class.java).use { screen ->
                screen.onActivity {
                    it.setContentView(FrameLayout(it).apply { id = R.id.fragment_container })
                    it.supportFragmentManager.beginTransaction().replace(R.id.fragment_container, DashboardFragment()).commitNow()
                    it.findViewById<View>(R.id.btnToggleProtection).performClick()
                }
                await("Crash monitoring started") { AccidentDetectionService.isRunning }
                screen.onActivity {
                    it.findViewById<View>(R.id.btnToggleProtection).performClick()
                    for (id in listOf(R.id.btnDial108, R.id.btnDial100, R.id.btnDial112)) {
                        it.findViewById<View>(id).performClick()
                    }
                    it.findViewById<View>(R.id.btnNearby).performClick()
                    it.supportFragmentManager.executePendingTransactions()
                    assertTrue(it.supportFragmentManager.findFragmentById(R.id.fragment_container) is MapNearbyFragment)
                    it.supportFragmentManager.popBackStackImmediate()
                    assertTrue(it.supportFragmentManager.findFragmentById(R.id.fragment_container) is DashboardFragment)
                    it.supportFragmentManager.beginTransaction().replace(R.id.fragment_container, HistoryFragment()).commitNow()
                    it.findViewById<View>(R.id.btnClearHistory).performClick()
                }
                onView(withId(android.R.id.button2)).perform(click())
                assertEquals(3, dialer.hits)
                await("Crash monitoring stopped") { !AccidentDetectionService.isRunning }
            }
        } finally {
            instrumentation.removeMonitor(dialer)
            AccidentDetectionService.stopService(instrumentation.targetContext)
        }
    }

    /** Runs only on a disposable virtual device. Drives the same controls as the user. */
    @Test fun savedGuardianAndProfileAreUsableAcrossSafetyScreens() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sosFixture") == "true" &&
            Build.PRODUCT.startsWith("sdk_gphone"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dao = AppDatabase.getDatabase(app).contactDao()
        check(!FamilyRepository.ready && runBlocking { dao.getActiveContacts().isEmpty() })
        val prefs = AppPreferences(app)
        val phone = "+15555215584"
        ActivityScenario.launch(LoginActivity::class.java).use { screen ->
            screen.onActivity {
                it.supportFragmentManager.beginTransaction().replace(android.R.id.content, ContactsFragment()).commitNow()
                it.findViewById<View>(R.id.fabAddContact).performClick()
            }
            onView(withId(R.id.etContactName)).perform(replaceText("Virtual guardian"))
            onView(withId(R.id.etContactPhone)).perform(replaceText(phone))
            onView(withId(android.R.id.button1)).perform(click())
            await("Guardian saved") { runBlocking { dao.getActiveContacts().singleOrNull()?.phoneNumber == phone } }
            screen.onActivity {
                it.supportFragmentManager.beginTransaction().replace(android.R.id.content, ProfileFragment()).commitNow()
                it.findViewById<EditText>(R.id.etProfileName).setText("Test driver")
                it.findViewById<EditText>(R.id.etProfilePhone).setText("+91")
                it.findViewById<View>(R.id.btnSaveProfile).performClick()
                assertNotNull(it.findViewById<EditText>(R.id.etProfilePhone).error)
                it.findViewById<EditText>(R.id.etProfilePhone).setText(phone)
                it.findViewById<View>(R.id.btnSaveProfile).performClick()
            }
            await("Phone saved") { prefs.userPhone == phone }
        }
        ActivityScenario.launch(MedicalIdActivity::class.java).use { medical ->
            medical.onActivity {
                assertEquals("Test driver", it.findViewById<TextView>(R.id.tvMedicalName).text.toString())
                assertTrue(it.findViewById<TextView>(R.id.tvMedicalOwnPhone).text.contains(phone))
            }
        }
        ActivityScenario.launch(GuardianTimerActivity::class.java).use { guardian ->
            try {
                guardian.onActivity { it.findViewById<View>(R.id.btnGuardianArm).performClick() }
                await("Timer armed") { GuardianTimerManager.state.value.armed }
                val deadline = GuardianTimerManager.state.value.deadlineMillis
                guardian.onActivity { it.findViewById<View>(R.id.btnGuardianExtend).performClick() }
                assertEquals(deadline + 600_000, GuardianTimerManager.state.value.deadlineMillis)
                guardian.onActivity { it.findViewById<View>(R.id.btnGuardianArm).performClick() }
                assertFalse(GuardianTimerManager.state.value.armed)
            } finally { GuardianTimerManager.disarm(app) }
        }
        ActivityScenario.launch(CrashSimulatorActivity::class.java).use { simulation ->
            simulation.onActivity {
                it.findViewById<View>(R.id.btnSimulateDrop).performClick()
                assertEquals(it.getString(R.string.sim_no_alert), it.findViewById<TextView>(R.id.tvReplayResult).text.toString())
                it.findViewById<View>(R.id.btnSimulateCrash).performClick()
            }
            await("Crash replay opened a practice countdown") { SosSession.state.value?.let { it.practice && it.result == null } == true }
            onView(withId(R.id.btnCancelSos)).perform(click())
            assertNull(SosSession.state.value)
        }
        ActivityScenario.launch(LoginActivity::class.java).use { screen ->
            screen.onActivity {
                it.supportFragmentManager.beginTransaction().replace(android.R.id.content, ContactsFragment()).commitNow()
            }
            onView(withId(R.id.btnDeleteContact)).perform(click())
            onView(withId(android.R.id.button1)).perform(click())
            await("Guardian removed") { runBlocking { dao.getActiveContacts().isEmpty() } }
        }
    }
}
