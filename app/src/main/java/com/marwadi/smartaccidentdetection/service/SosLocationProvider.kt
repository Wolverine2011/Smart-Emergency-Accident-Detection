package com.marwadi.smartaccidentdetection.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull

object SosLocationProvider {
    @Volatile private var cachedFix: SosLocationFix? = null
    private val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)

    fun hasPermission(context: Context) = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun enabled(context: Context) = runCatching {
        LocationManagerCompat.isLocationEnabled(context.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
    }.getOrDefault(false)

    private fun measured(location: Location) = SosLocationFix(location.latitude, location.longitude,
        location.time, if (location.hasAccuracy()) location.accuracy else null)

    @Synchronized
    fun cacheLocation(loc: Location?) {
        val fix = loc?.let(::measured) ?: return
        if (fix.isUsable(System.currentTimeMillis(), 30_000) && fix.timestampMillis >= (cachedFix?.timestampMillis ?: 0L)) cachedFix = fix
    }

    @SuppressLint("MissingPermission")
    fun recentFix(context: Context): SosLocationFix? {
        if (!hasPermission(context) || !enabled(context)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val now = System.currentTimeMillis()
        val known = providers.mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let(::measured)
        } + listOfNotNull(cachedFix)
        return known.filter { it.isUsable(now, 30_000) }.maxByOrNull { it.timestampMillis }
    }

    suspend fun freshFix(context: Context, timeoutMillis: Long = 12_000): SosLocationFix? =
        recentFix(context) ?: withTimeoutOrNull(timeoutMillis) { updates(context).catch { e -> android.util.Log.w("SOS", "Location unavailable", e) }.firstOrNull() }

    /** Re-register after location is enabled, and only send a measurement taken since expiry. */
    suspend fun fixAfterExpiry(context: Context, expiredAt: Long): SosLocationFix? = withTimeoutOrNull(30_000) {
        if (!hasPermission(context)) return@withTimeoutOrNull null
        while (!enabled(context)) delay(250)
        recentFix(context)?.takeIf { it.timestampMillis >= expiredAt } ?: updates(context)
            .catch { e -> android.util.Log.w("SOS", "Location unavailable after expiry", e) }
            .firstOrNull { it.timestampMillis >= expiredAt }
    }

    @SuppressLint("MissingPermission")
    fun updates(context: Context) = callbackFlow<SosLocationFix> {
        if (!hasPermission(context)) {
            close()
            return@callbackFlow
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        fun offer(location: Location?) {
            val fix = location?.let(::measured) ?: return
            if (enabled(context) && fix.isUsable(System.currentTimeMillis(), 30_000)) {
                cacheLocation(location)
                trySend(fix)
            }
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = offer(location)
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        providers.forEach { provider -> runCatching {
            manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
        } }
        val client = runCatching { LocationServices.getFusedLocationProviderClient(context) }.getOrNull()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) = offer(result.lastLocation)
        }
        runCatching {
            client?.lastLocation?.addOnSuccessListener(::offer)
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000)
                .setWaitForAccurateLocation(false).build()
            client?.requestLocationUpdates(request, callback, Looper.getMainLooper())
        }
        awaitClose {
            runCatching { client?.removeLocationUpdates(callback) }
            runCatching { manager.removeUpdates(listener) }
        }
    }
}
