package com.autorefresh.drama.engine

import android.content.Context
import com.autorefresh.drama.BuildConfig
import com.autorefresh.drama.vision.AdParserConfig

enum class RunMode(val displayName: String) {
    FOREGROUND_WATCH("前台看剧辅助"),
    BACKGROUND_VIRTUAL_DISPLAY("后台挂机刷时长")
}

data class ConfigSnapshot(
    val runMode: RunMode = RunMode.FOREGROUND_WATCH,
    val normalPollMs: Long = 1500L,
    val countdownPollMs: Long = 600L,
    val stuckTimeoutSec: Int = 35,
    val maxSwipeRetries: Int = 3,
    val maxBackRetries: Int = 3,
    val muteTargets: List<String> = listOf("绿泡泡短剧"),
    val strongMuteGuard: Boolean = false,
    val ignoreAudioFocusInBg: Boolean = true,
    val autoStopMinutes: Int = 60, // 0 = unlimited
    val lowBatteryStopPercent: Int = 15,
    val dramaKeywords: List<String> = AdParserConfig().dramaKeywords,
    val adBadgeKeywords: List<String> = AdParserConfig().adBadgeKeywords,
    val adCtaKeywords: List<String> = AdParserConfig().adCtaKeywords,
    val terminalKeywords: List<String> = AdParserConfig().terminalKeywords,
    val telemetryOptIn: Boolean = false,
    val telemetryServerUrl: String = BuildConfig.TELEMETRY_SERVER_URL,
    val telemetryApiKey: String = BuildConfig.TELEMETRY_API_KEY,
    val updateManifestUrl: String = BuildConfig.UPDATE_MANIFEST_URL,
    val updateGiteeRepo: String = BuildConfig.UPDATE_GITEE_REPO,
    val updateGithubRepo: String = BuildConfig.UPDATE_GITHUB_REPO
) {
    fun toParserConfig(): AdParserConfig = AdParserConfig(
        dramaKeywords = dramaKeywords,
        adBadgeKeywords = adBadgeKeywords,
        adCtaKeywords = adCtaKeywords,
        terminalKeywords = terminalKeywords
    )
}

class AppConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("auto_refresh_drama_prefs", Context.MODE_PRIVATE)

    fun load(): ConfigSnapshot {
        val defaults = ConfigSnapshot()
        val modeName = prefs.getString("runMode", defaults.runMode.name)
        val mode = runCatching { RunMode.valueOf(modeName ?: defaults.runMode.name) }.getOrDefault(defaults.runMode)
        return ConfigSnapshot(
            runMode = mode,
            normalPollMs = prefs.getLong("normalPollMs", defaults.normalPollMs).coerceIn(500L, 5000L),
            countdownPollMs = prefs.getLong("countdownPollMs", defaults.countdownPollMs).coerceIn(300L, 2000L),
            stuckTimeoutSec = prefs.getInt("stuckTimeoutSec", defaults.stuckTimeoutSec).coerceIn(15, 180),
            maxSwipeRetries = prefs.getInt("maxSwipeRetries", defaults.maxSwipeRetries).coerceIn(1, 6),
            maxBackRetries = prefs.getInt("maxBackRetries", defaults.maxBackRetries).coerceIn(1, 6),
            muteTargets = readList("muteTargets", defaults.muteTargets),
            strongMuteGuard = prefs.getBoolean("strongMuteGuard", defaults.strongMuteGuard),
            ignoreAudioFocusInBg = prefs.getBoolean("ignoreAudioFocusInBg", defaults.ignoreAudioFocusInBg),
            autoStopMinutes = prefs.getInt("autoStopMinutes", defaults.autoStopMinutes).coerceIn(0, 600),
            lowBatteryStopPercent = prefs.getInt("lowBatteryStopPercent", defaults.lowBatteryStopPercent).coerceIn(0, 50),
            dramaKeywords = readList("dramaKeywords", defaults.dramaKeywords),
            adBadgeKeywords = readList("adBadgeKeywords", defaults.adBadgeKeywords),
            adCtaKeywords = readList("adCtaKeywords", defaults.adCtaKeywords),
            terminalKeywords = readList("terminalKeywords", defaults.terminalKeywords),
            telemetryOptIn = prefs.getBoolean("telemetryOptIn", defaults.telemetryOptIn),
            telemetryServerUrl = prefs.getString("telemetryServerUrl", null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.TELEMETRY_SERVER_URL,
            telemetryApiKey = prefs.getString("telemetryApiKey", null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.TELEMETRY_API_KEY,
            updateManifestUrl = prefs.getString("updateManifestUrl", null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.UPDATE_MANIFEST_URL,
            updateGiteeRepo = prefs.getString("updateGiteeRepo", null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.UPDATE_GITEE_REPO,
            updateGithubRepo = prefs.getString("updateGithubRepo", null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.UPDATE_GITHUB_REPO
        )
    }

    fun save(snapshot: ConfigSnapshot) {
        prefs.edit()
            .putString("runMode", snapshot.runMode.name)
            .putLong("normalPollMs", snapshot.normalPollMs)
            .putLong("countdownPollMs", snapshot.countdownPollMs)
            .putInt("stuckTimeoutSec", snapshot.stuckTimeoutSec)
            .putInt("maxSwipeRetries", snapshot.maxSwipeRetries)
            .putInt("maxBackRetries", snapshot.maxBackRetries)
            .putString("muteTargets", snapshot.muteTargets.joinToString("\n"))
            .putBoolean("strongMuteGuard", snapshot.strongMuteGuard)
            .putBoolean("ignoreAudioFocusInBg", snapshot.ignoreAudioFocusInBg)
            .putInt("autoStopMinutes", snapshot.autoStopMinutes)
            .putInt("lowBatteryStopPercent", snapshot.lowBatteryStopPercent)
            .putString("dramaKeywords", snapshot.dramaKeywords.joinToString("\n"))
            .putString("adBadgeKeywords", snapshot.adBadgeKeywords.joinToString("\n"))
            .putString("adCtaKeywords", snapshot.adCtaKeywords.joinToString("\n"))
            .putString("terminalKeywords", snapshot.terminalKeywords.joinToString("\n"))
            .putBoolean("telemetryOptIn", snapshot.telemetryOptIn)
            .putString("telemetryServerUrl", snapshot.telemetryServerUrl)
            .putString("telemetryApiKey", snapshot.telemetryApiKey)
            .putString("updateManifestUrl", snapshot.updateManifestUrl)
            .putString("updateGiteeRepo", snapshot.updateGiteeRepo)
            .putString("updateGithubRepo", snapshot.updateGithubRepo)
            .apply()
    }

    fun resetDefaults() {
        save(ConfigSnapshot())
    }

    fun addMuteTarget(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val cur = load()
        if (cur.muteTargets.any { it.equals(clean, ignoreCase = true) }) return
        save(cur.copy(muteTargets = cur.muteTargets + clean))
    }

    private fun readList(key: String, fallback: List<String>): List<String> {
        val raw = prefs.getString(key, null) ?: return fallback
        val parsed = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return if (parsed.isEmpty()) fallback else parsed
    }
}
