package com.autorefresh.drama.device

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.autorefresh.drama.accessibility.AccessibilityHelper
import com.autorefresh.drama.accessibility.AccessibilityState
import com.autorefresh.drama.accessibility.DramaAccessibilityService
import com.autorefresh.drama.shizuku.ShizukuShellClient
import com.autorefresh.drama.vision.FrameRegionExtractor

class CapabilityProber(
    private val context: Context,
    private val shizuku: ShizukuShellClient
) {

    /**
     * Runs the device capability audit across both no-Shizuku Accessibility engine
     * and optional Shizuku enhanced engine.
     * CALLER MUST obtain explicit user consent via CapabilityConsentDialog BEFORE calling this.
     * Never calls AudioManager.setStreamVolume or adjustStreamVolume.
     */
    suspend fun runFullAudit(): Pair<CapabilityReport, List<RemediationItem>> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volBefore = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1

        val shizukuRunning = shizuku.isShizukuRunning()
        val shizukuPerm = shizukuRunning && shizuku.hasShizukuPermission()
        val shizukuConnected = shizukuPerm && shizuku.ensureConnected(5000L)

        val propMap = if (shizukuConnected) {
            listOf(
                "ro.mi.os.version.name",
                "ro.miui.ui.version.name",
                "ro.build.version.oplusrom",
                "ro.build.version.opporom",
                "ro.vivo.os.version",
                "hw_sc.build.platform.version",
                "ro.build.version.emui",
                "ro.build.version.magic",
                "ro.build.version.oneui"
            ).associateWith { shizuku.getSystemProperty(it) }
        } else {
            emptyMap()
        }

        val profile = DeviceProfileDetector.detectFromFields(
            brand = Build.BRAND.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            androidSdkInt = Build.VERSION.SDK_INT,
            properties = propMap
        )

        // 0. No-Shizuku Accessibility engine check
        val a11yState = AccessibilityHelper.getState(context)
        val a11yCanShot = AccessibilityHelper.supportsNativeScreenshot()
        val a11yCheck = when {
            a11yState == AccessibilityState.CONNECTED && a11yCanShot ->
                ProbeCheckResult(
                    "ACCESSIBILITY",
                    "免Shizuku无障碍引擎",
                    CheckStatus.PASS,
                    "已连接（免 Shizuku 可直接运行前台看剧模式）"
                )
            a11yState == AccessibilityState.CONNECTED && !a11yCanShot ->
                ProbeCheckResult(
                    "ACCESSIBILITY",
                    "免Shizuku无障碍引擎",
                    CheckStatus.WARN,
                    "无障碍已开但系统低于 Android 11，不支持原生截屏",
                    "API_BELOW_30"
                )
            a11yState == AccessibilityState.ENABLED_BUT_DISCONNECTED ->
                ProbeCheckResult(
                    "ACCESSIBILITY",
                    "免Shizuku无障碍引擎",
                    CheckStatus.WARN,
                    "系统开关已开但服务断开，请关闭再重开无障碍开关",
                    "SERVICE_DISCONNECTED"
                )
            else ->
                ProbeCheckResult(
                    "ACCESSIBILITY",
                    "免Shizuku无障碍引擎",
                    if (shizukuConnected) CheckStatus.WARN else CheckStatus.FAIL,
                    "未开启无障碍服务（开启后无需 Shizuku 即可自动跳广告）",
                    "NOT_ENABLED"
                )
        }
        val a11yReady = a11yCheck.status == CheckStatus.PASS

        // 1. Shizuku Check (optional enhanced engine when Accessibility is ready)
        val shizukuCheck = when {
            shizukuConnected ->
                ProbeCheckResult("SHIZUKU", "Shizuku 增强引擎", CheckStatus.PASS, "已连接 (uid 2000，支持后台虚拟屏与独立静音)")
            a11yReady ->
                ProbeCheckResult(
                    "SHIZUKU",
                    "Shizuku 增强引擎",
                    CheckStatus.SKIPPED,
                    "未启用（可选增强：仅后台虚拟屏与独立静音需要，前台模式已免 Shizuku 就绪）",
                    "OPTIONAL_NOT_RUNNING"
                )
            shizukuRunning && !shizukuPerm ->
                ProbeCheckResult("SHIZUKU", "Shizuku 增强引擎", CheckStatus.FAIL, "Shizuku 已运行但尚未授权本应用", "NO_PERMISSION")
            else ->
                ProbeCheckResult("SHIZUKU", "Shizuku 增强引擎", CheckStatus.FAIL, "Shizuku 未运行，请先激活", "NOT_RUNNING")
        }

        // Neither engine ready -> skip runtime probes
        if (!a11yReady && !shizukuConnected) {
            val keepAlive = checkKeepAlive()
            val skipped = ProbeCheckResult("SKIP", "待引擎就绪后检测", CheckStatus.SKIPPED, "请先开启免 Shizuku 无障碍服务（或激活 Shizuku）", "ENGINE_REQUIRED")
            val report = CapabilityReport(
                deviceProfile = profile,
                shizukuCheck = shizukuCheck,
                screenshotCheck = skipped.copy(code = "SCREENSHOT", title = "截屏与 OCR 管道"),
                touchInjectionCheck = skipped.copy(code = "TOUCH", title = "模拟滑动手势"),
                virtualDisplayCheck = skipped.copy(code = "VIRTUAL_DISPLAY", title = "后台隐藏虚拟副屏"),
                virtualDisplayTier = VirtualDisplayTier.UNTESTED,
                systemFreeformSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
                audioMuteCheck = skipped.copy(code = "AUDIO_MUTE", title = "单小程序独立静音"),
                audioMuteStatus = AudioMuteStatus.SKIPPED,
                keepAliveCheck = keepAlive,
                globalVolumeBefore = volBefore,
                globalVolumeAfter = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1,
                accessibilityCheck = a11yCheck
            )
            return report to DeviceCapabilityAdvisor.generateAdvice(report)
        }

        // 2. Screenshot check (prefer Accessibility if ready, else Shizuku)
        val screenshotCheck = if (a11yReady) {
            val a11y = DramaAccessibilityService.getInstance()
            val t0 = System.currentTimeMillis()
            val bmp = a11y?.captureScreenBitmap()
            val costMs = System.currentTimeMillis() - t0
            if (bmp != null) {
                val w = bmp.width
                val h = bmp.height
                bmp.recycle()
                ProbeCheckResult(
                    "SCREENSHOT",
                    "截屏与内存管道",
                    CheckStatus.PASS,
                    "无障碍原生截屏正常 (${w}×${h}, ${costMs}ms)"
                )
            } else {
                ProbeCheckResult(
                    "SCREENSHOT",
                    "截屏与内存管道",
                    CheckStatus.FAIL,
                    "无障碍截屏失败，请重试或检查无障碍开关",
                    "A11Y_SCREENCAP_FAILED"
                )
            }
        } else {
            val t0 = System.currentTimeMillis()
            val pngBytes = shizuku.captureMainScreenPng()
            val costMs = System.currentTimeMillis() - t0
            if (pngBytes != null) {
                val dims = FrameRegionExtractor.decodeBounds(pngBytes)
                ProbeCheckResult(
                    "SCREENSHOT",
                    "截屏与内存管道",
                    CheckStatus.PASS,
                    "正常 (${dims.first}×${dims.second}, ${costMs}ms)"
                )
            } else {
                ProbeCheckResult(
                    "SCREENSHOT",
                    "截屏与内存管道",
                    CheckStatus.FAIL,
                    "内存管道截屏失败",
                    "SCREENCAP_FAILED"
                )
            }
        }

        // 3. Touch injection self-test
        val touchCheck = if (a11yReady) {
            val a11y = DramaAccessibilityService.getInstance()
            val res = a11y?.dispatchSwipe(50, 500, 50, 500, 60)
            if (res?.ok == true) {
                ProbeCheckResult("TOUCH", "模拟滑动手势", CheckStatus.PASS, "无障碍曲线手势注入正常")
            } else {
                ProbeCheckResult(
                    "TOUCH",
                    "模拟滑动手势",
                    CheckStatus.FAIL,
                    res?.detail ?: "无障碍手势注入失败",
                    "A11Y_GESTURE_FAILED"
                )
            }
        } else {
            val swipeTest = shizuku.swipe(0, 50, 500, 50, 500, 40)
            if (swipeTest.ok) {
                ProbeCheckResult("TOUCH", "模拟滑动手势", CheckStatus.PASS, "手势注入正常")
            } else {
                val errCode = if (swipeTest.securityBlocked) "INJECT_EVENTS_DENIED" else "INPUT_FAILED"
                val msg = (swipeTest.stderr.ifBlank { swipeTest.stdout }).take(160)
                ProbeCheckResult(
                    "TOUCH",
                    "模拟滑动手势",
                    CheckStatus.FAIL,
                    msg.ifBlank { "手势注入被系统拦截" },
                    errCode
                )
            }
        }

        // 4 & 5. VirtualDisplay + Per-PID Audio Isolation (Shizuku-only optional features)
        val vdTier: VirtualDisplayTier
        val vdCheck: ProbeCheckResult
        val audioStatus: AudioMuteStatus
        val audioCheck: ProbeCheckResult

        if (!shizukuConnected) {
            vdTier = VirtualDisplayTier.UNTESTED
            vdCheck = ProbeCheckResult(
                "VIRTUAL_DISPLAY",
                "后台隐藏虚拟副屏",
                CheckStatus.SKIPPED,
                "仅后台隐身挂机/独立静音需要 Shizuku（前台模式免此项）",
                "OPTIONAL_SHIZUKU_ONLY"
            )
            audioStatus = AudioMuteStatus.SKIPPED
            audioCheck = ProbeCheckResult(
                "AUDIO_MUTE",
                "单小程序独立静音",
                CheckStatus.SKIPPED,
                "仅后台隐身挂机/独立静音需要 Shizuku（前台模式免此项）",
                "OPTIONAL_SHIZUKU_ONLY"
            )
        } else {
            val vdRes = shizuku.createVirtualDisplay(720, 1600, 320, tryTrusted = true)
            vdTier = when (vdRes.tier) {
                "TIER1_TRUSTED" -> if (vdRes.ok) VirtualDisplayTier.TIER1_TRUSTED else VirtualDisplayTier.TIER3_BLOCKED
                "TIER2_UNTRUSTED" -> if (vdRes.ok) VirtualDisplayTier.TIER2_UNTRUSTED else VirtualDisplayTier.TIER3_BLOCKED
                else -> VirtualDisplayTier.TIER3_BLOCKED
            }
            var vdInputOk = false
            if (vdRes.ok && vdRes.displayId > 0) {
                vdInputOk = shizuku.swipe(vdRes.displayId, 360, 1000, 360, 450, 120).ok
            }
            shizuku.destroyVirtualDisplay()

            vdCheck = when (vdTier) {
                VirtualDisplayTier.TIER1_TRUSTED -> ProbeCheckResult(
                    "VIRTUAL_DISPLAY",
                    "后台隐藏虚拟副屏",
                    if (vdInputOk) CheckStatus.PASS else CheckStatus.WARN,
                    if (vdInputOk) "完整支持 (Tier 1 + 定向触控正常)" else "虚拟屏可创建但定向触控异常",
                    if (vdInputOk) "" else "VD_INPUT_FAILED"
                )
                VirtualDisplayTier.TIER2_UNTRUSTED -> ProbeCheckResult(
                    "VIRTUAL_DISPLAY",
                    "后台隐藏虚拟副屏",
                    CheckStatus.WARN,
                    "已降级为 Tier 2 (非 TRUSTED 兼容模式)${if (vdRes.fallbackFromError.isNotBlank()) " · " + vdRes.fallbackFromError.take(90) else ""}",
                    "TIER2_FALLBACK"
                )
                else -> ProbeCheckResult(
                    "VIRTUAL_DISPLAY",
                    "后台隐藏虚拟副屏",
                    CheckStatus.FAIL,
                    vdRes.error.ifBlank { "系统限制非 Root 创建虚拟副屏" },
                    "VD_BLOCKED"
                )
            }

            val audioProbe = shizuku.probeAudioIsolationCapability()
            val audioOk = audioProbe.optBoolean("ok", false)
            val audioCode = audioProbe.optString("code", "UNKNOWN")
            audioStatus = when {
                audioOk && audioCode == "SUPPORTED_VERIFIED" -> AudioMuteStatus.SUPPORTED_VERIFIED
                audioOk -> AudioMuteStatus.SUPPORTED_API_NO_ACTIVE_STREAM
                else -> AudioMuteStatus.UNSUPPORTED_PROXY_BLOCKED
            }
            val volAfter = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
            audioCheck = when (audioStatus) {
                AudioMuteStatus.SUPPORTED_VERIFIED -> ProbeCheckResult(
                    "AUDIO_MUTE",
                    "单小程序独立静音",
                    CheckStatus.PASS,
                    "支持独立音轨控音 (全局音量保持 $volBefore→$volAfter 未变)"
                )
                AudioMuteStatus.SUPPORTED_API_NO_ACTIVE_STREAM -> ProbeCheckResult(
                    "AUDIO_MUTE",
                    "单小程序独立静音",
                    CheckStatus.PASS,
                    "接口可用 (播放短剧时将自动实测验证，绝不改全局音量 $volBefore→$volAfter)"
                )
                else -> ProbeCheckResult(
                    "AUDIO_MUTE",
                    "单小程序独立静音",
                    CheckStatus.WARN,
                    audioProbe.optString("error").ifBlank { "系统限制调用 PlayerProxy.setVolume" },
                    audioCode
                )
            }
        }

        // 6. Keep-alive & overlay check
        val keepAliveCheck = checkKeepAlive()

        val report = CapabilityReport(
            deviceProfile = profile,
            shizukuCheck = shizukuCheck,
            screenshotCheck = screenshotCheck,
            touchInjectionCheck = touchCheck,
            virtualDisplayCheck = vdCheck,
            virtualDisplayTier = vdTier,
            systemFreeformSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            audioMuteCheck = audioCheck,
            audioMuteStatus = audioStatus,
            keepAliveCheck = keepAliveCheck,
            globalVolumeBefore = volBefore,
            globalVolumeAfter = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1,
            accessibilityCheck = a11yCheck
        )
        return report to DeviceCapabilityAdvisor.generateAdvice(report)
    }

    private fun checkKeepAlive(): ProbeCheckResult {
        val overlayOk = Settings.canDrawOverlays(context)
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        return when {
            overlayOk && batteryExempt -> ProbeCheckResult(
                "KEEP_ALIVE",
                "悬浮窗与后台保活",
                CheckStatus.PASS,
                "悬浮窗已授权且已加入电池优化白名单"
            )
            !overlayOk -> ProbeCheckResult(
                "KEEP_ALIVE",
                "悬浮窗与后台保活",
                CheckStatus.FAIL,
                "尚未授予悬浮窗权限",
                "NO_OVERLAY"
            )
            else -> ProbeCheckResult(
                "KEEP_ALIVE",
                "悬浮窗与后台保活",
                CheckStatus.WARN,
                "悬浮窗已开，建议加入电池优化白名单防杀后台",
                "BATTERY_NOT_EXEMPT"
            )
        }
    }
}
