package com.marwadi.smartaccidentdetection.service

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.Manifest
import com.google.android.gms.location.*
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.sensor.AccidentDetector
import com.marwadi.smartaccidentdetection.ui.MainActivity
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class AccidentDetectionService : Service() {

    private lateinit var sensorManager: SensorManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private lateinit var accidentDetector: AccidentDetector
    private val speedQuality = SpeedQuality()
    private lateinit var prefs: AppPreferences

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastLocation: Location? = null
    private var lastAddress: String = ""
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastGeocodeElapsed = 0L

    companion object {
        const val TAG = "AccidentService"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START_DETECTION"
        const val ACTION_STOP = "ACTION_STOP_DETECTION"

        var isRunning: Boolean = false
            private set
        private val mutableRunning = MutableStateFlow(false)
        val running = mutableRunning.asStateFlow()

        fun startService(context: Context) {
            val intent = Intent(context, AccidentDetectionService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, AccidentDetectionService::class.java).apply {
                action = ACTION_STOP
            }
            context.stopService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartAccident:SensorWakeLock")
        wakeLock?.acquire(24 * 60 * 60 * 1000L) // 24 hour max safety

        setupSensors()
        setupLocationUpdates()

        // Seed the SOS location cache from fused lastLocation immediately
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && loc.latitude != 0.0 && loc.longitude != 0.0) {
                    lastLocation = loc
                    SosLocationProvider.cacheLocation(loc)
                    prefs.lastKnownLatitude = loc.latitude
                    prefs.lastKnownLongitude = loc.longitude
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "REFRESH_SETTINGS" && isRunning) {
            accidentDetector.updateThreshold(prefs.accelerationThresholdGForce)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification())
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        try { startForeground(NOTIFICATION_ID, createNotification()) }
        catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        isRunning = true
        mutableRunning.value = true
        prefs.isProtectionActive = true

        return START_STICKY
    }

    private fun setupSensors() {
        accidentDetector = AccidentDetector(
            thresholdGForce = prefs.accelerationThresholdGForce,
            onAccidentDetected = { impactGForce ->
                onAccidentDetected(impactGForce)
            }
        )

        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accelerometer?.let {
            sensorManager.registerListener(accidentDetector, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupLocationUpdates() {
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000)
            .setMinUpdateIntervalMillis(1000)
            .build()

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                if (!isRunning) return
                locationResult.lastLocation?.let { location ->
                    lastLocation = location
                    SosLocationProvider.cacheLocation(location)
                    prefs.lastKnownLatitude = location.latitude
                    prefs.lastKnownLongitude = location.longitude
                    resolveAddress(location.latitude, location.longitude)
                }
                val now = SystemClock.elapsedRealtime()
                for (fix in locationResult.locations) {
                    val time = fix.elapsedRealtimeNanos / 1_000_000
                    if (now - time !in 0L..2_000L) continue
                    val kmh = speedQuality.accept(now, time,
                        if (fix.hasAccuracy()) fix.accuracy else Float.NaN,
                        if (fix.hasSpeed()) fix.speed else null,
                        if (fix.hasSpeedAccuracy()) fix.speedAccuracyMetersPerSecond else null)
                    if (kmh != null) accidentDetector.onReliableSpeed(time, kmh)
                }
            }
        }

        try {
            fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
        } catch (e: SecurityException) {
            Log.e(TAG, "Location permission not available: ${e.message}")
        }
    }

    private fun resolveAddress(lat: Double, lng: Double) {
        if (android.os.SystemClock.elapsedRealtime() - lastGeocodeElapsed < 60_000) return
        lastGeocodeElapsed = android.os.SystemClock.elapsedRealtime()
        serviceScope.launch { try {
            val geocoder = Geocoder(this@AccidentDetectionService, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(lat, lng, 1)
            if (!addresses.isNullOrEmpty()) {
                val addr = addresses[0]
                lastAddress = addr.getAddressLine(0) ?: "${addr.locality}, ${addr.adminArea}"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Geocoder lookup failed: ${e.message}")
        } }
    }

    private fun onAccidentDetected(impactGForce: Float) {
        Log.w(TAG, "EMERGENCY ACCIDENT DETECTED! G-Force: $impactGForce")

        if (SosSession.state.value?.let { it.result == null } == true) return
        val event = SosSession.start(this, impactGForce, false)
        val intent = Intent(this, SosCountdownActivity::class.java).apply {
            putExtra("sos_event_id", event.id)
            putExtra(SosCountdownActivity.EXTRA_G_FORCE, impactGForce)
            putExtra(SosCountdownActivity.EXTRA_LATITUDE, lastLocation?.latitude ?: 0.0)
            putExtra(SosCountdownActivity.EXTRA_LONGITUDE, lastLocation?.longitude ?: 0.0)
            putExtra(SosCountdownActivity.EXTRA_ADDRESS, lastAddress)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val open = PendingIntent.getActivity(this, 8, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val manager = getSystemService(NotificationManager::class.java)
        val builder = NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
            .setSmallIcon(R.drawable.ic_warning).setContentTitle("Possible crash detected")
            .setContentText("SOS countdown started. Tap to cancel if you are safe.")
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open).setAutoCancel(true)
            .setTimeoutAfter((AppPreferences(this).countdownSeconds + 60) * 1000L)
        if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) builder.setFullScreenIntent(open, true)
        manager.notify(1003, builder.build())
        if (SmartAccidentApp.visibleActivities > 0) runCatching { startActivity(intent) }
    }

    private fun createNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_PROTECTION_ID)
            .setContentTitle(getString(R.string.status_protected))
            .setContentText(getString(R.string.dash_monitoring_active_body, prefs.sensitivityLevel))
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        sensorManager.unregisterListener(accidentDetector)
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        } catch (e: Exception) {
            // Ignored
        }
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        isRunning = false
        mutableRunning.value = false
        prefs.isProtectionActive = false
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
