package com.marwadi.smartaccidentdetection.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import kotlinx.coroutines.*
import kotlin.coroutines.resume

object SosLocationProvider {

    private const val TAG = "SosLocation"

    @Volatile
    private var cachedFix: SosLocationFix? = null

    fun cacheLocation(loc: Location?) {
        if (loc != null && loc.latitude != 0.0 && loc.longitude != 0.0) {
            cachedFix = SosLocationFix(
                loc.latitude,
                loc.longitude,
                if (loc.time > 0) loc.time else System.currentTimeMillis(),
                if (loc.hasAccuracy()) loc.accuracy else null
            )
            Log.d(TAG, "Location cached: ${loc.latitude}, ${loc.longitude}")
        }
    }

    fun updateCache(lat: Double, lng: Double, accuracy: Float? = null, time: Long = System.currentTimeMillis()) {
        if (lat != 0.0 && lng != 0.0 && lat in -90.0..90.0 && lng in -180.0..180.0) {
            cachedFix = SosLocationFix(lat, lng, time, accuracy)
        }
    }

    /** Pre-fetch GPS actively as soon as countdown begins so coordinates are warm. */
    fun preFetch(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            // Use a generous 15-second timeout for pre-fetch
            val fix = freshFix(context, timeoutMillis = 15_000)
            Log.d(TAG, "Pre-fetch result: ${fix?.latitude}, ${fix?.longitude}")
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun freshFix(context: Context, timeoutMillis: Long = 8_000): SosLocationFix? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No location permission, falling back to prefs")
            return getFallbackFromPrefs(context)
        }

        val app = context.applicationContext
        val prefs = AppPreferences(app)
        val client = LocationServices.getFusedLocationProviderClient(app)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

        // 0. If cached fix is fresh (within last 2 minutes), return immediately
        cachedFix?.let {
            if (it.isUsable(System.currentTimeMillis(), maxAgeMillis = 120_000)) {
                Log.d(TAG, "Using cached fix: ${it.latitude}, ${it.longitude}")
                return it
            }
        }

        // 1. Gather all last-known locations in parallel
        var bestFix: SosLocationFix? = null

        lm?.let { manager ->
            val candidates = mutableListOf<Location>()
            runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }
                .getOrNull()?.let { candidates.add(it) }
            runCatching { manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }
                .getOrNull()?.let { candidates.add(it) }
            runCatching { manager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }
                .getOrNull()?.let { candidates.add(it) }

            val candidate = candidates.filter { it.latitude != 0.0 || it.longitude != 0.0 }
                .maxByOrNull { it.time }
            if (candidate != null) {
                bestFix = SosLocationFix(
                    candidate.latitude, candidate.longitude,
                    if (candidate.time > 0) candidate.time else System.currentTimeMillis(),
                    if (candidate.hasAccuracy()) candidate.accuracy else null
                )
                Log.d(TAG, "System LocationManager fix: ${candidate.latitude}, ${candidate.longitude} age=${System.currentTimeMillis() - candidate.time}ms")
            }
        }

        val fusedLast = withTimeoutOrNull(2000) {
            suspendCancellableCoroutine<Location?> { cont ->
                client.lastLocation
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (fusedLast != null && fusedLast.latitude != 0.0 && fusedLast.longitude != 0.0) {
            val fusedFix = SosLocationFix(
                fusedLast.latitude, fusedLast.longitude,
                if (fusedLast.time > 0) fusedLast.time else System.currentTimeMillis(),
                if (fusedLast.hasAccuracy()) fusedLast.accuracy else null
            )
            Log.d(TAG, "Fused lastLocation: ${fusedLast.latitude}, ${fusedLast.longitude} age=${System.currentTimeMillis() - fusedLast.time}ms")
            if (bestFix == null || (fusedLast.time > (bestFix?.timestampMillis ?: 0L))) {
                bestFix = fusedFix
            }
        }

        // If we have a fix within last 5 minutes, save it and return - good enough for SOS
        if (bestFix != null && bestFix!!.isUsable(System.currentTimeMillis(), 300_000)) {
            Log.d(TAG, "Using recent lastKnown fix (< 5 min)")
            cachedFix = bestFix
            prefs.lastKnownLatitude = bestFix!!.latitude
            prefs.lastKnownLongitude = bestFix!!.longitude
            return bestFix
        }

        // 2. Request active high-accuracy fix with timeout
        Log.d(TAG, "Requesting active GPS fix with timeout=${timeoutMillis}ms")
        val fresh = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Location?> { continuation ->
                val cts = CancellationTokenSource()
                continuation.invokeOnCancellation { cts.cancel() }
                try {
                    val req = CurrentLocationRequest.Builder()
                        .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                        .setMaxUpdateAgeMillis(30_000)
                        .setDurationMillis(timeoutMillis)
                        .build()
                    client.getCurrentLocation(req, cts.token)
                        .addOnSuccessListener { loc ->
                            if (loc != null) {
                                if (continuation.isActive) continuation.resume(loc)
                            } else {
                                // Fallback to balanced accuracy
                                client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                                    .addOnSuccessListener { bLoc -> if (continuation.isActive) continuation.resume(bLoc) }
                                    .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
                            }
                        }
                        .addOnFailureListener {
                            client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                                .addOnSuccessListener { bLoc -> if (continuation.isActive) continuation.resume(bLoc) }
                                .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
                        }
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

        if (fresh != null && fresh.latitude != 0.0 && fresh.longitude != 0.0) {
            val fix = SosLocationFix(
                fresh.latitude, fresh.longitude,
                if (fresh.time > 0) fresh.time else System.currentTimeMillis(),
                if (fresh.hasAccuracy()) fresh.accuracy else null
            )
            Log.d(TAG, "Active GPS fix obtained: ${fresh.latitude}, ${fresh.longitude}")
            cachedFix = fix
            prefs.lastKnownLatitude = fix.latitude
            prefs.lastKnownLongitude = fix.longitude
            return fix
        }

        // 3. Fallback to any known fix, even if old
        if (bestFix != null) {
            Log.d(TAG, "Using older lastKnown fix as fallback")
            cachedFix = bestFix
            prefs.lastKnownLatitude = bestFix!!.latitude
            prefs.lastKnownLongitude = bestFix!!.longitude
            return bestFix
        }

        // 4. Try one more thing: request a single location update with a fast callback
        Log.d(TAG, "Trying single-update fallback")
        val singleUpdate = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Location?> { continuation ->
                try {
                    val singleReq = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000)
                        .setMaxUpdates(1)
                        .setDurationMillis(timeoutMillis)
                        .build()
                    val singleCallback = object : LocationCallback() {
                        override fun onLocationResult(result: LocationResult) {
                            client.removeLocationUpdates(this)
                            if (continuation.isActive) continuation.resume(result.lastLocation)
                        }
                    }
                    continuation.invokeOnCancellation {
                        client.removeLocationUpdates(singleCallback)
                    }
                    client.requestLocationUpdates(singleReq, singleCallback, Looper.getMainLooper())
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

        if (singleUpdate != null && singleUpdate.latitude != 0.0 && singleUpdate.longitude != 0.0) {
            val fix = SosLocationFix(
                singleUpdate.latitude, singleUpdate.longitude,
                if (singleUpdate.time > 0) singleUpdate.time else System.currentTimeMillis(),
                if (singleUpdate.hasAccuracy()) singleUpdate.accuracy else null
            )
            Log.d(TAG, "Single-update fix: ${singleUpdate.latitude}, ${singleUpdate.longitude}")
            cachedFix = fix
            prefs.lastKnownLatitude = fix.latitude
            prefs.lastKnownLongitude = fix.longitude
            return fix
        }

        // 5. Final fallback: SharedPreferences coordinates
        Log.w(TAG, "All GPS methods failed, falling back to SharedPreferences")
        return getFallbackFromPrefs(context)
    }

    private fun getFallbackFromPrefs(context: Context): SosLocationFix? {
        val prefs = AppPreferences(context)
        val lat = prefs.lastKnownLatitude
        val lng = prefs.lastKnownLongitude
        return if (lat != 0.0 && lng != 0.0 && lat in -90.0..90.0 && lng in -180.0..180.0) {
            Log.d(TAG, "Using SharedPreferences fallback: $lat, $lng")
            SosLocationFix(lat, lng, System.currentTimeMillis(), 50f)
        } else {
            Log.e(TAG, "No location available at all!")
            null
        }
    }
}
