package com.ola.espcamdrive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Phone position only; ESP32 has no GPS. All access happens on the main thread. */
class PhotoLocation(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listening = false
    private var latest by mutableStateOf<Location?>(null)
    private var now by mutableStateOf(SystemClock.elapsedRealtimeNanos())

    val hasPermission: Boolean
        get() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    val status: String
        get() {
            // Observe the clock even when permission or providers are disabled, so the UI
            // refreshes after the user changes system settings without a new GPS fix.
            val checkedAt = now
            return when {
                !hasPermission -> "Brak zgody na lokalizację — zdjęcia bez GPS"
                !androidx.core.location.LocationManagerCompat.isLocationEnabled(manager) ->
                    "Włącz lokalizację w telefonie — zdjęcia bez GPS"
                freshLocation(latest, checkedAt) == null -> "Czekam na świeżą pozycję telefonu — zdjęcia bez GPS"
                else -> "Pozycja telefonu gotowa, dokładność ±${latest!!.accuracy.toInt()} m"
            }
        }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) { accept(location) }
        override fun onProviderEnabled(provider: String) { tick() }
        override fun onProviderDisabled(provider: String) { latest = null; tick() }
        @Deprecated("Required on older Android versions")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private fun accept(location: Location) {
        val previous = latest
        if (previous == null || location.elapsedRealtimeNanos > previous.elapsedRealtimeNanos ||
            (location.elapsedRealtimeNanos == previous.elapsedRealtimeNanos && location.accuracy < previous.accuracy)
        ) latest = Location(location)
        tick()
    }

    fun tick() { now = SystemClock.elapsedRealtimeNanos() }

    @SuppressLint("MissingPermission") // Check immediately before every subscription/cache read.
    fun start() {
        tick()
        if (listening || !hasPermission) return
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                manager.getLastKnownLocation(provider)?.let(::accept)
                manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
                listening = true
            } catch (_: SecurityException) {
                // Permission can be revoked between checking it and calling the provider.
            } catch (_: IllegalArgumentException) {
                // Not every phone has both providers.
            }
        }
    }

    fun stop() {
        manager.removeUpdates(listener)
        listening = false
        latest = null
    }

    fun snapshot(): Location? {
        tick()
        if (!hasPermission || !androidx.core.location.LocationManagerCompat.isLocationEnabled(manager)) return null
        return freshLocation(latest, now)
    }

    companion object {
        internal const val MAX_AGE_NANOS = 30_000_000_000L

        internal fun freshLocation(location: Location?, nowNanos: Long): Location? = location?.takeIf {
            val age = nowNanos - it.elapsedRealtimeNanos
            age in 0..MAX_AGE_NANOS && it.hasAccuracy() && it.accuracy.isFinite() && it.accuracy >= 0 &&
                it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
        }?.let(::Location)
    }
}
