package jp.ac.zokei.buswidget.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

enum class BusRouteDirection(val prefValue: String, val label: String) {
    FROM_STATION("from_station", "相原駅 → 大学"),
    FROM_UNIV("from_univ", "大学 → 相原駅");

    fun opposite(): BusRouteDirection = when (this) {
        FROM_STATION -> FROM_UNIV
        FROM_UNIV -> FROM_STATION
    }

    companion object {
        fun fromPref(value: String?): BusRouteDirection? =
            entries.firstOrNull { it.prefValue == value }
    }
}

enum class WidgetDisplayMode(val prefValue: String) {
    AUTO_LOCATION_TWO_BUSES("auto_location_two_buses"),
    BOTH_DIRECTIONS("both_directions");

    companion object {
        fun fromPref(value: String?): WidgetDisplayMode =
            entries.firstOrNull { it.prefValue == value } ?: AUTO_LOCATION_TWO_BUSES
    }
}

data class LocationResolution(
    val direction: BusRouteDirection,
    val areaLabel: String,
    val distanceToUnivMeters: Int?,
    val distanceToStationMeters: Int?,
    val usedLocation: Boolean
)

object LocationDirectionResolver {
    // 東京造形大学 宇津貫キャンパス (東京都八王子市宇津貫町1556)
    const val UNIV_LAT = 35.615333
    const val UNIV_LNG = 139.334861

    // JR横浜線 相原駅 (東京都町田市相原町)
    const val STATION_LAT = 35.60694
    const val STATION_LNG = 139.33167

    // 大学〜相原駅は約970m。大学中心から500m以内なら大学キャンパス内と判定
    const val CAMPUS_RADIUS_METERS = 500f
    const val STATION_RADIUS_METERS = 500f

    private const val FRESH_CACHE_MAX_AGE_MS = 10 * 60 * 1000L // 10 min
    private const val LOCATION_TIMEOUT_MS = 4000L

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasBackgroundLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return hasLocationPermission(context)
        }
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun resolveAndSave(context: Context): LocationResolution = withContext(Dispatchers.IO) {
        if (!hasLocationPermission(context)) {
            val fallback = LocationResolution(
                direction = BusRouteDirection.FROM_STATION,
                areaLabel = "位置情報未許可",
                distanceToUnivMeters = null,
                distanceToStationMeters = null,
                usedLocation = false
            )
            WidgetRepository.saveLocationResolution(context, fallback)
            return@withContext fallback
        }

        val location = getBestCurrentOrCachedLocation(context)
        if (location == null) {
            val prev = WidgetRepository.getLastResolvedDirection(context)
            val fallback = LocationResolution(
                direction = prev,
                areaLabel = "位置取得待ち",
                distanceToUnivMeters = null,
                distanceToStationMeters = null,
                usedLocation = false
            )
            WidgetRepository.saveLocationResolution(context, fallback)
            return@withContext fallback
        }

        val distUniv = distanceMeters(location.latitude, location.longitude, UNIV_LAT, UNIV_LNG)
        val distStation = distanceMeters(location.latitude, location.longitude, STATION_LAT, STATION_LNG)

        val isAtCampus = distUniv <= CAMPUS_RADIUS_METERS && distUniv < distStation
        val direction = if (isAtCampus) {
            BusRouteDirection.FROM_UNIV
        } else {
            BusRouteDirection.FROM_STATION
        }

        val areaLabel = when {
            isAtCampus -> "大学付近"
            distStation <= STATION_RADIUS_METERS -> "相原駅付近"
            else -> "大学外"
        }

        val resolution = LocationResolution(
            direction = direction,
            areaLabel = areaLabel,
            distanceToUnivMeters = distUniv.roundToInt(),
            distanceToStationMeters = distStation.roundToInt(),
            usedLocation = true
        )
        WidgetRepository.saveLocationResolution(context, resolution)
        resolution
    }

    @SuppressLint("MissingPermission")
    private suspend fun getBestCurrentOrCachedLocation(context: Context): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        val cached = getFreshestLastKnown(lm)
        val now = System.currentTimeMillis()
        if (cached != null && (now - cached.time) in 0..FRESH_CACHE_MAX_AGE_MS && cached.accuracy <= 350f) {
            return cached
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val providers = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    lm.allProviders.contains(LocationManager.FUSED_PROVIDER)
                ) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER) &&
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                ) {
                    add(LocationManager.NETWORK_PROVIDER)
                }
                if (lm.allProviders.contains(LocationManager.GPS_PROVIDER) &&
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                ) {
                    add(LocationManager.GPS_PROVIDER)
                }
            }

            for (provider in providers) {
                val fresh = requestSingleLocationApi30(context, lm, provider)
                if (fresh != null) {
                    return fresh
                }
            }
        }

        return cached
    }

    @SuppressLint("MissingPermission")
    private fun getFreshestLastKnown(lm: LocationManager): Location? {
        val candidates = mutableListOf<Location>()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        for (provider in providers) {
            runCatching {
                if (lm.allProviders.contains(provider)) {
                    lm.getLastKnownLocation(provider)?.let { candidates.add(it) }
                }
            }
        }
        return candidates.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleLocationApi30(
        context: Context,
        lm: LocationManager,
        provider: String
    ): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                try {
                    lm.getCurrentLocation(
                        provider,
                        signal,
                        ContextCompat.getMainExecutor(context)
                    ) { location ->
                        if (cont.isActive) {
                            cont.resume(location)
                        }
                    }
                } catch (_: Exception) {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, results)
        return results[0]
    }
}
