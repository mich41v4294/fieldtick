package app.fieldtick.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.GnssStatusCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Parameters for [LocationTracker.fixes]. */
data class LocationRequestConfig(
    /** Desired update interval. GPS on Pixels delivers at most 1 Hz by default. */
    val intervalMs: Long = 1_000,
    /** Minimum distance between updates; 0 = time-based only (best for stationary measurements). */
    val minDistanceM: Float = 0f,
    /** Also listen to the platform FUSED_PROVIDER when the OS has one (no Play services involved). */
    val useFusedProvider: Boolean = true,
    /** A fix older than this downgrades availability to [LocationAvailability.WaitingForFix]. */
    val staleAfterMs: Long = 10_000,
    /** While permission is missing, re-check this often instead of failing the flow. */
    val permissionRecheckMs: Long = 5_000,
)

/** What the location subsystem can currently deliver; drives the GPS chip in the UI. */
sealed interface LocationAvailability {
    /** No collector of [LocationTracker.fixes] is active. */
    data object Idle : LocationAvailability
    /** ACCESS_FINE_LOCATION not granted. */
    data object NoPermission : LocationAvailability
    /** Location master switch / GPS provider is off. */
    data object LocationDisabled : LocationAvailability
    /** Tracking, but no fix yet (or the last one is stale). */
    data class WaitingForFix(val satellitesUsed: Int? = null) : LocationAvailability
    /** Tracking with a fresh fix. */
    data class Ok(val accuracyM: Float, val ageMs: Long, val satellitesUsed: Int? = null) : LocationAvailability
}

/**
 * GNSS location source built on the platform [LocationManager] — deliberately **not** Google Play's
 * FusedLocationProviderClient, so it works on GrapheneOS without (or with sandboxed) Play services.
 *
 * Required permissions (caller must hold them before collecting; this class only checks):
 * - `ACCESS_FINE_LOCATION` (+ `ACCESS_COARSE_LOCATION` declared alongside it).
 * - When collecting from a foreground service: `FOREGROUND_SERVICE_LOCATION` and the service's
 *   `foregroundServiceType` must include `location` (started while the app is visible).
 * Background location permission is *not* needed when tracking from such a foreground service.
 *
 * Fixes from GPS and (if present) the platform fused provider are merged by [FixSelector] so the
 * output is monotonic in time and does not zig-zag between providers.
 *
 * Thread-safety: all public members are safe to call from any thread.
 *
 * @param callbackExecutor executor for platform callbacks; null = a private single thread per collection.
 * @param elapsedRealtime monotonic clock (injectable for tests).
 */
class LocationTracker(
    context: Context,
    private val callbackExecutor: Executor? = null,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
) {
    private val appContext = context.applicationContext
    private val lm: LocationManager? = ContextCompat.getSystemService(appContext, LocationManager::class.java)

    private val _availability = MutableStateFlow<LocationAvailability>(LocationAvailability.Idle)
    private val _lastFix = MutableStateFlow<GeoFix?>(null)

    /** Current availability; [LocationAvailability.Idle] when nobody collects [fixes]. */
    val availability: StateFlow<LocationAvailability> = _availability.asStateFlow()

    /** Most recent selected fix from any collection (survives collector restarts; may be stale — check `elapsedMs`). */
    val lastFix: StateFlow<GeoFix?> = _lastFix.asStateFlow()

    /** True when ACCESS_FINE_LOCATION is granted. */
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** True when the location master switch is on and the GPS provider is enabled. */
    fun isLocationEnabled(): Boolean {
        val m = lm ?: return false
        return LocationManagerCompat.isLocationEnabled(m) &&
            runCatching { m.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    /** Providers this tracker would use right now. */
    fun providers(config: LocationRequestConfig = LocationRequestConfig()): List<String> {
        val m = lm ?: return emptyList()
        return buildList {
            if (LocationManagerCompat.hasProvider(m, LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (config.useFusedProvider && LocationManagerCompat.hasProvider(m, LocationManager.FUSED_PROVIDER)) {
                add(LocationManager.FUSED_PROVIDER)
            }
        }
    }

    /**
     * Best cached fix from the platform (GPS, then fused), or null. Useful to seed a map instantly.
     * Returns null without permission. May be minutes or hours old — check [GeoFix.elapsedMs].
     */
    @SuppressLint("MissingPermission") // guarded by hasPermission()
    fun lastKnownFix(): GeoFix? {
        val m = lm ?: return null
        if (!hasPermission()) return null
        return providers().mapNotNull { p -> runCatching { m.getLastKnownLocation(p) }.getOrNull() }
            .map { it.toGeoFix() }
            .maxByOrNull { it.elapsedMs }
    }

    /**
     * Cold flow of selected fixes. Location updates are registered while collected and removed on
     * cancellation. Never throws for missing permission or disabled location: it reports that via
     * [availability] and keeps waiting (rechecking permission every [LocationRequestConfig.permissionRecheckMs]).
     *
     * Multiple concurrent collectors each register their own listeners; share it (e.g. `shareIn`) if needed.
     */
    fun fixes(config: LocationRequestConfig = LocationRequestConfig()): Flow<GeoFix> = channelFlow {
        val m = lm
        if (m == null) {
            _availability.value = LocationAvailability.LocationDisabled
            awaitClose()
            return@channelFlow
        }
        while (!hasPermission()) {
            _availability.value = LocationAvailability.NoPermission
            delay(config.permissionRecheckMs)
        }

        val ownExecutor: ExecutorService? = if (callbackExecutor == null) {
            Executors.newSingleThreadExecutor { r -> Thread(r, "FieldTick-location").apply { isDaemon = true } }
        } else null
        val executor: Executor = callbackExecutor ?: ownExecutor!!
        val selector = FixSelector(staleAfterMs = minOf(config.staleAfterMs, 5_000))
        val satellitesUsed = AtomicInteger(-1) // -1 = unknown

        val speeds = SpeedEstimator()
        val listener = LocationListenerCompat { location ->
            val fix = synchronized(speeds) { speeds.apply(location.toGeoFix()) }
            val accepted = synchronized(selector) { selector.offer(fix) }
            if (accepted) {
                _lastFix.value = fix
                trySend(fix)
            }
        }
        val gnssCallback = object : GnssStatusCompat.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatusCompat) {
                var used = 0
                for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
                satellitesUsed.set(used)
            }
        }

        val registered = register(m, config, executor, listener, gnssCallback)
        if (!registered) _availability.value = LocationAvailability.NoPermission

        // Availability ticker: derives the state from provider status + fix age once per second.
        val ticker = launch {
            while (true) {
                val satellites = satellitesUsed.get().takeIf { it >= 0 }
                _availability.value = when {
                    !hasPermission() -> LocationAvailability.NoPermission
                    !isLocationEnabled() -> LocationAvailability.LocationDisabled
                    else -> {
                        val fix = synchronized(selector) { selector.current }
                        val age = fix?.let { elapsedRealtime() - it.elapsedMs }
                        if (fix == null || age == null || age > config.staleAfterMs) {
                            LocationAvailability.WaitingForFix(satellites)
                        } else {
                            LocationAvailability.Ok(fix.accuracyM, age.coerceAtLeast(0), satellites)
                        }
                    }
                }
                delay(1_000)
            }
        }

        awaitClose {
            ticker.cancel()
            unregister(m, listener, gnssCallback)
            ownExecutor?.shutdown()
        }
    }
        // The survey, the map and group position sharing collect at the same time: only the last collector to leave
        // reports Idle (GPS "off"); otherwise the others would show it until their next tick. Also runs when a
        // collector is cancelled while still waiting for the permission.
        .onStart { collectors.incrementAndGet() }
        .onCompletion { if (collectors.decrementAndGet() == 0) _availability.value = LocationAvailability.Idle }

    /** Active collectors of [fixes]. */
    private val collectors = AtomicInteger(0)

    @SuppressLint("MissingPermission") // removing updates is always allowed; lint can't tell
    private fun unregister(m: LocationManager, listener: LocationListenerCompat, gnssCallback: GnssStatusCompat.Callback) {
        quietly { LocationManagerCompat.removeUpdates(m, listener) }
        quietly { LocationManagerCompat.unregisterGnssStatusCallback(m, gnssCallback) }
    }

    @SuppressLint("MissingPermission") // caller verified hasPermission(); SecurityException still handled
    private fun register(
        m: LocationManager,
        config: LocationRequestConfig,
        executor: Executor,
        listener: LocationListenerCompat,
        gnssCallback: GnssStatusCompat.Callback,
    ): Boolean {
        val request = LocationRequestCompat.Builder(config.intervalMs)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(config.intervalMs)
            .setMinUpdateDistanceMeters(config.minDistanceM)
            .build()
        var any = false
        for (provider in providers(config)) {
            try {
                LocationManagerCompat.requestLocationUpdates(m, provider, request, executor, listener)
                any = true
            } catch (_: SecurityException) {
                return false
            } catch (_: IllegalArgumentException) {
                // Provider vanished between hasProvider() and registration; skip it.
            }
        }
        quietly { LocationManagerCompat.registerGnssStatusCallback(m, executor, gnssCallback) }
        return any || providers(config).isEmpty()
    }
}

/** Runs [block], swallowing platform exceptions (best-effort cleanup/registration). */
private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: RuntimeException) {
        // best effort
    }
}
