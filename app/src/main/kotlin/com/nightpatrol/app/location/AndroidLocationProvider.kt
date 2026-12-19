package com.nightpatrol.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import com.nightpatrol.domain.model.LocationSnapshot
import com.nightpatrol.domain.port.LocationAcquisitionResult
import com.nightpatrol.domain.port.LocationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Acquires real device location actively for 8-10s; falls back to lastKnownLocation
 * tagged with isFallback=true (LOCATION_FALLBACK) if active fix times out.
 * Never fabricates or hardcodes coordinates.
 */
class AndroidLocationProvider(
    private val context: Context,
    private val defaultAddressLabel: () -> String = { "宿舍区域" },
) : LocationProvider {

    @SuppressLint("MissingPermission")
    override fun acquireLocation(activeTimeoutMs: Long): LocationAcquisitionResult {
        if (!hasLocationPermission()) {
            return LocationAcquisitionResult.Failed("缺少定位权限 (FINE/COARSE)")
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return LocationAcquisitionResult.Failed("系统 LocationManager 不可用")

        val enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        if (enabledProviders.isEmpty()) {
            return LocationAcquisitionResult.Failed("系统定位服务未开启")
        }

        val bestActive = AtomicReference<Location?>(null)
        val latch = CountDownLatch(1)
        val thread = HandlerThread("np-location").apply { start() }
        val handler = Handler(thread.looper)

        val listener = LocationListener { location ->
            bestActive.set(location)
            if (location.accuracy <= 60f) {
                latch.countDown()
            }
        }

        try {
            for (provider in enabledProviders) {
                runCatching {
                    lm.requestLocationUpdates(provider, 500L, 0f, listener, thread.looper)
                }
            }
            latch.await(activeTimeoutMs.coerceIn(8_000L, 10_000L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            runCatching { lm.removeUpdates(listener) }
            handler.post { thread.quitSafely() }
        }

        val active = bestActive.get()
        if (active != null) {
            return LocationAcquisitionResult.Acquired(active.toSnapshot(isFallback = false))
        }

        val fallback = enabledProviders
            .mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time }

        return if (fallback != null) {
            LocationAcquisitionResult.Acquired(fallback.toSnapshot(isFallback = true))
        } else {
            LocationAcquisitionResult.Failed("主动定位超时且无可用 lastKnownLocation")
        }
    }

    private fun Location.toSnapshot(isFallback: Boolean): LocationSnapshot {
        return LocationSnapshot(
            latitude = latitude,
            longitude = longitude,
            addressText = defaultAddressLabel(),
            accuracyMeters = accuracy,
            capturedAtEpochMs = time,
            isFallback = isFallback,
        )
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }
}
