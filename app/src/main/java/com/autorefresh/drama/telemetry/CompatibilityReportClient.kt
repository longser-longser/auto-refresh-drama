package com.autorefresh.drama.telemetry

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class UploadResult(
    val ok: Boolean,
    val statusCode: Int = 0,
    val message: String = ""
)

/**
 * Pure Kotlin endpoint & header resolver supporting both:
 * 1. Supabase PostgREST HTTPS API (*.supabase.co / .../rest/v1)
 * 2. Optional self-hosted FastAPI diagnostics server (/api/v1/...)
 */
object TelemetryEndpointResolver {

    data class ResolvedRequest(
        val url: String,
        val headers: Map<String, String>
    )

    fun isSupabaseUrl(baseUrl: String): Boolean {
        val lower = baseUrl.trim().trimEnd('/').lowercase()
        return lower.contains(".supabase.co") || lower.endsWith("/rest/v1")
    }

    fun resolve(serverBaseUrl: String, apiKey: String, isBugReport: Boolean): ResolvedRequest? {
        val base = serverBaseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return null
        val key = apiKey.trim()
        val headers = linkedMapOf("Content-Type" to "application/json; charset=UTF-8")

        return if (isSupabaseUrl(base)) {
            val root = if (base.lowercase().endsWith("/rest/v1")) {
                base.substring(0, base.length - "/rest/v1".length).trimEnd('/')
            } else {
                base
            }
            val table = if (isBugReport) "bug_reports" else "compat_reports"
            headers["Prefer"] = "return=minimal"
            if (key.isNotEmpty()) {
                headers["apikey"] = key
                headers["Authorization"] = "Bearer $key"
            }
            ResolvedRequest(url = "$root/rest/v1/$table", headers = headers)
        } else {
            val suffix = if (isBugReport) "/api/v1/bug-reports" else "/api/v1/compat-reports"
            val url = if (base.endsWith(suffix)) base else "$base$suffix"
            if (key.isNotEmpty()) {
                headers["X-API-Key"] = key
            }
            ResolvedRequest(url = url, headers = headers)
        }
    }
}

/**
 * Uploads anonymous compatibility reports and runtime bug logs directly to cloud DB (Supabase)
 * or self-hosted server, with per-trigger 5-minute throttle and offline retry cache.
 */
class CompatibilityReportClient(context: Context) {

    private val prefs = context.getSharedPreferences("compat_telemetry_cache", Context.MODE_PRIVATE)
    private val lastTriggerSentAt = ConcurrentHashMap<String, Long>()
    private val triggerCooldownMs = 5 * 60 * 1000L

    fun saveLastReportJson(payload: JSONObject) {
        prefs.edit().putString("last_report_json", payload.toString(2)).apply()
    }

    fun getLastReportJson(): String = prefs.getString("last_report_json", "").orEmpty()

    fun saveLastBugReportJson(payload: JSONObject) {
        prefs.edit().putString("last_bug_report_json", payload.toString(2)).apply()
    }

    fun getLastBugReportJson(): String = prefs.getString("last_bug_report_json", "").orEmpty()

    suspend fun uploadIfAllowed(
        optIn: Boolean,
        serverBaseUrl: String,
        apiKey: String,
        payload: JSONObject
    ): UploadResult {
        saveLastReportJson(payload)
        return postJson(
            optIn = optIn,
            serverBaseUrl = serverBaseUrl,
            apiKey = apiKey,
            isBugReport = false,
            pendingKey = "pending_report_json",
            payload = payload,
            okMsg = "匿名诊断报告已自动上传至云端数据库"
        )
    }

    suspend fun uploadBugReportIfAllowed(
        optIn: Boolean,
        serverBaseUrl: String,
        apiKey: String,
        payload: JSONObject,
        bypassThrottle: Boolean = false
    ): UploadResult {
        saveLastBugReportJson(payload)
        val trigger = payload.optString("trigger_type", "UNKNOWN")
        val now = System.currentTimeMillis()
        if (!bypassThrottle) {
            val prev = lastTriggerSentAt[trigger] ?: 0L
            if (now - prev < triggerCooldownMs) {
                return UploadResult(false, 0, "同类异常 5 分钟内已上报，跳过重复上传")
            }
        }
        val res = postJson(
            optIn = optIn,
            serverBaseUrl = serverBaseUrl,
            apiKey = apiKey,
            isBugReport = true,
            pendingKey = "pending_bug_report_json",
            payload = payload,
            okMsg = "诊断日志已自动上传至云端数据库"
        )
        if (res.ok) {
            lastTriggerSentAt[trigger] = now
        }
        return res
    }

    /** Retries any offline-cached compatibility or bug reports once connectivity is back. */
    suspend fun flushPendingReports(serverBaseUrl: String, apiKey: String) {
        if (serverBaseUrl.isBlank()) return
        val pendingCompat = prefs.getString("pending_report_json", null)
        if (!pendingCompat.isNullOrBlank()) {
            runCatching { JSONObject(pendingCompat) }.getOrNull()?.let { obj ->
                postJson(
                    optIn = true,
                    serverBaseUrl = serverBaseUrl,
                    apiKey = apiKey,
                    isBugReport = false,
                    pendingKey = "pending_report_json",
                    payload = obj,
                    okMsg = "已自动补传缓存的诊断报告"
                )
            }
        }
        val pendingBug = prefs.getString("pending_bug_report_json", null)
        if (!pendingBug.isNullOrBlank()) {
            runCatching { JSONObject(pendingBug) }.getOrNull()?.let { obj ->
                postJson(
                    optIn = true,
                    serverBaseUrl = serverBaseUrl,
                    apiKey = apiKey,
                    isBugReport = true,
                    pendingKey = "pending_bug_report_json",
                    payload = obj,
                    okMsg = "已自动补传缓存的异常日志"
                )
            }
        }
    }

    private suspend fun postJson(
        optIn: Boolean,
        serverBaseUrl: String,
        apiKey: String,
        isBugReport: Boolean,
        pendingKey: String,
        payload: JSONObject,
        okMsg: String
    ): UploadResult = withContext(Dispatchers.IO) {
        if (!optIn) {
            return@withContext UploadResult(false, 0, "未开启匿名回传，仅保存在本地")
        }
        val resolved = TelemetryEndpointResolver.resolve(serverBaseUrl, apiKey, isBugReport)
            ?: return@withContext UploadResult(false, 0, "未配置接收服务器地址，已保存在本地可一键复制")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(resolved.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 10000
                doOutput = true
                for ((k, v) in resolved.headers) {
                    setRequestProperty(k, v)
                }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val ok = code in 200..299
            if (ok) {
                prefs.edit().remove(pendingKey).apply()
                UploadResult(true, code, okMsg)
            } else {
                val errSnippet = runCatching {
                    val stream = conn.errorStream ?: return@runCatching ""
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText().take(120) }
                }.getOrDefault("")
                prefs.edit().putString(pendingKey, payload.toString()).apply()
                val detail = if (errSnippet.isNotBlank()) " $errSnippet" else ""
                UploadResult(false, code, "上传失败 (HTTP $code)$detail，已缓存待重试")
            }
        } catch (e: Exception) {
            prefs.edit().putString(pendingKey, payload.toString()).apply()
            UploadResult(false, 0, "网络不可达，已缓存待重试 (${e.javaClass.simpleName})")
        } finally {
            conn?.disconnect()
        }
    }
}
