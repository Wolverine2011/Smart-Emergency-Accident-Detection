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
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first

object SosLocationProvider {
    @Volatile private var cachedFix: SosLocationFix? = null
    private val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)

    fun hasPermission(context: Context) = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun enabled(context: Context) = LocationManagerCompat.isLocationEnabled(
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

    private fun measured(location: Location) = SosLocationFix(location.latitude, location.longitude,
        location.time, if (location.hasAccuracy()) location.accuracy else null)

    fun cacheLocation(loc: Location?) {
        val fix = loc?.let(::measured) ?: return
        if (fix.isUsable(System.currentTimeMillis(), 30_000)) cachedFix = fix
    }

    fun preFetch(context: Context) {
        CoroutineScope(Dispatchers.IO).launch { freshFix(context.applicationContext, 15_000) }
    }

    @SuppressLint("MissingPermission")
    suspend fun freshFix(context: Context, timeoutMillis: Long = 12_000): SosLocationFix? {
        if (!hasPermission(context) || !enabled(context)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val now = System.currentTimeMillis()
        val known = providers.mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let(::measured)
        } + listOfNotNull(cachedFix)
        known.filter { it.isUsable(now, 30_000) }.maxByOrNull { it.timestampMillis }?.let { return it }

        return withTimeoutOrNull(timeoutMillis) {
            callbackFlow<SosLocationFix> {
                fun offer(location: Location?) {
                    val fix = location?.let(::measured) ?: return
                    if (fix.isUsable(System.currentTimeMillis(), 30_000)) trySend(fix)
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
                val token = CancellationTokenSource()
                runCatching {
                    val client = LocationServices.getFusedLocationProviderClient(context)
                    client.lastLocation.addOnSuccessListener(::offer)
                    val request = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                        .setMaxUpdateAgeMillis(30_000).setDurationMillis(timeoutMillis).build()
                    client.getCurrentLocation(request, token.token).addOnSuccessListener(::offer)
                }
                awaitClose { token.cancel(); runCatching { manager.removeUpdates(listener) } }
            }.first().also { cachedFix = it }
        }
    }
}
