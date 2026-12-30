package com.autorefresh.drama

import com.autorefresh.drama.engine.DramaWatchStateMachine
import com.autorefresh.drama.engine.MachineAction
import com.autorefresh.drama.engine.MachineInput
import com.autorefresh.drama.engine.WatchState
import com.autorefresh.drama.vision.FrameObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DramaWatchStateMachineTest {

    private val base = "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01"

    @Test
    fun normalPlaybackNeverSwipes() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)
        val obs = FrameObservation(hasDramaUi = true, episodeNumber = 94)
        val act = sm.onTick(MachineInput(1500L, obs, base, base, frameStatic = false))
        assertTrue(act is MachineAction.None)
        assertEquals(WatchState.WATCHING_DRAMA, sm.state)
        assertEquals(94, sm.currentEpisode)
    }

    @Test
    fun adCountdownWaitsThenSwipesAndVerifiesSuccess() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)

        // Ad appears with 3s countdown
        val a1 = sm.onTick(
            MachineInput(1000L, FrameObservation(countdownSeconds = 3, hasAdBadge = true), base, base, frameStatic = false)
        )
        assertTrue(a1 is MachineAction.None)
        assertEquals(WatchState.AD_COUNTDOWN, sm.state)

        // Ready banner appears -> SwipeUp
        val a2 = sm.onTick(
            MachineInput(4200L, FrameObservation(isReadyToSwipeBanner = true, hasAdBadge = true), base, base, frameStatic = false)
        )
        assertTrue(a2 is MachineAction.SwipeUp)
        assertEquals(WatchState.VERIFYING_SWIPE, sm.state)

        // Episode 95 appears -> verified success
        val a3 = sm.onTick(
            MachineInput(5500L, FrameObservation(hasDramaUi = true, episodeNumber = 95), base, base, frameStatic = false)
        )
        assertTrue(a3 is MachineAction.None)
        assertEquals(WatchState.WATCHING_DRAMA, sm.state)
        assertEquals(1, sm.skippedAdsCount)
    }

    @Test
    fun countdownDisappearingTriggersFallbackSwipe() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)
        sm.onTick(MachineInput(1000L, FrameObservation(countdownSeconds = 2, hasAdBadge = true), base, base, frameStatic = false))
        // After 2 + 1.2s = 3.2s, countdown vanished but ad card still present
        val act = sm.onTick(MachineInput(4500L, FrameObservation(hasAdBadge = true), base, base, frameStatic = false))
        assertTrue(act is MachineAction.SwipeUp)
    }

    @Test
    fun postSwipeClickThroughSendsBackInsteadOfStandby() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)
        sm.onTick(MachineInput(1000L, FrameObservation(isReadyToSwipeBanner = true, hasAdBadge = true), base, base, frameStatic = false))
        // 2s after swipe focus jumped to another mini-game AppBrandUI02
        val act = sm.onTick(
            MachineInput(3000L, FrameObservation(), "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI02", base, frameStatic = false)
        )
        assertTrue(act is MachineAction.PressBack)
        assertEquals(WatchState.RECOVERING_BACK, sm.state)
    }

    @Test
    fun manualExitDuringNormalDramaEntersStandby() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)
        val act = sm.onTick(
            MachineInput(10_000L, FrameObservation(), "com.tencent.mm/.ui.LauncherUI", base, frameStatic = false)
        )
        assertTrue(act is MachineAction.None)
        assertEquals(WatchState.STANDBY_OUT_OF_APP, sm.state)
    }

    @Test
    fun stuckScreenTriggersFullOcrThenPauseOnPaywall() {
        val sm = DramaWatchStateMachine(stuckTimeoutMs = 35_000L)
        sm.start(0L)
        sm.onTick(MachineInput(1000L, FrameObservation(hasDramaUi = true), base, base, frameStatic = true))
        val req = sm.onTick(MachineInput(37_000L, FrameObservation(hasDramaUi = true), base, base, frameStatic = true))
        assertTrue(req is MachineAction.RequestFullScreenOcr)
        assertEquals(WatchState.CHECKING_STUCK, sm.state)

        val pause = sm.onTick(
            MachineInput(37_500L, FrameObservation(), base, base, frameStatic = true, fullScreenTerminalDetected = true)
        )
        assertTrue(pause is MachineAction.PauseAndAlert)
        assertEquals(WatchState.PAUSED_ALERT, sm.state)
    }

    @Test
    fun lowBatteryAndTimerTriggerPause() {
        val sm = DramaWatchStateMachine(autoStopMs = 60_000L, lowBatteryStopPercent = 15)
        sm.start(0L)
        val low = sm.onTick(MachineInput(1000L, FrameObservation(hasDramaUi = true), base, base, frameStatic = false, batteryPercent = 12))
        assertTrue(low is MachineAction.PauseAndAlert)

        val sm2 = DramaWatchStateMachine(autoStopMs = 60_000L, lowBatteryStopPercent = 15)
        sm2.start(0L)
        val timed = sm2.onTick(MachineInput(61_000L, FrameObservation(hasDramaUi = true), base, base, frameStatic = false, batteryPercent = 80))
        assertTrue(timed is MachineAction.PauseAndAlert)
    }

    @Test
    fun countdownVanishingWithoutAdBadgeOrDramaUiStillSwipesUp() {
        val sm = DramaWatchStateMachine()
        sm.start(0L)
        // Countdown seen at t=1000ms (2s remaining -> expected zero at 4200ms)
        sm.onTick(MachineInput(1000L, FrameObservation(countdownSeconds = 2, hasAdBadge = false, isDarkBottomBar = true), base, base, frameStatic = false))
        // At t=4600ms countdown text faded out AND OCR missed tiny gray "广告" badge, ad video is still moving (frameStatic=false).
        // MUST swipe up instead of falsely returning to WATCHING_DRAMA!
        val act = sm.onTick(MachineInput(4600L, FrameObservation(hasDramaUi = false, isDarkBottomBar = true), base, base, frameStatic = false))
        assertTrue("Expected SwipeUp after countdown elapsed without positive drama UI, got $act", act is MachineAction.SwipeUp)
        assertEquals(WatchState.VERIFYING_SWIPE, sm.state)
    }
}
