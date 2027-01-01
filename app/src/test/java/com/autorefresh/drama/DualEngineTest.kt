package com.autorefresh.drama

import com.autorefresh.drama.accessibility.AccessibilityFocusTracker
import com.autorefresh.drama.accessibility.AccessibilityHelper
import com.autorefresh.drama.accessibility.AccessibilityState
import com.autorefresh.drama.device.AudioMuteStatus
import com.autorefresh.drama.device.CapabilityReport
import com.autorefresh.drama.device.CheckStatus
import com.autorefresh.drama.device.DeviceCapabilityAdvisor
import com.autorefresh.drama.device.DeviceProfileDetector
import com.autorefresh.drama.device.ProbeCheckResult
import com.autorefresh.drama.device.RomType
import com.autorefresh.drama.device.SystemSettingsAction
import com.autorefresh.drama.device.VirtualDisplayTier
import com.autorefresh.drama.engine.ActiveEngine
import com.autorefresh.drama.engine.EngineResolver
import com.autorefresh.drama.engine.EngineSelectionResult
import com.autorefresh.drama.engine.RunMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualEngineTest {

    @Test
    fun engineResolverCoversAllSixScenarios() {
        // 1. Foreground prefers Accessibility over Shizuku
        val r1 = EngineResolver.resolve(RunMode.FOREGROUND_WATCH, true, true, true)
        assertTrue(r1 is EngineSelectionResult.Ready && r1.engine == ActiveEngine.ACCESSIBILITY)

        // 2. Accessibility-only works without Shizuku
        val r2 = EngineResolver.resolve(RunMode.FOREGROUND_WATCH, true, true, false)
        assertTrue(r2 is EngineSelectionResult.Ready && r2.engine == ActiveEngine.ACCESSIBILITY)

        // 3. Shizuku fallback when Accessibility is off
        val r3 = EngineResolver.resolve(RunMode.FOREGROUND_WATCH, false, true, true)
        assertTrue(r3 is EngineSelectionResult.Ready && r3.engine == ActiveEngine.SHIZUKU)

        // 4. API 29 Accessibility connected without native screenshot requires Shizuku
        val r4 = EngineResolver.resolve(RunMode.FOREGROUND_WATCH, true, false, false)
        assertTrue(r4 is EngineSelectionResult.Unavailable && !r4.needAccessibility && r4.needShizuku)

        // 5. Neither ready guides to Accessibility first
        val r5 = EngineResolver.resolve(RunMode.FOREGROUND_WATCH, false, true, false)
        assertTrue(r5 is EngineSelectionResult.Unavailable && r5.needAccessibility && !r5.needShizuku)

        // 6. Background mode always requires Shizuku
        val r6 = EngineResolver.resolve(RunMode.BACKGROUND_VIRTUAL_DISPLAY, true, true, false)
        assertTrue(r6 is EngineSelectionResult.Unavailable && r6.needShizuku)
        val r6Ready = EngineResolver.resolve(RunMode.BACKGROUND_VIRTUAL_DISPLAY, false, false, true)
        assertTrue(r6Ready is EngineSelectionResult.Ready && r6Ready.engine == ActiveEngine.SHIZUKU)
    }

    @Test
    fun focusTrackerKeepsAppBrandAndDetectsRealTransitions() {
        val own = "com.autorefresh.drama"
        val appBrand = "com.tencent.mm/com.tencent.mm.plugin.appbrand.ui.AppBrandUI01"

        // WeChat transient dialog/widget must not clobber AppBrandUI
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.tencent.mm", "android.app.Dialog", own))
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.tencent.mm", "android.widget.FrameLayout", own))
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.tencent.mm", "android.widget.PopupWindow", own))

        // System UI / IME / Toast ignored
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.android.systemui", "com.android.systemui.VolumeDialog", own))
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.sohu.inputmethod.sogou", "android.inputmethodservice.SoftInputWindow", own))
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "android", "android.widget.Toast", own))

        // Own floating pill AlertDialog ignored, own MainActivity detected
        assertEquals(appBrand, AccessibilityFocusTracker.resolveFocusUpdate(appBrand, own, "android.app.AlertDialog", own))
        assertEquals("$own/$own.ui.MainActivity", AccessibilityFocusTracker.resolveFocusUpdate(appBrand, own, "$own.ui.MainActivity", own))

        // WebViewUI & external market redirects detected
        val webView = "com.tencent.mm.plugin.webview.ui.tools.WebViewUI"
        assertEquals("com.tencent.mm/$webView", AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.tencent.mm", webView, own))
        assertEquals("com.xiaomi.market/com.xiaomi.market.ui.DetailActivity", AccessibilityFocusTracker.resolveFocusUpdate(appBrand, "com.xiaomi.market", "com.xiaomi.market.ui.DetailActivity", own))
    }

    @Test
    fun accessibilityHelperParsesSettingsAndBuildsRomGuidance() {
        val pkg = "com.autorefresh.drama"
        val svc = "com.autorefresh.drama.accessibility.DramaAccessibilityService"
        assertTrue(AccessibilityHelper.isServiceEnabledInSettings("$pkg/$svc", pkg, svc))
        assertTrue(AccessibilityHelper.isServiceEnabledInSettings("other/Svc:$pkg/.accessibility.DramaAccessibilityService", pkg, svc))
        assertFalse(AccessibilityHelper.isServiceEnabledInSettings("com.other.app/$svc", pkg, svc))
        assertFalse(AccessibilityHelper.isServiceEnabledInSettings(null, pkg, svc))

        val miui35 = AccessibilityHelper.buildGuidanceMessage(RomType.MIUI_HYPEROS, 35, AccessibilityState.NOT_ENABLED)
        assertTrue(miui35.contains("已关闭读取窗口文字权限"))
        assertTrue(miui35.contains("已下载的应用"))
        assertTrue(miui35.contains("允许受限设置"))

        val aosp31 = AccessibilityHelper.buildGuidanceMessage(RomType.AOSP_OTHER, 31, AccessibilityState.ENABLED_BUT_DISCONNECTED)
        assertTrue(aosp31.contains("服务异常断开"))
        assertFalse(aosp31.contains("允许受限设置"))
    }

    @Test
    fun advisorSuppressesShizukuWarningInNoShizukuMode() {
        val profile = DeviceProfileDetector.detectFromFields("Redmi", "Xiaomi", "23054RA19C", "15", 35, mapOf("ro.mi.os.version.name" to "OS2.0"))

        val pureA11yReport = CapabilityReport(
            deviceProfile = profile,
            shizukuCheck = ProbeCheckResult("SHIZUKU", "Shizuku 增强引擎", CheckStatus.SKIPPED, "可选", "OPTIONAL_NOT_RUNNING"),
            screenshotCheck = ProbeCheckResult("SCREENSHOT", "截屏", CheckStatus.PASS, "ok"),
            touchInjectionCheck = ProbeCheckResult("TOUCH", "手势", CheckStatus.PASS, "ok"),
            virtualDisplayCheck = ProbeCheckResult("VIRTUAL_DISPLAY", "虚拟屏", CheckStatus.SKIPPED, "可选"),
            virtualDisplayTier = VirtualDisplayTier.UNTESTED,
            systemFreeformSupported = true,
            audioMuteCheck = ProbeCheckResult("AUDIO_MUTE", "静音", CheckStatus.SKIPPED, "可选"),
            audioMuteStatus = AudioMuteStatus.SKIPPED,
            keepAliveCheck = ProbeCheckResult("KEEP_ALIVE", "保活", CheckStatus.PASS, "ok"),
            accessibilityCheck = ProbeCheckResult("ACCESSIBILITY", "无障碍", CheckStatus.PASS, "ok")
        )
        assertTrue(DeviceCapabilityAdvisor.generateAdvice(pureA11yReport).isEmpty())

        val missingBothReport = pureA11yReport.copy(
            accessibilityCheck = ProbeCheckResult("ACCESSIBILITY", "无障碍", CheckStatus.FAIL, "未开启", "NOT_ENABLED"),
            shizukuCheck = ProbeCheckResult("SHIZUKU", "Shizuku 增强引擎", CheckStatus.FAIL, "未运行", "NOT_RUNNING")
        )
        val advice = DeviceCapabilityAdvisor.generateAdvice(missingBothReport)
        assertTrue(advice.any { it.action == SystemSettingsAction.OPEN_ACCESSIBILITY_SETTINGS })
    }

    @Test
    fun stateMachineNormalizesShortenedAppBrandComponent() {
        val sm = com.autorefresh.drama.engine.DramaWatchStateMachine()
        sm.start(1000L)
        val action = sm.onTick(
            com.autorefresh.drama.engine.MachineInput(
                nowMs = 2000L,
                observation = com.autorefresh.drama.vision.FrameObservation(hasDramaUi = true),
                currentFocus = "com.tencent.mm/com.tencent.mm.plugin.appbrand.ui.AppBrandUI00",
                baselineFocus = "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI00",
                frameStatic = false,
                isBackgroundMode = true
            )
        )
        assertTrue(action is com.autorefresh.drama.engine.MachineAction.None)
    }

    @Test
    fun advisorMapsNoOverlayToOverlaySettings() {
        val profile = DeviceProfileDetector.detectFromFields("Redmi", "Xiaomi", "23054RA19C", "15", 35, mapOf("ro.mi.os.version.name" to "OS2.0"))
        val report = CapabilityReport(
            deviceProfile = profile,
            shizukuCheck = ProbeCheckResult("SHIZUKU", "Shizuku", CheckStatus.SKIPPED, "可选", "OPTIONAL_NOT_RUNNING"),
            screenshotCheck = ProbeCheckResult("SCREENSHOT", "截屏", CheckStatus.PASS, "ok"),
            touchInjectionCheck = ProbeCheckResult("TOUCH", "手势", CheckStatus.PASS, "ok"),
            virtualDisplayCheck = ProbeCheckResult("VIRTUAL_DISPLAY", "虚拟屏", CheckStatus.SKIPPED, "可选"),
            virtualDisplayTier = VirtualDisplayTier.UNTESTED,
            systemFreeformSupported = true,
            audioMuteCheck = ProbeCheckResult("AUDIO_MUTE", "静音", CheckStatus.SKIPPED, "可选"),
            audioMuteStatus = AudioMuteStatus.SKIPPED,
            keepAliveCheck = ProbeCheckResult("KEEP_ALIVE", "悬浮窗与后台保活", CheckStatus.FAIL, "尚未授予悬浮窗权限", "NO_OVERLAY"),
            accessibilityCheck = ProbeCheckResult("ACCESSIBILITY", "无障碍", CheckStatus.PASS, "ok")
        )
        val advice = DeviceCapabilityAdvisor.generateAdvice(report)
        assertTrue(advice.any { it.action == SystemSettingsAction.OPEN_OVERLAY_SETTINGS && it.actionLabel == "去开启悬浮窗" })
    }
}
