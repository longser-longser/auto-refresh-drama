package com.autorefresh.drama.engine

import com.autorefresh.drama.vision.FrameObservation

enum class WatchState {
    IDLE,
    WATCHING_DRAMA,
    STANDBY_OUT_OF_APP,
    AD_COUNTDOWN,
    AD_READY_TO_SWIPE,
    VERIFYING_SWIPE,
    RECOVERING_BACK,
    CHECKING_STUCK,
    PAUSED_ALERT
}

data class MachineInput(
    val nowMs: Long,
    val observation: FrameObservation,
    val currentFocus: String,
    val baselineFocus: String,
    val frameStatic: Boolean,
    val fullScreenTerminalDetected: Boolean = false,
    val isBackgroundMode: Boolean = false,
    val batteryPercent: Int = 100
)

sealed class MachineAction {
    data class None(val nextPollMs: Long) : MachineAction()
    data class SwipeUp(val retryAttempt: Int, val nextPollMs: Long, val reason: String) : MachineAction()
    data class PressBack(val attempt: Int, val nextPollMs: Long, val reason: String) : MachineAction()
    data class RequestFullScreenOcr(val nextPollMs: Long) : MachineAction()
    data class PauseAndAlert(val reason: String) : MachineAction()
}

data class MachineSnapshot(
    val state: WatchState = WatchState.IDLE,
    val skippedAdsCount: Int = 0,
    val currentEpisode: Int? = null,
    val countdownSeconds: Int? = null,
    val statusText: String = "待机"
)

/**
 * Pure Kotlin state machine for both Foreground Watch and Background VirtualDisplay modes.
 */
class DramaWatchStateMachine(
    private val normalPollMs: Long = 1500L,
    private val countdownPollMs: Long = 600L,
    private val stuckTimeoutMs: Long = 35_000L,
    private val maxSwipeRetries: Int = 3,
    private val maxBackRetries: Int = 3,
    private val postSwipeFocusGraceMs: Long = 4500L,
    private val autoStopMs: Long = 0L,
    private val lowBatteryStopPercent: Int = 15
) {
    var state: WatchState = WatchState.IDLE
        private set
    var skippedAdsCount: Int = 0
        private set
    var currentEpisode: Int? = null
        private set
    var lastCountdownSeconds: Int? = null
        private set
    var statusText: String = "待机"
        private set

    private var startedAtMs: Long = -1L
    private var lastSwipeTimeMs: Long = 0L
    private var swipeRetryCount: Int = 0
    private var backRetryCount: Int = 0
    private var staticSinceMs: Long? = null
    private var stuckSwipeCount: Int = 0
    private var consecutiveAdNoCountdownFrames: Int = 0
    private var consecutiveDarkNoDramaFrames: Int = 0
    private var everSawDramaUi: Boolean = false
    private var countdownExpectedZeroMs: Long? = null
    private var lastAdEpisode: Int? = null

    fun start(nowMs: Long) {
        state = WatchState.WATCHING_DRAMA
        startedAtMs = nowMs
        lastSwipeTimeMs = 0L
        swipeRetryCount = 0
        backRetryCount = 0
        staticSinceMs = null
        stuckSwipeCount = 0
        consecutiveAdNoCountdownFrames = 0
        consecutiveDarkNoDramaFrames = 0
        everSawDramaUi = false
        countdownExpectedZeroMs = null
        lastCountdownSeconds = null
        statusText = "看剧中"
    }

    fun stop() {
        state = WatchState.IDLE
        lastCountdownSeconds = null
        statusText = "待机"
    }

    fun snapshot(): MachineSnapshot = MachineSnapshot(
        state = state,
        skippedAdsCount = skippedAdsCount,
        currentEpisode = currentEpisode,
        countdownSeconds = lastCountdownSeconds,
        statusText = statusText
    )

    fun onTick(input: MachineInput): MachineAction {
        if (state == WatchState.IDLE || state == WatchState.PAUSED_ALERT) {
            return MachineAction.None(normalPollMs)
        }

        // Global guard: timed hang limit
        if (autoStopMs > 0L && startedAtMs >= 0L && input.nowMs - startedAtMs >= autoStopMs) {
            state = WatchState.PAUSED_ALERT
            statusText = "定时已到"
            return MachineAction.PauseAndAlert("已达到设定的挂机时长，自动停止")
        }

        // Global guard: low battery
        if (lowBatteryStopPercent > 0 && input.batteryPercent in 1..lowBatteryStopPercent) {
            state = WatchState.PAUSED_ALERT
            statusText = "低电暂停"
            return MachineAction.PauseAndAlert("电量低至 ${input.batteryPercent}%，已自动停止保护手机")
        }

        val obs = input.observation
        obs.episodeNumber?.let { currentEpisode = it }
        if (obs.hasDramaUi) {
            everSawDramaUi = true
        }

        // Focus check (distinguish accidental click-through vs user manual exit)
        val hasBaseline = input.baselineFocus.isNotBlank()
        val focusDeviated = hasBaseline &&
            input.currentFocus.isNotBlank() &&
            !normalizeComponent(input.currentFocus).equals(normalizeComponent(input.baselineFocus), ignoreCase = true)

        if (focusDeviated) {
            val sinceSwipe = if (lastSwipeTimeMs > 0L) input.nowMs - lastSwipeTimeMs else Long.MAX_VALUE
            val likelyClickThrough = input.isBackgroundMode || sinceSwipe <= postSwipeFocusGraceMs
            if (likelyClickThrough) {
                backRetryCount++
                if (backRetryCount <= maxBackRetries) {
                    state = WatchState.RECOVERING_BACK
                    statusText = "返回恢复($backRetryCount)"
                    return MachineAction.PressBack(backRetryCount, 1000L, "检测到误触跳转，尝试返回原小程序")
                } else {
                    state = WatchState.PAUSED_ALERT
                    statusText = "返回失败"
                    return MachineAction.PauseAndAlert("连续 $maxBackRetries 次返回未回到目标小程序，已暂停")
                }
            } else {
                state = WatchState.STANDBY_OUT_OF_APP
                statusText = "已离页暂停"
                return MachineAction.None(normalPollMs)
            }
        }

        // Returning to baseline focus
        if (state == WatchState.STANDBY_OUT_OF_APP) {
            state = WatchState.WATCHING_DRAMA
            staticSinceMs = null
            statusText = "看剧中"
        }

        if (state == WatchState.RECOVERING_BACK) {
            backRetryCount = 0
            if (obs.isAdPresent) {
                state = if (obs.countdownSeconds != null) WatchState.AD_COUNTDOWN else WatchState.AD_READY_TO_SWIPE
            } else {
                state = WatchState.WATCHING_DRAMA
                statusText = "看剧中"
            }
        }

        // Track frame stillness for stuck detection
        if (input.frameStatic && !obs.isAdPresent) {
            if (staticSinceMs == null) staticSinceMs = input.nowMs
        } else {
            staticSinceMs = null
            if (!input.frameStatic) {
                stuckSwipeCount = 0
            }
        }

        // State transitions
        return when (state) {
            WatchState.CHECKING_STUCK -> {
                if (input.fullScreenTerminalDetected) {
                    state = WatchState.PAUSED_ALERT
                    statusText = "已完结/需解锁"
                    MachineAction.PauseAndAlert("检测到剧集完结或付费解锁弹窗，已暂停提醒")
                } else if (stuckSwipeCount < 2) {
                    stuckSwipeCount++
                    lastSwipeTimeMs = input.nowMs
                    staticSinceMs = null
                    state = WatchState.VERIFYING_SWIPE
                    statusText = "卡死兜底滑"
                    MachineAction.SwipeUp(stuckSwipeCount - 1, 1300L, "画面长时间静止，执行兜底上滑")
                } else {
                    state = WatchState.PAUSED_ALERT
                    statusText = "卡死暂停"
                    MachineAction.PauseAndAlert("连续 2 次兜底上滑后画面仍静止，已暂停提醒")
                }
            }

            WatchState.VERIFYING_SWIPE -> {
                val epAdvanced = lastAdEpisode != null && obs.episodeNumber != null && obs.episodeNumber > lastAdEpisode!!
                when {
                    obs.countdownSeconds != null -> {
                        // Back-to-back ad or stayed on countdown ad
                        swipeRetryCount = 0
                        lastCountdownSeconds = obs.countdownSeconds
                        countdownExpectedZeroMs = input.nowMs + (obs.countdownSeconds * 1000L) + 1200L
                        state = WatchState.AD_COUNTDOWN
                        statusText = "倒计时 ${obs.countdownSeconds}s"
                        MachineAction.None(nextPollForCountdown(obs.countdownSeconds))
                    }
                    obs.hasDramaUi || epAdvanced || (!obs.isAdPresent && !input.frameStatic && !obs.isDarkBottomBar) -> {
                        if (obs.hasDramaUi || lastAdEpisode != null || consecutiveAdNoCountdownFrames >= 0) {
                            skippedAdsCount++
                        }
                        swipeRetryCount = 0
                        consecutiveAdNoCountdownFrames = 0
                        consecutiveDarkNoDramaFrames = 0
                        countdownExpectedZeroMs = null
                        lastCountdownSeconds = null
                        state = WatchState.WATCHING_DRAMA
                        statusText = buildDramaStatus()
                        MachineAction.None(normalPollMs)
                    }
                    (obs.isAdPresent || obs.isDarkBottomBar) && swipeRetryCount < maxSwipeRetries -> {
                        swipeRetryCount++
                        lastSwipeTimeMs = input.nowMs
                        statusText = "重试上滑($swipeRetryCount)"
                        MachineAction.SwipeUp(swipeRetryCount, 1200L, "广告页未滑走，提速重试")
                    }
                    else -> {
                        state = WatchState.PAUSED_ALERT
                        statusText = "上滑无效"
                        MachineAction.PauseAndAlert("连续 $maxSwipeRetries 次上滑未离开广告页，已暂停提醒")
                    }
                }
            }

            WatchState.AD_COUNTDOWN -> {
                if (obs.hasDramaUi && obs.countdownSeconds == null && !obs.isReadyToSwipeBanner) {
                    // Drama already resumed
                    skippedAdsCount++
                    countdownExpectedZeroMs = null
                    lastCountdownSeconds = null
                    state = WatchState.WATCHING_DRAMA
                    statusText = buildDramaStatus()
                    MachineAction.None(normalPollMs)
                } else if (obs.isReadyToSwipeBanner) {
                    countdownExpectedZeroMs = null
                    lastCountdownSeconds = null
                    swipeRetryCount = 0
                    lastAdEpisode = currentEpisode
                    lastSwipeTimeMs = input.nowMs
                    state = WatchState.VERIFYING_SWIPE
                    statusText = "上滑过广告"
                    MachineAction.SwipeUp(0, 1200L, "检测到可上滑提示，执行安全上滑")
                } else if (obs.countdownSeconds != null) {
                    lastCountdownSeconds = obs.countdownSeconds
                    val expected = input.nowMs + (obs.countdownSeconds * 1000L) + 1200L
                    countdownExpectedZeroMs = if (countdownExpectedZeroMs == null) expected else minOf(countdownExpectedZeroMs!!, expected)
                    statusText = "倒计时 ${obs.countdownSeconds}s"
                    MachineAction.None(nextPollForCountdown(obs.countdownSeconds))
                } else if (countdownExpectedZeroMs != null && input.nowMs >= countdownExpectedZeroMs!! && !obs.hasDramaUi) {
                    // Countdown naturally disappeared/faded at 0s (even if tiny gray "广告" badge was missed by OCR).
                    // Only skip swiping if positive drama UI (第X集/选集/稍后看) is actually visible!
                    countdownExpectedZeroMs = null
                    lastCountdownSeconds = null
                    swipeRetryCount = 0
                    consecutiveDarkNoDramaFrames = 0
                    lastAdEpisode = currentEpisode
                    lastSwipeTimeMs = input.nowMs
                    state = WatchState.VERIFYING_SWIPE
                    statusText = "上滑过广告"
                    MachineAction.SwipeUp(0, 1200L, "倒计时已归零且未回到正片，执行安全上滑")
                } else {
                    MachineAction.None(countdownPollMs)
                }
            }

            WatchState.AD_READY_TO_SWIPE -> {
                swipeRetryCount = 0
                lastAdEpisode = currentEpisode
                lastSwipeTimeMs = input.nowMs
                state = WatchState.VERIFYING_SWIPE
                statusText = "上滑过广告"
                MachineAction.SwipeUp(0, 1200L, "广告可上滑，执行安全上滑")
            }

            WatchState.WATCHING_DRAMA, WatchState.STANDBY_OUT_OF_APP, WatchState.RECOVERING_BACK,
            WatchState.IDLE, WatchState.PAUSED_ALERT -> {
                when {
                    obs.countdownSeconds != null -> {
                        consecutiveAdNoCountdownFrames = 0
                        lastCountdownSeconds = obs.countdownSeconds
                        countdownExpectedZeroMs = input.nowMs + (obs.countdownSeconds * 1000L) + 1200L
                        state = WatchState.AD_COUNTDOWN
                        statusText = "倒计时 ${obs.countdownSeconds}s"
                        MachineAction.None(nextPollForCountdown(obs.countdownSeconds))
                    }
                    obs.isReadyToSwipeBanner -> {
                        consecutiveAdNoCountdownFrames = 0
                        lastAdEpisode = currentEpisode
                        swipeRetryCount = 0
                        lastSwipeTimeMs = input.nowMs
                        state = WatchState.VERIFYING_SWIPE
                        statusText = "上滑过广告"
                        MachineAction.SwipeUp(0, 1200L, "检测到无数字上滑提示，立即上滑")
                    }
                    (obs.hasAdBadge || obs.hasAdCta) && !obs.hasDramaUi -> {
                        consecutiveAdNoCountdownFrames++
                        consecutiveDarkNoDramaFrames = 0
                        if (consecutiveAdNoCountdownFrames >= 2) {
                            consecutiveAdNoCountdownFrames = 0
                            lastAdEpisode = currentEpisode
                            swipeRetryCount = 0
                            lastSwipeTimeMs = input.nowMs
                            state = WatchState.VERIFYING_SWIPE
                            statusText = "上滑过广告"
                            MachineAction.SwipeUp(0, 1200L, "连续2帧检测到广告卡片且无倒计时，执行上滑")
                        } else {
                            MachineAction.None(countdownPollMs)
                        }
                    }
                    everSawDramaUi && obs.isDarkBottomBar && !obs.hasDramaUi -> {
                        consecutiveDarkNoDramaFrames++
                        consecutiveAdNoCountdownFrames = 0
                        if (consecutiveDarkNoDramaFrames >= 4) {
                            consecutiveDarkNoDramaFrames = 0
                            lastAdEpisode = currentEpisode
                            swipeRetryCount = 0
                            lastSwipeTimeMs = input.nowMs
                            state = WatchState.VERIFYING_SWIPE
                            statusText = "上滑过广告"
                            MachineAction.SwipeUp(0, 1200L, "连续4帧黑底无正片UI疑似广告，执行兜底上滑")
                        } else {
                            MachineAction.None(countdownPollMs)
                        }
                    }
                    staticSinceMs != null && input.nowMs - staticSinceMs!! >= stuckTimeoutMs -> {
                        state = WatchState.CHECKING_STUCK
                        statusText = "排查卡死"
                        MachineAction.RequestFullScreenOcr(300L)
                    }
                    else -> {
                        consecutiveAdNoCountdownFrames = 0
                        consecutiveDarkNoDramaFrames = 0
                        statusText = buildDramaStatus()
                        MachineAction.None(normalPollMs)
                    }
                }
            }
        }
    }

    private fun nextPollForCountdown(seconds: Int): Long = if (seconds <= 3) countdownPollMs else normalPollMs

    private fun buildDramaStatus(): String {
        val ep = currentEpisode
        return if (ep != null) "第${ep}集 · 过${skippedAdsCount}" else "看剧中 · 过${skippedAdsCount}"
    }

    private fun normalizeComponent(raw: String): String {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash <= 0 || slash >= s.length - 1) return s
        val pkg = s.substring(0, slash)
        val cls = s.substring(slash + 1)
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else s
    }
}
