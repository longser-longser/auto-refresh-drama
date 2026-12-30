package com.autorefresh.drama

import com.autorefresh.drama.device.AudioMuteStatus
import com.autorefresh.drama.device.CapabilityReport
import com.autorefresh.drama.device.CheckStatus
import com.autorefresh.drama.device.DeviceProfileDetector
import com.autorefresh.drama.device.ProbeCheckResult
import com.autorefresh.drama.device.VirtualDisplayTier
import com.autorefresh.drama.telemetry.BugReportPayload
import com.autorefresh.drama.telemetry.CompatibilityReportPayload
import com.autorefresh.drama.telemetry.TelemetryEndpointResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityReportPayloadTest {

    @Test
    fun buildsStrictAllowlistPayloadAndSanitizesSensitiveStrings() {
        val profile = DeviceProfileDetector.detectFromFields("Xiaomi", "Xiaomi", "23127PN0CC", "14", 34, mapOf("ro.mi.os.version.name" to "OS1.0"))
        val report = CapabilityReport(
            deviceProfile = profile,
            shizukuCheck = ProbeCheckResult("SHIZUKU", "Shizuku", CheckStatus.PASS, "ok"),
            screenshotCheck = ProbeCheckResult("SCREENSHOT", "截屏", CheckStatus.PASS, "ok"),
            touchInjectionCheck = ProbeCheckResult("TOUCH", "手势", CheckStatus.FAIL, "error uid=2000 /data/user/0/foo", "INJECT_EVENTS_DENIED"),
            virtualDisplayCheck = ProbeCheckResult("VD", "虚拟屏", CheckStatus.PASS, "ok"),
            virtualDisplayTier = VirtualDisplayTier.TIER1_TRUSTED,
            systemFreeformSupported = true,
            audioMuteCheck = ProbeCheckResult("AUDIO", "静音", CheckStatus.PASS, "ok"),
            audioMuteStatus = AudioMuteStatus.SUPPORTED_VERIFIED,
            keepAliveCheck = ProbeCheckResult("KEEP_ALIVE", "保活", CheckStatus.PASS, "ok"),
            globalVolumeBefore = 7,
            globalVolumeAfter = 7
        )
        val json = CompatibilityReportPayload.buildJson("1.0.0", report, emptyList())
        assertTrue(json.getBoolean("global_volume_unchanged"))
        assertFalse(json.has("ocr_text"))
        assertFalse(json.has("screenshot"))
        assertFalse(json.has("android_id"))
        assertFalse(json.has("imei"))
        val raw = json.toString()
        assertFalse(raw.contains("/data/user"))
        assertFalse(raw.contains("uid=2000"))
        assertEquals("TOUCH:INJECT_EVENTS_DENIED", json.getJSONArray("issue_codes").getString(0))
    }

    @Test
    fun buildsSanitizedBugReportPayload() {
        val profile = DeviceProfileDetector.detectFromFields("Xiaomi", "Xiaomi", "23127PN0CC", "14", 34, mapOf("ro.mi.os.version.name" to "OS1.0"))
        val json = BugReportPayload.buildJson(
            triggerType = BugReportPayload.TRIGGER_SWIPE_INEFFECTIVE,
            appVersion = "1.0.0",
            profile = profile,
            runMode = "FOREGROUND_WATCH",
            watchState = "VERIFYING_SWIPE",
            baselineFocus = "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01",
            lastFocus = "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01",
            lastOcrSummary = "cd=3s",
            lastBottomOcrHint = "3秒后可上滑看短剧@0.95",
            lastError = "uid=2000 /data/secret failed",
            recentLogs = listOf("[19:00:00] [ERROR] /sdcard/temp.png pid=1234")
        )
        assertEquals("SWIPE_INEFFECTIVE", json.getString("trigger_type"))
        val raw = json.toString()
        assertFalse(raw.contains("uid=2000"))
        assertFalse(raw.contains("/data/secret"))
        assertFalse(raw.contains("/sdcard/temp.png"))
        assertFalse(raw.contains("pid=1234"))
    }

    @Test
    fun resolvesSupabaseAndCustomTelemetryEndpoints() {
        val sbBug = TelemetryEndpointResolver.resolve(
            serverBaseUrl = "https://demo123.supabase.co/",
            apiKey = "sb_publishable_testkey",
            isBugReport = true
        )!!
        assertEquals("https://demo123.supabase.co/rest/v1/bug_reports", sbBug.url)
        assertEquals("sb_publishable_testkey", sbBug.headers["apikey"])
        assertEquals("Bearer sb_publishable_testkey", sbBug.headers["Authorization"])
        assertEquals("return=minimal", sbBug.headers["Prefer"])

        val sbCompat = TelemetryEndpointResolver.resolve(
            serverBaseUrl = "https://demo123.supabase.co/rest/v1",
            apiKey = "sb_publishable_testkey",
            isBugReport = false
        )!!
        assertEquals("https://demo123.supabase.co/rest/v1/compat_reports", sbCompat.url)

        val custom = TelemetryEndpointResolver.resolve(
            serverBaseUrl = "https://diag.example.com",
            apiKey = "secret-key",
            isBugReport = true
        )!!
        assertEquals("https://diag.example.com/api/v1/bug-reports", custom.url)
        assertEquals("secret-key", custom.headers["X-API-Key"])
        assertFalse(custom.headers.containsKey("Prefer"))
    }
}
