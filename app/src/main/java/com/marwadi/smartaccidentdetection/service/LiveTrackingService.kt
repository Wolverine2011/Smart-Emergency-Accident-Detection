package com.marwadi.smartaccidentdetection.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.*
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.data.pref.TripHistoryStore
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LiveTrackingService : Service() {
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var prefs: AppPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val messageLock = Mutex()
    private var policy = TripAlertPolicy()
    private var started = false
    private var speedQuality = SpeedQuality()

    /** Drive Score accumulator for the trip currently in progress. */
    private var metrics: TripMetricsAccumulator? = null
    private var previousFix: Location? = null
    private var fixRequest: com.google.android.gms.tasks.CancellationTokenSource? = null
    private var sensorManager: SensorManager? = null
    private var systemLocationListener: LocationListener? = null

    /**
     * Feeds the accelerometer into the Drive Score accumulator. Registered only
     * while a trip is active, so it costs nothing the rest of the time.
     */
    private val motionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null || !started) return
            if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
            metrics?.addAccelerationSample(
                System.currentTimeMillis(),
                event.values[0], event.values[1], event.values[2]
            )
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    companion object {
        const val NOTIFICATION_ID = 2002
        const val ACTION_START = "ACTION_START_TRACKING"
        const val ACTION_CHECK_IN = "ACTION_TRIP_CHECK_IN"
        private val _trackingData = MutableStateFlow<LiveTrackingData?>(null)
        val trackingData = _trackingData.asStateFlow()
        private val _isTracking = MutableStateFlow(false)
        val isTracking = _isTracking.asStateFlow()
        private val _lastAlertSentTime = MutableStateFlow<Long?>(null)
        val lastAlertSentTime = _lastAlertSentTime.asStateFlow()
        private val _state = MutableStateFlow(TrackingState())
        val state = _state.asStateFlow()

        /**
         * The most recently finished trip, so the Trips screen can offer its
         * summary. Cleared by [consumeLastCompletedTrip] once shown, so
         * returning to the screen later does not re-open the summary.
         */
        private val _lastCompletedTrip = MutableStateFlow<TripSummary?>(null)
        val lastCompletedTrip = _lastCompletedTrip.asStateFlow()

        fun consumeLastCompletedTrip(): TripSummary? {
            val trip = _lastCompletedTrip.value
            _lastCompletedTrip.value = null
            return trip
        }

        fun startTracking(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, LiveTrackingService::class.java).setAction(ACTION_START))
        }
        fun stopTracking(context: Context) { context.stopService(Intent(context, LiveTrackingService::class.java)) }
        fun refreshLocation(context: Context) {
            if (_isTracking.value) context.startService(Intent(context, LiveTrackingService::class.java).setAction("FIND_LOCATION"))
        }
        fun checkIn(context: Context) {
            if (_isTracking.value) context.startService(Intent(context, LiveTrackingService::class.java).setAction(ACTION_CHECK_IN))
        }
        fun isFresh(data: LiveTrackingData?): Boolean = data != null &&
            SystemClock.elapsedRealtime() - data.elapsedRealtimeMillis in 0L until 30_000L &&
            (data.lat != 0.0 || data.lng != 0.0)
    }

    private fun processLocation(loc: Location) {
        if (!started) return
        if (loc.latitude == 0.0 && loc.longitude == 0.0) return

        val now = SystemClock.elapsedRealtime()
        val sampleAt = loc.elapsedRealtimeNanos / 1_000_000
        if (now - sampleAt !in 0L until 30_000L || sampleAt <= (_trackingData.value?.elapsedRealtimeMillis ?: -1L)) return
        if (!loc.hasAccuracy() || !loc.accuracy.isFinite() || loc.accuracy < 0f) return
        val accuracy = loc.accuracy
        val speedKmh = speedQuality.accept(now, sampleAt, accuracy,
            if (loc.hasSpeed()) loc.speed else null,
            if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else null)
        val data = LiveTrackingData(
            lat = loc.latitude,
            lng = loc.longitude,
            speedKmh = speedKmh,
            timestamp = if (loc.time > 0) loc.time else System.currentTimeMillis(),
            accuracyMetres = accuracy,
            elapsedRealtimeMillis = sampleAt
        )

        _trackingData.value = data
        if (accuracy <= 35f && now - sampleAt <= 5000L) recordMetrics(loc, data) else previousFix = null

        // Cache location globally for SOS and Dashboard
        SosLocationProvider.cacheLocation(loc)

        _state.value = _state.value.copy(
            location = data,
            locationFresh = true,
            locationStatus = if (accuracy > 100f) "Approximate location · ±${accuracy.toInt()} m" else "Location available",
            driveScore = metrics?.score(),
            distanceMetres = metrics?.distanceMetres ?: 0.0,
            maxSpeedKmh = metrics?.maxSpeedKmh ?: 0f,
            overspeedSeconds = metrics?.overspeedSeconds ?: 0,
            harshEvents = metrics?.harshEvents ?: 0,
            speedHistory = metrics?.speedHistory() ?: emptyList()
        )

        updateNotification(data.speedKmh)
        val limit = FamilyRepository.effectiveLimit(prefs.speedLimitKmh)
        FamilyRepository.publish(data, limit)

        val event = policy.next(sampleAt, data.speedKmh, limit, prefs.familyUpdateIntervalMinutes)
        if (event == TripAlertPolicy.Event.OVERSPEED) {
            _lastAlertSentTime.value = System.currentTimeMillis()
            FamilyRepository.overspeed(data, limit)
            alertDriver(data.speedKmh, limit)
        }
        if (event != null) scope.launch {
            messageLock.withLock {
                val latest = _trackingData.value
                if (latest != null && isFresh(latest)) {
                    sendMessage(latest, if (event == TripAlertPolicy.Event.OVERSPEED)
                        FamilyMessageFormatter.Kind.OVERSPEED else FamilyMessageFormatter.Kind.UPDATE)
                }
            }
        }
    }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            processLocation(loc)
        }
        override fun onLocationAvailability(availability: LocationAvailability) {
            if (!availability.isLocationAvailable && _trackingData.value == null) {
                policy.locationUnavailable()
                _state.value = _state.value.copy(locationFresh = false, locationStatus = "Acquiring GPS fix...")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    }

    /**
     * Adds one GPS fix to the Drive Score accumulator.
     */
    private fun recordMetrics(location: Location, data: LiveTrackingData) {
        val accumulator = metrics ?: return
        val travelled = previousFix?.distanceTo(location) ?: 0f
        previousFix = location
        accumulator.addLocationSample(
            timestampMs = data.elapsedRealtimeMillis,
            effectiveLimitKmh = FamilyRepository.effectiveLimit(prefs.speedLimitKmh),
            distanceSinceLastFixMetres = travelled,
            speedKmh = data.speedKmh
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "STOP" -> stopSelf()
            ACTION_START -> if (!started) startTrip()
            "FIND_LOCATION" -> if (started) requestCurrentFix()
            ACTION_CHECK_IN -> scope.launch {
                messageLock.withLock {
                    val data = _trackingData.value
                    if (!isFresh(data)) {
                        _state.value = _state.value.copy(lastMessageStatus = "Wait for a fresh GPS fix before checking in")
                    } else if (policy.checkInAllowed(SystemClock.elapsedRealtime())) {
                        val fix = data ?: return@withLock
                        if (FamilyRepository.protectedContacts().isNotEmpty()) FamilyRepository.checkIn(fix)
                        sendMessage(fix, FamilyMessageFormatter.Kind.CHECK_IN)
                    } else {
                        _state.value = _state.value.copy(lastMessageStatus = "Wait a minute between family messages")
                    }
                }
            }
            else -> if (!started) stopSelf()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun requestCurrentFix() {
        fixRequest?.cancel()
        if (!SosLocationProvider.hasPermission(this)) return
        val token = com.google.android.gms.tasks.CancellationTokenSource()
        fixRequest = token
        val request = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(25_000).setDurationMillis(15_000).build()
        fused.getCurrentLocation(request, token.token).addOnSuccessListener { loc ->
            if (fixRequest === token && loc != null) processLocation(loc)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTrip() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            _state.value = TrackingState(locationStatus = "Allow location permission to start tracking")
            stopSelf()
            return
        }
        try {
            startForeground(NOTIFICATION_ID, notification(null))
            started = true
            policy = TripAlertPolicy()
            speedQuality = SpeedQuality()
            FamilyRepository.beginTrip()
            metrics = TripMetricsAccumulator(FamilyRepository.effectiveLimit(prefs.speedLimitKmh))
            previousFix = null
            registerMotionSensor()
            _trackingData.value = null
            _lastAlertSentTime.value = null
            _isTracking.value = true
            prefs.isLiveTrackingActive = true
            _state.value = TrackingState(tripActive = true, tripStartedAt = System.currentTimeMillis(),
                locationStatus = "Acquiring GPS satellites...")

            // Immediate check of last known location so UI doesn't wait with empty values
            requestCurrentFix()
            fused.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && _trackingData.value == null) {
                    processLocation(loc)
                }
            }
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val lastCandidate = lm?.let { manager ->
                listOfNotNull(
                    runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull(),
                    runCatching { manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull(),
                    runCatching { manager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
                ).maxByOrNull { it.time }
            }
            if (lastCandidate != null && _trackingData.value == null) {
                processLocation(lastCandidate)
            }

            // High accuracy location updates (NO waitForAccurateLocation to avoid blocking!)
            val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000)
                .setWaitForAccurateLocation(false)
                .setMinUpdateIntervalMillis(1000)
                .setMaxUpdateDelayMillis(0)
                .setMinUpdateDistanceMeters(0f)
                .build()

            fused.requestLocationUpdates(locationRequest, callback, Looper.getMainLooper())
                .addOnFailureListener {
                    _state.value = _state.value.copy(locationStatus = "Could not start GPS; check location settings")
                }

            // Fallback native system location listener
            systemLocationListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    processLocation(location)
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            systemLocationListener?.let { listener ->
                listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).forEach { provider ->
                    runCatching { lm?.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper()) }
                }
            }

            // Periodic freshness monitor (relaxed to 20 seconds to prevent unnecessary alerts)
            scope.launch {
                while (isActive) {
                    delay(2000)
                    if (!isFresh(_trackingData.value)) {
                        policy.locationUnavailable()
                        if (_state.value.locationFresh || _trackingData.value == null) {
                            updateNotification(null)
                            _state.value = _state.value.copy(locationFresh = false, locationStatus = if (SosLocationProvider.enabled(this@LiveTrackingService)) "Searching for location. Move near a window or outdoors." else "Turn on device location to resume sharing")
                        }
                    }
                }
            }
        } catch (_: Exception) {
            _state.value = _state.value.copy(locationStatus = "Could not start trip. Check location permission and GPS.")
            stopSelf()
        }
    }

    private suspend fun sendMessage(data: LiveTrackingData, kind: FamilyMessageFormatter.Kind) {
        if (!started || !isFresh(data)) return
        val contacts = withContext(Dispatchers.IO) {
            (FamilyRepository.protectedContacts() + AppDatabase.getDatabase(this@LiveTrackingService).contactDao().getActiveContacts()
                .filter { it.id.toString() in prefs.familyContactIds })
                .mapNotNull { c -> PhoneNumbers.normalize(c.phoneNumber)?.let { c.copy(phoneNumber = it) } }
                .distinctBy { it.phoneNumber }
        }
        if (!started || !isFresh(data)) return
        val cloudCheckIn = kind == FamilyMessageFormatter.Kind.CHECK_IN && FamilyRepository.protectedContacts().isNotEmpty()
        if (contacts.isEmpty() && FamilyRepository.protectedContacts().isNotEmpty()) {
            _state.value = _state.value.copy(lastMessageStatus = if (cloudCheckIn) "Check-in queued for the family dashboard"
                else "Dashboard sharing enabled · no SMS recipients")
            return
        }
        _state.value = _state.value.copy(sendingMessage = true)
        val result = try {
            FamilySmsSender(applicationContext).send(contacts,
                FamilyMessageFormatter.create(kind, prefs.userName, prefs.vehicleType, FamilyRepository.effectiveLimit(prefs.speedLimitKmh), data))
        } catch (_: Exception) { FamilySmsSender.Result(0, contacts.size, 0, "Message failed; check SIM and SMS permission") }
        val now = System.currentTimeMillis()
        if (kind == FamilyMessageFormatter.Kind.OVERSPEED && result.sent > 0) _lastAlertSentTime.value = now
        _state.value = _state.value.copy(sendingMessage = false, lastMessageStatus =
            if (cloudCheckIn) "Dashboard check-in queued · ${result.detail}" else result.detail,
            lastMessageAt = if (result.sent > 0) now else _state.value.lastMessageAt,
            lastOverspeedAt = _lastAlertSentTime.value)
    }

    private fun notification(speed: Float?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveTrackingService::class.java).setAction("STOP"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_LIVE_TRACKING_ID)
            .setContentTitle("Family trip active")
            .setContentText("GPS: ${speed?.toInt()?.let { "$it km/h" } ?: "live"} · Family sharing on during this trip")
            .setSmallIcon(R.drawable.ic_shield).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_shield, "End trip", stop).build()
    }
    private fun updateNotification(speed: Float?) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(speed)) }
    }
    private fun alertDriver(speed: Float?, limit: Int) {
        val open = PendingIntent.getActivity(this, 202, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 350, 150, 350), -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(longArrayOf(0, 350, 150, 350), -1)
            }
        }
        runCatching { getSystemService(NotificationManager::class.java).notify(2003,
            NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
                .setSmallIcon(R.drawable.ic_warning).setContentTitle("⚠️ Slow down! Speed limit exceeded")
                .setContentText("Current speed: ${speed?.toInt() ?: 0} km/h · Limit: $limit km/h")
                .setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_MAX).build()) }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        if (started) FamilyRepository.endTrip(_trackingData.value)
        started = false
        persistTripSummary()
        sensorManager?.unregisterListener(motionListener)
        metrics = null
        previousFix = null
        scope.cancel()
        fixRequest?.cancel()
        fused.removeLocationUpdates(callback)
        runCatching {
            systemLocationListener?.let {
                (getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.removeUpdates(it)
            }
        }
        prefs.isLiveTrackingActive = false
        _isTracking.value = false
        _trackingData.value = null
        _state.value = _state.value.copy(tripActive = false, locationFresh = false, location = null,
            locationStatus = "Trip ended. Family sharing is off.", sendingMessage = false)
        super.onDestroy()
    }

    private fun registerMotionSensor() {
        val manager = sensorManager ?: return
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        manager.registerListener(motionListener, accelerometer, SensorManager.SENSOR_DELAY_UI)
    }

    /**
     * Writes the finished trip to history so the summary screen can show it.
     */
    private fun persistTripSummary() {
        val accumulator = metrics ?: return
        val startedAt = _state.value.tripStartedAt ?: return
        if (accumulator.distanceMetres < 50.0) return
        val summary = TripSummary(
            startedAt = startedAt,
            endedAt = System.currentTimeMillis(),
            distanceMetres = accumulator.distanceMetres,
            maxSpeedKmh = accumulator.maxSpeedKmh,
            overspeedSeconds = accumulator.overspeedSeconds,
            harshEvents = accumulator.harshEvents,
            score = accumulator.score(),
            speedLimitKmh = accumulator.currentLimitKmh
        )
        runCatching { TripHistoryStore(applicationContext).add(summary) }
        _lastCompletedTrip.value = summary
    }
}
