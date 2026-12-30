package com.autorefresh.drama

import com.autorefresh.drama.device.AudioMuteStatus
import com.autorefresh.drama.device.CapabilityReport
import com.autorefresh.drama.device.CheckStatus
import com.autorefresh.drama.device.DeviceCapabilityAdvisor
import com.autorefresh.drama.device.DeviceProfileDetector
import com.autorefresh.drama.device.ProbeCheckResult
import com.autorefresh.drama.device.RomType
import com.autorefresh.drama.device.SystemSettingsAction
import com.autorefresh.drama.device.VirtualDisplayTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileAndAdvisorTest {

    @Test
    fun detectsAllMajorBrandsAccurately() {
        assertEquals(
            RomType.MIUI_HYPEROS,
            DeviceProfileDetector.detectFromFields("Xiaomi", "Xiaomi", "23127PN0CC", "14", 34, mapOf("ro.mi.os.version.name" to "OS1.0")).romType
        )
        assertEquals(
            RomType.COLOROS_OPLUS,
            DeviceProfileDetector.detectFromFields("OPPO", "OPPO", "PKB110", "15", 35, mapOf("ro.build.version.oplusrom" to "V15.0")).romType
        )
        assertEquals(
            RomType.ORIGINOS_VIVO,
            DeviceProfileDetector.detectFromFields("vivo", "vivo", "V2307A", "14", 34, mapOf("ro.vivo.os.version" to "14.0")).romType
        )
        assertEquals(
            RomType.HARMONY_EMUI_MAGIC,
            DeviceProfileDetector.detectFromFields("HUAWEI", "HUAWEI", "ALN-AL00", "12", 31, mapOf("hw_sc.build.platform.version" to "4.2")).romType
        )
        assertEquals(
            RomType.ONEUI_SAMSUNG,
            DeviceProfileDetector.detectFromFields("samsung", "samsung", "SM-S9280", "14", 34, mapOf("ro.build.version.oneui" to "60100")).romType
        )
        assertEquals(
            RomType.AOSP_OTHER,
            DeviceProfileDetector.detectFromFields("google", "Google", "Pixel 8", "14", 34, emptyMap()).romType
        )
    }

    @Test
    fun generatesXiaomiSpecificRemediationAdvice() {
        val profile = DeviceProfileDetector.detectFromFields("Xiaomi", "Xiaomi", "23127PN0CC", "14", 34, mapOf("ro.mi.os.version.name" to "OS1.0"))
        val report = CapabilityReport(
            deviceProfile = profile,
            shizukuCheck = ProbeCheckResult("SHIZUKU", "Shizuku", CheckStatus.PASS, "ok"),
            screenshotCheck = ProbeCheckResult("SCREENSHOT", "截屏", CheckStatus.PASS, "ok"),
            touchInjectionCheck = ProbeCheckResult("TOUCH", "手势", CheckStatus.FAIL, "INJECT_EVENTS denied", "INJECT_EVENTS_DENIED"),
            virtualDisplayCheck = ProbeCheckResult("VD", "虚拟屏", CheckStatus.FAIL, "blocked", "VD_BLOCKED"),
            virtualDisplayTier = VirtualDisplayTier.TIER3_BLOCKED,
            systemFreeformSupported = true,
            audioMuteCheck = ProbeCheckResult("AUDIO", "静音", CheckStatus.WARN, "proxy blocked", "PROXY_BLOCKED"),
            audioMuteStatus = AudioMuteStatus.UNSUPPORTED_PROXY_BLOCKED,
            keepAliveCheck = ProbeCheckResult("KEEP_ALIVE", "保活", CheckStatus.PASS, "ok")
        )
        val advice = DeviceCapabilityAdvisor.generateAdvice(report)
        assertTrue(advice.any { it.suggestion.contains("USB调试（安全设置）") && it.action == SystemSettingsAction.OPEN_DEVELOPER_OPTIONS })
        assertTrue(advice.any { it.suggestion.contains("多应用媒体音调节") && it.action == SystemSettingsAction.OPEN_SOUND_SETTINGS })
        assertTrue(advice.any { it.suggestion.contains("自由小窗") })
    }
}
