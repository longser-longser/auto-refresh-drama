package com.autorefresh.drama.device

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

enum class OverlayIntentKind {
    MIUI_APP_PERM_EDITOR,
    APP_DETAILS,
    OVERLAY_LIST_WITH_PACKAGE,
    OVERLAY_LIST
}

object OverlayPermissionHelper {

    fun buildDirectOverlayPlan(romType: RomType, sdkInt: Int): List<OverlayIntentKind> = when {
        romType == RomType.MIUI_HYPEROS -> listOf(
            OverlayIntentKind.MIUI_APP_PERM_EDITOR,
            OverlayIntentKind.APP_DETAILS
        )
        sdkInt < Build.VERSION_CODES.R -> listOf(
            OverlayIntentKind.OVERLAY_LIST_WITH_PACKAGE,
            OverlayIntentKind.APP_DETAILS
        )
        else -> listOf(OverlayIntentKind.APP_DETAILS)
    }

    fun buildGuidanceMessage(
        romType: RomType,
        shizukuRunning: Boolean,
        hasShizukuPermission: Boolean
    ): String {
        val pathText = when (romType) {
            RomType.MIUI_HYPEROS ->
                "将直接打开「短剧自动过广告助手」本应用权限页 → 开启「显示悬浮窗」，返回后自动弹出胶囊。"
            RomType.COLOROS_OPLUS, RomType.ORIGINOS_VIVO, RomType.HARMONY_EMUI_MAGIC ->
                "将直接打开本应用详情页 → 点「权限」→ 开启「悬浮窗」，返回后自动弹出胶囊。"
            RomType.ONEUI_SAMSUNG, RomType.AOSP_OTHER ->
                "将直接打开本应用详情页 → 开启「显示在其他应用上层 / 出现在顶部」，返回后自动弹出胶囊。"
        }
        val base = "悬浮窗权限仅用于在刷剧时显示边缘迷你启停胶囊，不会跳进系统几十/几百个应用的列表中翻找。\n\n$pathText"
        return if (shizukuRunning && !hasShizukuPermission) {
            "$base\n\n小提示：检测到 Shizuku 已运行但尚未授权本应用，也可直接点「授权 Shizuku (一键免找)」自动开启，无需进入设置页。"
        } else {
            base
        }
    }

    fun buildCandidateIntents(
        romType: RomType,
        sdkInt: Int,
        packageName: String
    ): List<Intent> {
        val intents = mutableListOf<Intent>()
        for (kind in buildDirectOverlayPlan(romType, sdkInt)) {
            when (kind) {
                OverlayIntentKind.MIUI_APP_PERM_EDITOR -> {
                    intents.add(
                        Intent("miui.intent.action.APP_PERM_EDITOR")
                            .setClassName(
                                "com.miui.securitycenter",
                                "com.miui.permcenter.permissions.PermissionsEditorActivity"
                            )
                            .putExtra("extra_pkgname", packageName)
                    )
                    intents.add(
                        Intent("miui.intent.action.APP_PERM_EDITOR")
                            .putExtra("extra_pkgname", packageName)
                    )
                }
                OverlayIntentKind.APP_DETAILS -> {
                    intents.add(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                OverlayIntentKind.OVERLAY_LIST_WITH_PACKAGE -> {
                    intents.add(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                OverlayIntentKind.OVERLAY_LIST -> {
                    intents.add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
            }
        }
        return intents
    }

    fun openDirectOverlaySettings(
        context: Context,
        romType: RomType,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        for (intent in buildCandidateIntents(romType, sdkInt, context.packageName)) {
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
            true
        }.getOrDefault(false)
    }
}
