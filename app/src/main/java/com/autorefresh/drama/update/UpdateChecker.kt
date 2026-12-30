package com.autorefresh.drama.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

sealed class UpdateCheckOutcome {
    data class UpdateAvailable(val release: AppReleaseInfo) : UpdateCheckOutcome()
    object UpToDate : UpdateCheckOutcome()
    object NotConfigured : UpdateCheckOutcome()
    data class Error(val message: String) : UpdateCheckOutcome()
}

class UpdateChecker(context: Context) {

    private val prefs = context.getSharedPreferences("app_update_prefs", Context.MODE_PRIVATE)

    fun getIgnoredVersionKey(): String = prefs.getString("ignored_version_key", "").orEmpty()

    fun ignoreVersion(release: AppReleaseInfo) {
        prefs.edit().putString("ignored_version_key", release.versionKey).apply()
    }

    /** Returns true once when currentVersionCode is newer than the last seen installed version. */
    fun consumeUpgradeNotice(currentVersionCode: Int): Boolean {
        val lastSeen = prefs.getInt("last_seen_version_code", -1)
        if (lastSeen == -1) {
            prefs.edit().putInt("last_seen_version_code", currentVersionCode).apply()
            return false
        }
        return if (currentVersionCode > lastSeen) {
            prefs.edit().putInt("last_seen_version_code", currentVersionCode).apply()
            true
        } else {
            false
        }
    }

    suspend fun checkForUpdate(
        telemetryServerUrl: String,
        updateManifestUrl: String,
        giteeRepo: String,
        githubRepo: String,
        currentVersionCode: Int,
        currentVersionName: String,
        manualCheck: Boolean
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val candidates = UpdatePolicy.buildCandidateUrls(
            telemetryServerUrl = telemetryServerUrl,
            updateManifestUrl = updateManifestUrl,
            giteeRepo = giteeRepo,
            githubRepo = githubRepo
        )
        if (candidates.isEmpty()) return@withContext UpdateCheckOutcome.NotConfigured

        var lastError = "暂时无法连接更新服务，请稍后再试"
        var reachedAnyValidSource = false

        for (endpoint in candidates) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json, application/json")
                    setRequestProperty("User-Agent", "AutoRefreshDrama-Android")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    lastError = "检查更新失败 (HTTP $code)"
                    continue
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                reachedAnyValidSource = true
                val release = UpdatePolicy.parseAnyReleaseJson(body) ?: continue
                val notify = UpdatePolicy.shouldNotifyUpdate(
                    currentVersionCode = currentVersionCode,
                    release = release,
                    ignoredVersionKey = getIgnoredVersionKey(),
                    currentVersionName = currentVersionName,
                    manualCheck = manualCheck
                )
                return@withContext if (notify) UpdateCheckOutcome.UpdateAvailable(release) else UpdateCheckOutcome.UpToDate
            } catch (_: Exception) {
                lastError = "暂时无法连接更新服务，请稍后再试"
            } finally {
                conn?.disconnect()
            }
        }

        if (reachedAnyValidSource) UpdateCheckOutcome.UpToDate else UpdateCheckOutcome.Error(lastError)
    }
}
