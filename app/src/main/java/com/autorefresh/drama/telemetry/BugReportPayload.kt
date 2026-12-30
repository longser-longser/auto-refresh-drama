package com.autorefresh.drama.telemetry

import com.autorefresh.drama.device.DeviceProfile
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Strict allowlist anonymous runtime bug report payload.
 * Hard privacy guarantees:
 * - Zero screenshots, zero WeChat chats/IDs, zero IMEI/Android ID/serial/MAC.
 * - Paths, uids, pids stripped by CompatibilityReportPayload.sanitizeError.
 */
object BugReportPayload {

    const val TRIGGER_SWIPE_FAILED = "SWIPE_FAILED"
    const val TRIGGER_SWIPE_INEFFECTIVE = "SWIPE_INEFFECTIVE"
    const val TRIGGER_BACK_RECOVERY_FAILED = "BACK_RECOVERY_FAILED"
    const val TRIGGER_STUCK_PAUSED = "STUCK_PAUSED"
    const val TRIGGER_CAPTURE_FAILED = "CAPTURE_FAILED"
    const val TRIGGER_SHIZUKU_DISCONNECTED = "SHIZUKU_DISCONNECTED"
    const val TRIGGER_AUDIO_MUTE_FAILED = "AUDIO_MUTE_FAILED"
    const val TRIGGER_USER_MANUAL_REPORT = "USER_MANUAL_REPORT"

    fun buildJson(
        triggerType: String,
        appVersion: String,
        profile: DeviceProfile,
        runMode: String,
        watchState: String,
        baselineFocus: String,
        lastFocus: String,
        lastOcrSummary: String,
        lastBottomOcrHint: String,
        lastError: String,
        recentLogs: List<String>,
        reportId: String = UUID.randomUUID().toString()
    ): JSONObject {
        val sanitizedLogs = JSONArray()
        for (line in recentLogs.takeLast(40)) {
            val s = CompatibilityReportPayload.sanitizeError(line, 240)
            if (s.isNotEmpty()) sanitizedLogs.put(s)
        }
        return JSONObject()
            .put("report_id", reportId)
            .put("trigger_type", triggerType.take(40))
            .put("app_version", appVersion.take(32))
            .put("brand", profile.brand.take(64))
            .put("model", profile.model.take(80))
            .put("rom_type", profile.romType.name.take(40))
            .put("rom_version", profile.romVersion.take(64))
            .put("android_sdk_int", profile.androidSdkInt)
            .put("run_mode", runMode.take(40))
            .put("watch_state", watchState.take(40))
            .put("baseline_focus", CompatibilityReportPayload.sanitizeError(baselineFocus, 160))
            .put("last_focus", CompatibilityReportPayload.sanitizeError(lastFocus, 160))
            .put("last_ocr_summary", CompatibilityReportPayload.sanitizeError(lastOcrSummary, 160))
            .put("last_bottom_ocr_hint", CompatibilityReportPayload.sanitizeError(lastBottomOcrHint, 200))
            .put("last_error", CompatibilityReportPayload.sanitizeError(lastError, 240))
            .put("recent_logs", sanitizedLogs)
    }
}
