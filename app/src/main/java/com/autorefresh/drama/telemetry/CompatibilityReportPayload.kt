package com.autorefresh.drama.telemetry

import com.autorefresh.drama.device.CapabilityReport
import com.autorefresh.drama.device.RemediationItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Strict allowlist anonymous compatibility report builder.
 * HARD PRIVACY GUARANTEES:
 * - Zero screenshots, zero OCR text, zero Mini Program names/contents, zero WeChat IDs.
 * - Zero hardware identifiers (IMEI, Android ID, serial number, MAC).
 * - Uses a fresh random UUID per report.
 */
object CompatibilityReportPayload {

    private val FORBIDDEN_SANITIZE_PATTERNS = listOf(
        Regex("""/data/[^\s]+"""),
        Regex("""/sdcard/[^\s]+"""),
        Regex("""uid=\d+"""),
        Regex("""pid=\d+""")
    )

    fun sanitizeError(raw: String, maxLen: Int = 200): String {
        if (raw.isBlank()) return ""
        var out = raw.replace("\r", " ").replace("\n", " ").trim()
        for (p in FORBIDDEN_SANITIZE_PATTERNS) {
            out = p.replace(out, "[redacted]")
        }
        return out.take(maxLen)
    }

    fun buildJson(
        appVersion: String,
        report: CapabilityReport,
        advice: List<RemediationItem>,
        reportId: String = UUID.randomUUID().toString()
    ): JSONObject {
        val checks = JSONArray()
        val allChecks = buildList {
            if (report.accessibilityCheck.status != com.autorefresh.drama.device.CheckStatus.SKIPPED) {
                add(report.accessibilityCheck)
            }
            add(report.shizukuCheck)
            add(report.screenshotCheck)
            add(report.touchInjectionCheck)
            add(report.virtualDisplayCheck)
            add(report.audioMuteCheck)
            add(report.keepAliveCheck)
        }
        for (c in allChecks) {
            checks.put(
                JSONObject()
                    .put("code", c.code)
                    .put("status", c.status.name)
                    .put("error_code", sanitizeError(c.errorCode, 64))
                    .put("detail", sanitizeError(c.detail, 200))
            )
        }

        val failedCodes = allChecks
            .filter { it.status.name == "FAIL" || it.status.name == "WARN" }
            .map { if (it.errorCode.isNotBlank()) "${it.code}:${sanitizeError(it.errorCode, 64)}" else it.code }
            .distinct()

        val adviceCodes = JSONArray()
        for (item in advice) {
            adviceCodes.put(
                JSONObject()
                    .put("title", item.title.take(64))
                    .put("severity", item.severity.name)
                    .put("action", item.action.name)
            )
        }

        return JSONObject()
            .put("report_id", reportId)
            .put("app_version", appVersion.take(32))
            .put("brand", report.deviceProfile.brand.take(64))
            .put("manufacturer", report.deviceProfile.manufacturer.take(64))
            .put("model", report.deviceProfile.model.take(80))
            .put("rom_type", report.deviceProfile.romType.name)
            .put("rom_version", report.deviceProfile.romVersion.take(64))
            .put("android_version", report.deviceProfile.androidVersion.take(32))
            .put("android_sdk_int", report.deviceProfile.androidSdkInt)
            .put("virtual_display_tier", report.virtualDisplayTier.name)
            .put("system_freeform_supported", report.systemFreeformSupported)
            .put("audio_mute_status", report.audioMuteStatus.name)
            .put("global_volume_unchanged", report.globalVolumeBefore == report.globalVolumeAfter)
            .put("checks", checks)
            .put("issue_codes", JSONArray(failedCodes))
            .put("advice", adviceCodes)
    }
}
