package com.autorefresh.drama.accessibility

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.autorefresh.drama.device.RomType

enum class AccessibilityState {
    CONNECTED,
    ENABLED_BUT_DISCONNECTED,
    NOT_ENABLED
}

object AccessibilityHelper {

    fun supportsNativeScreenshot(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.R

    fun needsRestrictedSettingsHint(sdkInt: Int = Build.VERSION_CODES.TIRAMISU): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU

    fun isServiceEnabledInSettings(
        enabledServicesRaw: String?,
        packageName: String,
        serviceClassName: String
    ): Boolean {
        if (enabledServicesRaw.isNullOrBlank()) return false
        val fullName = "$packageName/$serviceClassName"
        val prefix = "$packageName."
        val shortName = if (serviceClassName.startsWith(prefix)) {
            "$packageName/.${serviceClassName.removePrefix(prefix)}"
        } else {
            null
        }
        return enabledServicesRaw.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed.equals(fullName, ignoreCase = true) ||
                (shortName != null && trimmed.equals(shortName, ignoreCase = true))
        }
    }

    fun getState(context: Context): AccessibilityState {
        if (DramaAccessibilityService.isConnected()) return AccessibilityState.CONNECTED
        val raw = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull()
        val enabled = isServiceEnabledInSettings(
            raw,
            context.packageName,
            DramaAccessibilityService::class.java.name
        )
        return if (enabled) AccessibilityState.ENABLED_BUT_DISCONNECTED else AccessibilityState.NOT_ENABLED
    }

    fun buildGuidanceMessage(
        romType: RomType,
        sdkInt: Int,
        state: AccessibilityState
    ): String {
        val sb = StringBuilder()
        if (state == AccessibilityState.ENABLED_BUT_DISCONNECTED) {
            sb.append("检测到系统开关已打开但服务异常断开，请在无障碍列表先关闭再重新开启「短剧自动过广告助手」。\n\n")
        }
        sb.append("免 Shizuku 无障碍引擎仅用于本地截屏识别广告倒计时和执行上划手势。本服务已关闭读取窗口文字权限，绝不读取微信聊天记录、密码或任何隐私内容。")
        val romPath = when (romType) {
            RomType.MIUI_HYPEROS ->
                "更多设置 → 无障碍 → 已下载的应用 → 短剧自动过广告助手 → 开启"
            RomType.COLOROS_OPLUS ->
                "其他设置 / 系统设置 → 无障碍 → 已下载的应用 → 短剧自动过广告助手 → 开启"
            RomType.ORIGINOS_VIVO ->
                "快捷与辅助 → 无障碍 → 已下载的服务 → 短剧自动过广告助手 → 开启"
            RomType.HARMONY_EMUI_MAGIC ->
                "辅助功能 → 无障碍 → 已安装的服务 → 短剧自动过广告助手 → 开启"
            RomType.ONEUI_SAMSUNG ->
                "无障碍 → 已安装的应用 → 短剧自动过广告助手 → 开启"
            RomType.AOSP_OTHER ->
                "无障碍 → 已下载的应用 → 短剧自动过广告助手 → 开启"
        }
        sb.append("\n\n开启路径：\n").append(romPath)
        if (needsRestrictedSettingsHint(sdkInt)) {
            sb.append("\n\nAndroid 13+ 受限设置提示：若系统提示「为保障安全，目前无法启用此设置」，请先点下方「先去允许受限设置」→ 在应用详情页右上角 ⋮（或底部更多）点击「允许受限设置」，再返回开启无障碍即可（只需一次，手机重启不失效）。")
        }
        return sb.toString()
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        val addNewTask = context !is Activity
        val primary = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(primary)
            true
        }.getOrElse {
            val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }

    fun openAppDetails(context: Context): Boolean {
        val addNewTask = context !is Activity
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
