package com.marwadi.smartaccidentdetection.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.ActivityMainBinding
import com.marwadi.smartaccidentdetection.service.GuardianTimerManager
import com.marwadi.smartaccidentdetection.ui.contacts.ContactsFragment
import com.marwadi.smartaccidentdetection.ui.dashboard.DashboardFragment
import com.marwadi.smartaccidentdetection.ui.history.HistoryFragment
import com.marwadi.smartaccidentdetection.ui.profile.ProfileFragment
import com.marwadi.smartaccidentdetection.ui.tracking.LiveTrackingFragment
import com.marwadi.smartaccidentdetection.ui.widget.LiquidNavBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val fineLocationGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val smsGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

        if (!fineLocationGranted || !smsGranted) {
            Toast.makeText(
                this,
                "Note: Location and SMS permissions are required for automatic emergency SOS dispatch.",
                Toast.LENGTH_LONG
            ).show()
        }
        (supportFragmentManager.findFragmentById(R.id.fragment_container) as? DashboardFragment)?.refreshLocation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!com.marwadi.smartaccidentdetection.family.FamilyRepository.ready) {
            startActivity(android.content.Intent(this, com.marwadi.smartaccidentdetection.ui.family.LoginActivity::class.java))
            finish()
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        requestRequiredPermissions()
        initializeDefaultContactsIfEmpty()
        setupBottomNavigation()
        savedInstanceState?.let { binding.liquidNav.setSelectedItemIdSilently(it.getInt("selectedTab", R.id.nav_dashboard)) }
        GuardianTimerManager.refresh(this)

        if (savedInstanceState == null) {
            loadFragment(DashboardFragment())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::binding.isInitialized) outState.putInt("selectedTab", binding.liquidNav.selectedItemId)
    }

    override fun onResume() {
        super.onResume()
        // The timer can expire while the app is in the background.
        GuardianTimerManager.refresh(this)
    }

    /**
     * Insets are applied to the content and the nav panel rather than the root,
     * so the aurora keeps running edge to edge behind the system bars.
     */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.fragmentContainer.setPadding(bars.left, bars.top, bars.right, 0)
            binding.navPanel.updateLayoutParams<android.widget.FrameLayout.LayoutParams> {
                bottomMargin = bars.bottom + navPanelBaseMargin
                leftMargin = bars.left + navPanelSideMargin
                rightMargin = bars.right + navPanelSideMargin
            }
            insets
        }
    }

    private val navPanelBaseMargin: Int
        get() = (10 * resources.displayMetrics.density).toInt()

    private val navPanelSideMargin: Int
        get() = (14 * resources.displayMetrics.density).toInt()

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.SEND_SMS,
            Manifest.permission.CALL_PHONE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun initializeDefaultContactsIfEmpty() {
        lifecycleScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(this@MainActivity)
            val contacts = db.contactDao().getActiveContacts()
            val prefs = AppPreferences(this@MainActivity)
            if (!prefs.sampleContactsCleaned) {
                // Remove only the exact fixtures from the old first-launch experience.
                contacts.filter { (it.name == "Guardian (Emergency)" && it.phoneNumber == "+91 98765 43210") ||
                    (it.name == "Campus Security / Mentor" && it.phoneNumber == "+91 99887 76655")
                }.forEach { db.contactDao().deleteContact(it) }
                prefs.sampleContactsCleaned = true
            }
        }
    }

    /**
     * The nav bar is the custom [LiquidNavBar], but it reports the same
     * `R.id.nav_*` ids the Material component did, so the destination mapping
     * below is unchanged.
     */
    private fun setupBottomNavigation() {
        binding.liquidNav.setItems(
            listOf(
                LiquidNavBar.Item(R.id.nav_dashboard, R.drawable.ic_shield, getString(R.string.nav_dashboard)),
                LiquidNavBar.Item(R.id.nav_contacts, R.drawable.ic_contacts, getString(R.string.nav_contacts)),
                LiquidNavBar.Item(R.id.nav_tracking, R.drawable.ic_map, getString(R.string.nav_tracking)),
                LiquidNavBar.Item(R.id.nav_history, R.drawable.ic_history, getString(R.string.nav_history)),
                LiquidNavBar.Item(R.id.nav_profile, R.drawable.ic_profile, getString(R.string.nav_profile))
            )
        )
        binding.liquidNav.setOnItemSelectedListener { itemId ->
            val fragment: Fragment = when (itemId) {
                R.id.nav_dashboard -> DashboardFragment()
                R.id.nav_contacts -> ContactsFragment()
                R.id.nav_tracking -> LiveTrackingFragment()
                R.id.nav_history -> HistoryFragment()
                R.id.nav_profile -> ProfileFragment()
                else -> DashboardFragment()
            }
            loadFragment(fragment)
        }
    }

    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.screen_enter, R.anim.screen_exit)
            .replace(R.id.fragment_container, fragment)
            .commit()
    }
}
