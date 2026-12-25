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
    private const val KEY_CACHED_JSON = "cached_json"
    private const val KEY_LAST_FETCH_EPOCH_MS = "last_fetch_epoch_ms"
    private const val KEY_LAST_ERROR = "last_error"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSelectedLineIds(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SELECTED_LINES, null)
        if (raw.isNullOrBlank()) {
            return RailwayCatalog.DEFAULT_LINE_IDS
        }
        val validIds = RailwayCatalog.ALL_OPTIONS.map { it.id }.toSet()
        val parsed = raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it in validIds }
            .distinct()
        return parsed.ifEmpty { RailwayCatalog.DEFAULT_LINE_IDS }
    }

    fun setSelectedLineIds(context: Context, ids: List<String>) {
        val ordered = RailwayCatalog.ALL_OPTIONS
            .map { it.id }
            .filter { it in ids }
        val toSave = ordered.ifEmpty { RailwayCatalog.DEFAULT_LINE_IDS }
        prefs(context).edit()
            .putString(KEY_SELECTED_LINES, toSave.joinToString(","))
            .apply()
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
                setRequestProperty("User-Agent", "ZokeiBusWidget-Android/1.0")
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
