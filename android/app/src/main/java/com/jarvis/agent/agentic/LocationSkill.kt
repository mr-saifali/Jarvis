package com.jarvis.agent.agentic

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** On-phone location: where am I, a shareable Maps link, and "nearby X". */
object LocationSkill {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): Location? {
        if (!hasPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 2 * 60_000) return remember(context, last)
        if (Build.VERSION.SDK_INT >= 30 && providers.isNotEmpty()) {
            val provider = if (LocationManager.NETWORK_PROVIDER in providers) LocationManager.NETWORK_PROVIDER else providers.first()
            val fresh = withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    lm.getCurrentLocation(provider, null, context.mainExecutor) { loc -> if (cont.isActive) cont.resume(loc) }
                }
            }
            if (fresh != null) return remember(context, fresh)
        }
        return last?.let { remember(context, it) }
    }

    /** Reuses an existing GPS fix for offline place clustering — no extra request/tokens. */
    private fun remember(context: Context, loc: Location): Location {
        runCatching { OnDeviceMemory.observeLocationSample(context, loc.latitude, loc.longitude) }
        return loc
    }

    suspend fun describe(context: Context, loc: Location): String = withContext(Dispatchers.IO) {
        val place = runCatching {
            @Suppress("DEPRECATION")
            Geocoder(context, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
        }.getOrNull()
        if (place == null) {
            "%.5f, %.5f".format(Locale.US, loc.latitude, loc.longitude)
        } else {
            listOfNotNull(place.subLocality, place.locality, place.adminArea)
                .distinct().joinToString(", ")
                .ifBlank { place.getAddressLine(0) ?: "%.5f, %.5f".format(Locale.US, loc.latitude, loc.longitude) }
        }
    }

    fun mapsLink(loc: Location): String =
        "https://maps.google.com/?q=%.6f,%.6f".format(Locale.US, loc.latitude, loc.longitude)

    fun openNearby(context: Context, what: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode("$what near me")}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
