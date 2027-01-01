package com.autorefresh.drama.device

object DeviceCapabilityAdvisor {

    fun generateAdvice(report: CapabilityReport): List<RemediationItem> {
        val items = mutableListOf<RemediationItem>()
        val rom = report.deviceProfile.romType

        // 0. No-Shizuku Accessibility Engine
        if (report.accessibilityCheck.status == CheckStatus.FAIL ||
            report.accessibilityCheck.errorCode == "SERVICE_DISCONNECTED"
        ) {
            val state = if (report.accessibilityCheck.errorCode == "SERVICE_DISCONNECTED") {
                com.autorefresh.drama.accessibility.AccessibilityState.ENABLED_BUT_DISCONNECTED
            } else {
                com.autorefresh.drama.accessibility.AccessibilityState.NOT_ENABLED
            }
            val tip = com.autorefresh.drama.accessibility.AccessibilityHelper.buildGuidanceMessage(
                romType = rom,
                sdkInt = report.deviceProfile.androidSdkInt,
                state = state
            )
            items.add(
                RemediationItem(
                    severity = report.accessibilityCheck.status,
                    title = if (state == com.autorefresh.drama.accessibility.AccessibilityState.ENABLED_BUT_DISCONNECTED) {
                        "无障碍服务已断开"
                    } else {
                        "建议开启无障碍服务（免 Shizuku）"
                    },
                    reason = report.accessibilityCheck.detail,
                    suggestion = tip,
                    actionLabel = "去开启无障碍(免Shizuku)",
                    action = SystemSettingsAction.OPEN_ACCESSIBILITY_SETTINGS
                )
            )
        }

        // 1. Shizuku status (only warn when actually failed, NOT when skipped in pure Accessibility mode)
        if (report.shizukuCheck.status == CheckStatus.FAIL) {
            items.add(
                RemediationItem(
                    severity = CheckStatus.FAIL,
                    title = "Shizuku 服务未就绪",
                    reason = report.shizukuCheck.detail,
                    suggestion = "请先在手机安装并激活 Shizuku（Android 11+ 可在无线调试中直接启动，无需电脑），然后授权本应用。",
                    actionLabel = "打开 Shizuku",
                    action = SystemSettingsAction.OPEN_SHIZUKU_APP
                )
            )
        }

        // 2. Touch injection (OEM security switches)
        if (report.touchInjectionCheck.status == CheckStatus.FAIL) {
            val (suggestion, label) = when (rom) {
                RomType.MIUI_HYPEROS ->
                    "小米/红米需在「开发者选项」同时开启「USB调试」和「USB调试（安全设置）」（需登录小米账号），否则模拟上滑会被 INJECT_EVENTS 拦截。" to "去开安全设置"
                RomType.COLOROS_OPLUS ->
                    "OPPO/一加/真我需在「开发者选项」关闭权限监控（开启「禁止权限监控」），否则模拟滑动可能失效。" to "去开发者选项"
                RomType.ORIGINOS_VIVO ->
                    "vivo/iQOO 需在「开发者选项」开启「USB 模拟点击」。" to "去开发者选项"
                RomType.HARMONY_EMUI_MAGIC ->
                    "华为/荣耀需在「开发者选项」开启「仅充电模式下允许 ADB 调试」。" to "去开发者选项"
                else ->
                    "请检查「开发者选项」中的 USB 调试及模拟输入权限，确保未被系统安全中心拦截。" to "去开发者选项"
            }
            items.add(
                RemediationItem(
                    severity = CheckStatus.FAIL,
                    title = "模拟上滑手势被拦截",
                    reason = report.touchInjectionCheck.detail,
                    suggestion = suggestion,
                    actionLabel = label,
                    action = SystemSettingsAction.OPEN_DEVELOPER_OPTIONS
                )
            )
        }

        // 3. Background VirtualDisplay / Freeform 3-tier strategy
        when (report.virtualDisplayTier) {
            VirtualDisplayTier.TIER2_UNTRUSTED -> {
                items.add(
                    RemediationItem(
                        severity = CheckStatus.WARN,
                        title = "后台虚拟屏已自动降级为 Tier 2",
                        reason = "当前系统（Android ${report.deviceProfile.androidVersion}）收紧了 TRUSTED 虚拟屏权限，已自动剥离该标志位兼容运行。",
                        suggestion = "可先实测后台挂机是否能正常渲染与上滑；若异常可改用系统级小窗或前台看剧模式。",
                        actionLabel = "了解详情",
                        action = SystemSettingsAction.NONE
                    )
                )
            }
            VirtualDisplayTier.TIER3_BLOCKED -> {
                val extra = if (report.systemFreeformSupported) {
                    "检测到本机支持系统级自由小窗（Freeform），后台挂机将优先尝试系统小窗方案（绝不盲点小程序自带小窗按钮）。"
                } else {
                    "本机系统封锁了非 Root 虚拟副屏与外部自由窗，建议直接使用稳定的「前台看剧自动过广告模式」或手动开启本机系统侧边栏小窗。"
                }
                items.add(
                    RemediationItem(
                        severity = CheckStatus.WARN,
                        title = "后台隐藏虚拟屏不可用",
                        reason = report.virtualDisplayCheck.detail,
                        suggestion = extra,
                        actionLabel = "知道了",
                        action = SystemSettingsAction.NONE
                    )
                )
            }
            else -> Unit
        }

        // 4. Per-Mini-Program audio isolation (NEVER touch global volume!)
        when (report.audioMuteStatus) {
            AudioMuteStatus.SUPPORTED_NEEDS_STRONG_GUARD -> {
                items.add(
                    RemediationItem(
                        severity = CheckStatus.WARN,
                        title = "播放器切集可能会重置音量",
                        reason = "检测到短剧播放器在切换时可能拉回音轨音量。",
                        suggestion = "建议开启「回调 + 300ms 强守护静音」，仅针对目标小程序 PID 保持静音，绝不影响全局媒体音量。",
                        actionLabel = "开启强守护",
                        action = SystemSettingsAction.ENABLE_STRONG_MUTE_GUARD
                    )
                )
            }
            AudioMuteStatus.UNSUPPORTED_PROXY_BLOCKED,
            AudioMuteStatus.UNSUPPORTED_BYPASS_AUDIO_TRACK -> {
                val (suggestion, label, action) = when (rom) {
                    RomType.MIUI_HYPEROS -> Triple(
                        "本机系统限制了单进程音轨静音（本 App 绝不会误调你的全局音量键）。推荐前往小米「声音设置 → 声音助手」开启「多应用媒体音调节」和「允许多应用同时发声」，手动将微信音量条拉至 0%，即可边听歌边静音挂剧。",
                        "打开声音设置",
                        SystemSettingsAction.OPEN_SOUND_SETTINGS
                    )
                    RomType.ONEUI_SAMSUNG -> Triple(
                        "本机限制了单进程音轨静音（绝不修改全局音量）。推荐在三星「Sound Assistant」中单独调节微信媒体音量。",
                        "打开声音设置",
                        SystemSettingsAction.OPEN_SOUND_SETTINGS
                    )
                    else -> Triple(
                        "当前系统限制了对单个小程序音轨独立静音（本 App 绝不会修改你的全局音量键）。建议开启「广告页喇叭图标辅助轻点」或使用本机系统分应用音量功能。",
                        "打开声音设置",
                        SystemSettingsAction.OPEN_SOUND_SETTINGS
                    )
                }
                items.add(
                    RemediationItem(
                        severity = CheckStatus.WARN,
                        title = "单小程序独立静音受系统限制",
                        reason = report.audioMuteCheck.detail,
                        suggestion = suggestion,
                        actionLabel = label,
                        action = action
                    )
                )
            }
            else -> Unit
        }

        // 5. Keep-alive / Overlay
        if (report.keepAliveCheck.status != CheckStatus.PASS) {
            val withShizuku = report.shizukuCheck.status == CheckStatus.PASS
            val brandTip = when (rom) {
                RomType.MIUI_HYPEROS -> if (withShizuku) {
                    "请将本 App 与 Shizuku 省电策略设为「无限制」，并在多任务界面下拉锁定卡片。"
                } else {
                    "请将本 App 省电策略设为「无限制」，并在多任务界面下拉锁定卡片。"
                }
                RomType.COLOROS_OPLUS -> if (withShizuku) {
                    "请在电池管理中允许本 App 与 Shizuku 完全后台行为与自启动。"
                } else {
                    "请在电池管理中允许本 App 完全后台行为与自启动。"
                }
                RomType.ORIGINOS_VIVO -> "请在省电设置中允许后台高耗电与自启动。"
                RomType.HARMONY_EMUI_MAGIC -> "请在「应用启动管理」切换为手动管理并全部打开。"
                else -> "建议授予悬浮窗权限并关闭本应用的电池优化，避免后台被杀。"
            }
            val isNoOverlay = report.keepAliveCheck.errorCode == "NO_OVERLAY"
            items.add(
                RemediationItem(
                    severity = report.keepAliveCheck.status,
                    title = "悬浮窗 / 后台保活待完善",
                    reason = report.keepAliveCheck.detail,
                    suggestion = brandTip,
                    actionLabel = if (isNoOverlay) "去开启悬浮窗" else "去设置电池优化",
                    action = if (isNoOverlay) SystemSettingsAction.OPEN_OVERLAY_SETTINGS else SystemSettingsAction.OPEN_BATTERY_OPTIMIZATION
                )
            )
        }

        return items
    }
}
