package jp.ac.zokei.buswidget.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object WidgetRepository {
    const val WEB_APP_URL = "https://zokei-timetable.vercel.app/"
    private const val API_BASE_URL = "https://zokei-timetable.vercel.app/api/widget-summary"
    private const val PREFS_NAME = "zokei_bus_widget_prefs"
    private const val KEY_SELECTED_LINES = "selected_lines"
    private const val KEY_SYNC_LINES_WITH_PWA = "sync_lines_with_pwa"
    private const val KEY_PWA_SYNCED_LINES = "pwa_synced_lines"
    private const val KEY_CACHED_JSON = "cached_json"
    private const val KEY_LAST_FETCH_EPOCH_MS = "last_fetch_epoch_ms"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_DISPLAY_MODE = "display_mode"
    private const val KEY_MANUAL_DIRECTION_OVERRIDE = "manual_direction_override"
    private const val KEY_RESOLVED_DIRECTION = "resolved_direction"
    private const val KEY_RESOLVED_AREA_LABEL = "resolved_area_label"
    private const val KEY_RESOLVED_DIST_UNIV = "resolved_dist_univ"
    private const val KEY_RESOLVED_DIST_STATION = "resolved_dist_station"
    private const val KEY_RESOLVED_USED_LOCATION = "resolved_used_location"
    private const val KEY_TRAIN_TRANSFER_DIRECTION = "train_transfer_direction"
    private const val KEY_TRANSFER_MINUTES = "transfer_minutes"

    private val VALID_LINE_ID_REGEX = Regex("^[a-z0-9-]+$")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isSyncLinesWithPwa(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SYNC_LINES_WITH_PWA, true)
    }

    fun setSyncLinesWithPwa(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_SYNC_LINES_WITH_PWA, enabled)
            .apply()
    }

    fun getPwaSyncedLineIds(context: Context): List<String> {
        return parseLineIds(prefs(context).getString(KEY_PWA_SYNCED_LINES, null))
    }

    /**
     * Saves the latest railway line IDs read from the PWA's localStorage (`zokei_bus_notifications`).
     * Returns true if the effective list of lines changed.
     */
    fun savePwaSyncedLineIds(context: Context, ids: List<String>): Boolean {
        val cleaned = sanitizeLineIds(ids)
        if (cleaned.isEmpty()) return false
        val previous = getPwaSyncedLineIds(context)
        if (previous == cleaned) return false
        prefs(context).edit()
            .putString(KEY_PWA_SYNCED_LINES, cleaned.joinToString(","))
            .apply()
        return true
    }

    fun getManualLineIds(context: Context): List<String> {
        val parsed = parseLineIds(prefs(context).getString(KEY_SELECTED_LINES, null))
        return parsed.ifEmpty { RailwayCatalog.DEFAULT_LINE_IDS }
    }

    /**
     * Returns the effective railway line IDs for the widget:
     * - When synced with PWA (default): uses the PWA's `selectedTrainLines` (falling back to manual/default if not yet synced)
     * - When manual override is chosen: uses the manually selected lines
     */
    fun getSelectedLineIds(context: Context): List<String> {
        if (isSyncLinesWithPwa(context)) {
            val synced = getPwaSyncedLineIds(context)
            if (synced.isNotEmpty()) return synced
        }
        return getManualLineIds(context)
    }

    fun setSelectedLineIds(context: Context, ids: List<String>) {
        val cleaned = sanitizeLineIds(ids).ifEmpty { RailwayCatalog.DEFAULT_LINE_IDS }
        prefs(context).edit()
            .putString(KEY_SELECTED_LINES, cleaned.joinToString(","))
            .apply()
    }

    private fun parseLineIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return sanitizeLineIds(raw.split(","))
    }

    private fun sanitizeLineIds(ids: List<String>): List<String> {
        return ids.map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && VALID_LINE_ID_REGEX.matches(it) }
            .distinct()
    }

    fun getDisplayMode(context: Context): WidgetDisplayMode {
        return WidgetDisplayMode.fromPref(prefs(context).getString(KEY_DISPLAY_MODE, null))
    }

    fun setDisplayMode(context: Context, mode: WidgetDisplayMode) {
        prefs(context).edit()
            .putString(KEY_DISPLAY_MODE, mode.prefValue)
            .apply()
    }

    fun getTrainTransferDirection(context: Context): TrainTransferDirection {
        return TrainTransferDirection.fromPref(
            prefs(context).getString(KEY_TRAIN_TRANSFER_DIRECTION, null)
        )
    }

    fun setTrainTransferDirection(context: Context, direction: TrainTransferDirection) {
        prefs(context).edit()
            .putString(KEY_TRAIN_TRANSFER_DIRECTION, direction.prefValue)
            .apply()
    }

    fun getTransferMinutes(context: Context): Int {
        return prefs(context).getInt(KEY_TRANSFER_MINUTES, 3).coerceIn(0, 15)
    }

    fun setTransferMinutes(context: Context, minutes: Int): Boolean {
        val clamped = minutes.coerceIn(0, 15)
        if (getTransferMinutes(context) == clamped) return false
        prefs(context).edit()
            .putInt(KEY_TRANSFER_MINUTES, clamped)
            .apply()
        return true
    }

    fun getManualDirectionOverride(context: Context): BusRouteDirection? {
        return BusRouteDirection.fromPref(prefs(context).getString(KEY_MANUAL_DIRECTION_OVERRIDE, null))
    }

    fun setManualDirectionOverride(context: Context, direction: BusRouteDirection?) {
        val editor = prefs(context).edit()
        if (direction == null) {
            editor.remove(KEY_MANUAL_DIRECTION_OVERRIDE)
        } else {
            editor.putString(KEY_MANUAL_DIRECTION_OVERRIDE, direction.prefValue)
        }
        editor.apply()
    }

    fun saveLocationResolution(context: Context, resolution: LocationResolution) {
        val editor = prefs(context).edit()
            .putString(KEY_RESOLVED_DIRECTION, resolution.direction.prefValue)
            .putString(KEY_RESOLVED_AREA_LABEL, resolution.areaLabel)
            .putBoolean(KEY_RESOLVED_USED_LOCATION, resolution.usedLocation)
        if (resolution.distanceToUnivMeters != null) {
            editor.putInt(KEY_RESOLVED_DIST_UNIV, resolution.distanceToUnivMeters)
        } else {
            editor.remove(KEY_RESOLVED_DIST_UNIV)
        }
        if (resolution.distanceToStationMeters != null) {
            editor.putInt(KEY_RESOLVED_DIST_STATION, resolution.distanceToStationMeters)
        } else {
            editor.remove(KEY_RESOLVED_DIST_STATION)
        }
        editor.apply()
    }

    fun getLastResolvedDirection(context: Context): BusRouteDirection {
        return BusRouteDirection.fromPref(prefs(context).getString(KEY_RESOLVED_DIRECTION, null))
            ?: BusRouteDirection.FROM_STATION
    }

    fun getLastLocationResolution(context: Context): LocationResolution {
        val p = prefs(context)
        return LocationResolution(
            direction = getLastResolvedDirection(context),
            areaLabel = p.getString(KEY_RESOLVED_AREA_LABEL, "自動判定") ?: "自動判定",
            distanceToUnivMeters = if (p.contains(KEY_RESOLVED_DIST_UNIV)) p.getInt(KEY_RESOLVED_DIST_UNIV, 0) else null,
            distanceToStationMeters = if (p.contains(KEY_RESOLVED_DIST_STATION)) p.getInt(KEY_RESOLVED_DIST_STATION, 0) else null,
            usedLocation = p.getBoolean(KEY_RESOLVED_USED_LOCATION, false)
        )
    }

    fun getEffectiveDirection(context: Context): BusRouteDirection {
        return getManualDirectionOverride(context) ?: getLastResolvedDirection(context)
    }

    fun getCachedSummary(context: Context): WidgetSummary? {
        val raw = prefs(context).getString(KEY_CACHED_JSON, null) ?: return null
        return runCatching { WidgetJsonParser.parse(raw) }.getOrNull()
    }

    fun getLastError(context: Context): String? {
        return prefs(context).getString(KEY_LAST_ERROR, null)
    }

    fun getLastFetchEpochMs(context: Context): Long {
        return prefs(context).getLong(KEY_LAST_FETCH_EPOCH_MS, 0L)
    }

    suspend fun fetchAndCache(context: Context): Result<WidgetSummary> = withContext(Dispatchers.IO) {
        val lineIds = getSelectedLineIds(context)
        val uri = Uri.parse(API_BASE_URL).buildUpon()
            .appendQueryParameter("lines", lineIds.joinToString(","))
            .appendQueryParameter("count", "3")
            .build()

        var connection: HttpURLConnection? = null
        try {
            connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ZokeiBusWidget-Android/2.1")
            }

            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                val msg = "HTTP $statusCode"
                saveError(context, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            val body = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }

            val parsed = WidgetJsonParser.parse(body)
            if (!parsed.success) {
                val msg = "API returned success=false"
                saveError(context, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            prefs(context).edit()
                .putString(KEY_CACHED_JSON, body)
                .putLong(KEY_LAST_FETCH_EPOCH_MS, System.currentTimeMillis())
                .remove(KEY_LAST_ERROR)
                .apply()

            Result.success(parsed)
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: e.javaClass.simpleName
            saveError(context, msg)
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun saveError(context: Context, message: String) {
        prefs(context).edit().putString(KEY_LAST_ERROR, message).apply()
    }
}
