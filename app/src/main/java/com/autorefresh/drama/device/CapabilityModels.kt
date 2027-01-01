package com.autorefresh.drama.device

enum class CheckStatus {
    PASS,
    WARN,
    FAIL,
    SKIPPED
}

enum class VirtualDisplayTier {
    TIER1_TRUSTED,
    TIER2_UNTRUSTED,
    TIER3_BLOCKED,
    UNTESTED
}

enum class AudioMuteStatus {
    SUPPORTED_VERIFIED,
    SUPPORTED_NEEDS_STRONG_GUARD,
    SUPPORTED_API_NO_ACTIVE_STREAM,
    UNSUPPORTED_PROXY_BLOCKED,
    UNSUPPORTED_BYPASS_AUDIO_TRACK,
    SKIPPED
}

enum class SystemSettingsAction {
    OPEN_DEVELOPER_OPTIONS,
    OPEN_SOUND_SETTINGS,
    OPEN_OVERLAY_SETTINGS,
    OPEN_BATTERY_OPTIMIZATION,
    OPEN_APP_DETAILS,
    OPEN_SHIZUKU_APP,
    OPEN_ACCESSIBILITY_SETTINGS,
    ENABLE_STRONG_MUTE_GUARD,
    NONE
}

data class ProbeCheckResult(
    val code: String,
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val errorCode: String = ""
)

data class CapabilityReport(
    val deviceProfile: DeviceProfile,
    val shizukuCheck: ProbeCheckResult,
    val screenshotCheck: ProbeCheckResult,
    val touchInjectionCheck: ProbeCheckResult,
    val virtualDisplayCheck: ProbeCheckResult,
    val virtualDisplayTier: VirtualDisplayTier,
    val systemFreeformSupported: Boolean,
    val audioMuteCheck: ProbeCheckResult,
    val audioMuteStatus: AudioMuteStatus,
    val keepAliveCheck: ProbeCheckResult,
    val globalVolumeBefore: Int = -1,
    val globalVolumeAfter: Int = -1,
    val timestampMs: Long = System.currentTimeMillis(),
    val accessibilityCheck: ProbeCheckResult = ProbeCheckResult(
        "ACCESSIBILITY",
        "免Shizuku无障碍引擎",
        CheckStatus.SKIPPED,
        "未检测"
    )
)

data class RemediationItem(
    val severity: CheckStatus,
    val title: String,
    val reason: String,
    val suggestion: String,
    val actionLabel: String,
    val action: SystemSettingsAction
)
