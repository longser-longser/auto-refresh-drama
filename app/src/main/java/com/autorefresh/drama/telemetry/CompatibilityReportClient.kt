package com.autorefresh.drama.telemetry

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
 * Uploads anonymous compatibility reports and runtime bug logs strictly when user opted in.
 * Includes per-trigger 5-minute throttle and local pending cache for offline fallback.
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
            pathSuffix = "/api/v1/compat-reports",
            pendingKey = "pending_report_json",
            payload = payload,
            okMsg = "匿名诊断报告已上传"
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
            pathSuffix = "/api/v1/bug-reports",
            pendingKey = "pending_bug_report_json",
            payload = payload,
            okMsg = "异常日志已自动回传至开发方数据库"
        )
        if (res.ok) {
            lastTriggerSentAt[trigger] = now
        }
        return res
    }

    private suspend fun postJson(
        optIn: Boolean,
        serverBaseUrl: String,
        apiKey: String,
        pathSuffix: String,
        pendingKey: String,
        payload: JSONObject,
        okMsg: String
    ): UploadResult = withContext(Dispatchers.IO) {
        if (!optIn) {
            return@withContext UploadResult(false, 0, "未开启匿名回传，仅保存在本地")
        }
        val base = serverBaseUrl.trim().trimEnd('/')
        if (base.isEmpty()) {
            return@withContext UploadResult(false, 0, "未配置接收服务器地址，已保存在本地可一键复制")
        }
        val endpoint = if (base.endsWith(pathSuffix)) base else "$base$pathSuffix"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (apiKey.isNotBlank()) {
                    setRequestProperty("X-API-Key", apiKey.trim())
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
                prefs.edit().putString(pendingKey, payload.toString()).apply()
                UploadResult(false, code, "上传失败 (HTTP $code)，已缓存待重试")
            }
        } catch (e: Exception) {
            prefs.edit().putString(pendingKey, payload.toString()).apply()
            UploadResult(false, 0, "网络不可达，已缓存待重试 (${e.javaClass.simpleName})")
        } finally {
            conn?.disconnect()
        }
    }
}
