package jp.ac.zokei.buswidget.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import jp.ac.zokei.buswidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long
) {
    val hasUpdate: Boolean
        get() = AppUpdater.isNewerVersion(versionName, BuildConfig.VERSION_NAME) && !apkDownloadUrl.isNullOrBlank()
}

object AppUpdater {
    const val GITHUB_RELEASES_URL = "https://github.com/Ohsei-YANO/zokei-bus-android/releases"
    private const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/Ohsei-YANO/zokei-bus-android/releases/latest"

    suspend fun checkLatestRelease(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            connection = openConnectionWithRedirects(LATEST_RELEASE_API_URL, acceptJson = true)
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("HTTP $statusCode"))
            }

            val body = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            val root = JSONObject(body)
            val tagName = root.optString("tag_name", "").trim()
            val versionName = tagName.removePrefix("v").removePrefix("V")
            val title = root.optString("name", tagName).ifBlank { tagName }
            val notes = root.optString("body", "").trim()
            val htmlUrl = root.optString("html_url", GITHUB_RELEASES_URL)

            var apkUrl: String? = null
            var apkName: String? = null
            var apkSize = 0L

            val assets = root.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "").ifBlank { null }
                        apkName = name
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }

            Result.success(
                ReleaseInfo(
                    tagName = tagName,
                    versionName = versionName,
                    title = title,
                    releaseNotes = notes,
                    htmlUrl = htmlUrl,
                    apkDownloadUrl = apkUrl,
                    apkFileName = apkName,
                    apkSizeBytes = apkSize
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl
            ?: return@withContext Result.failure(IllegalStateException("APK URL not found"))

        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
            listFiles()?.forEach { it.delete() }
        }
        val safeVersion = release.versionName.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val outFile = File(updatesDir, "zokei-bus-$safeVersion.apk")

        var connection: HttpURLConnection? = null
        try {
            connection = openConnectionWithRedirects(downloadUrl, acceptJson = false)
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Download HTTP $statusCode"))
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            var lastReportedPercent = -1

            connection.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val percent = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        if (percent != lastReportedPercent) {
                            lastReportedPercent = percent
                            onProgress(downloaded, totalBytes)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(downloaded, if (totalBytes > 0L) totalBytes else downloaded)
            Result.success(outFile)
        } catch (e: Exception) {
            outFile.delete()
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteVersion)
        val currentParts = parseVersionParts(currentVersion)
        if (remoteParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split(".").map { it.toIntOrNull() ?: 0 }
    }

    private fun openConnectionWithRedirects(
        initialUrl: String,
        acceptJson: Boolean
    ): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "ZokeiBusWidget-Android/${BuildConfig.VERSION_NAME}")
                if (acceptJson) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }
}
