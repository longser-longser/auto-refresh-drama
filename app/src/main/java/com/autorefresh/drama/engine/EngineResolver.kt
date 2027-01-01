package com.autorefresh.drama.engine

enum class ActiveEngine(val displayName: String, val tag: String) {
    ACCESSIBILITY("无障碍引擎(免Shizuku)", "A11Y"),
    SHIZUKU("Shizuku增强引擎", "SHIZUKU")
}

sealed class EngineSelectionResult {
    data class Ready(val engine: ActiveEngine, val reason: String) : EngineSelectionResult()
    data class Unavailable(
        val userMessage: String,
        val needAccessibility: Boolean,
        val needShizuku: Boolean
    ) : EngineSelectionResult()
}

object EngineResolver {

    fun resolve(
        runMode: RunMode,
        accessibilityConnected: Boolean,
        accessibilityCanScreenshot: Boolean,
        shizukuReady: Boolean
    ): EngineSelectionResult = when (runMode) {
        RunMode.FOREGROUND_WATCH -> when {
            accessibilityConnected && accessibilityCanScreenshot ->
                EngineSelectionResult.Ready(ActiveEngine.ACCESSIBILITY, "免 Shizuku 无障碍引擎已就绪")
            shizukuReady ->
                EngineSelectionResult.Ready(ActiveEngine.SHIZUKU, "Shizuku 引擎已就绪")
            accessibilityConnected && !accessibilityCanScreenshot ->
                EngineSelectionResult.Unavailable(
                    userMessage = "当前安卓版本（Android 10 及以下）不支持无障碍原生截屏，请启用 Shizuku 或升级至 Android 11+",
                    needAccessibility = false,
                    needShizuku = true
                )
            else ->
                EngineSelectionResult.Unavailable(
                    userMessage = "请先开启「无障碍服务」（无需 Shizuku，重启不失效，开启后即可自动跳广告）",
                    needAccessibility = true,
                    needShizuku = false
                )
        }
        RunMode.BACKGROUND_VIRTUAL_DISPLAY -> when {
            shizukuReady ->
                EngineSelectionResult.Ready(ActiveEngine.SHIZUKU, "Shizuku 增强引擎已就绪")
            else ->
                EngineSelectionResult.Unavailable(
                    userMessage = "「后台隐身挂机 + 单小程序静音」受安卓系统限制需要 Shizuku 增强权限；如不想安装 Shizuku，请切换到「前台看剧辅助模式」免 Shizuku 运行",
                    needAccessibility = !accessibilityConnected && accessibilityCanScreenshot,
                    needShizuku = true
                )
        }
    }
}
