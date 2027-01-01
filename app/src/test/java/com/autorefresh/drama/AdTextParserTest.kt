package com.autorefresh.drama

import com.autorefresh.drama.vision.AdTextParser
import com.autorefresh.drama.vision.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdTextParserTest {

    @Test
    fun parsesRealAdScreenshotCorrectly() {
        val lines = listOf(
            OcrLine("开局带把枪", 0.855f),
            OcrLine("广告 ⌄", 0.855f),
            OcrLine("打开游戏", 0.87f),
            OcrLine("一人一枪守全城", 0.885f),
            OcrLine("3秒后可上滑看短剧 ↑", 0.945f)
        )
        val obs = AdTextParser.parseBottomRoi(lines, bottomBarLuma = 12f)
        assertEquals(3, obs.countdownSeconds)
        assertTrue(obs.hasAdBadge)
        assertTrue(obs.hasAdCta)
        assertFalse(obs.isReadyToSwipeBanner)
        assertFalse(obs.hasDramaUi)
        assertTrue(obs.isAdPresent)
    }

    @Test
    fun parsesRealNormalEpisodeScreenshotCorrectly() {
        val lines = listOf(
            OcrLine("跪在午门外", 0.56f), // main video subtitle - must be ignored
            OcrLine("6343.4万热度 | 可能使用AI技术生成", 0.88f),
            OcrLine("稍后看", 0.88f),
            OcrLine("十年藏锋，一朝天下", 0.92f),
            OcrLine("第94集·选集>", 0.955f)
        )
        val obs = AdTextParser.parseBottomRoi(lines, bottomBarLuma = 18f)
        assertTrue(obs.hasDramaUi)
        assertEquals(94, obs.episodeNumber)
        assertNull(obs.countdownSeconds)
        assertFalse(obs.isReadyToSwipeBanner)
        assertFalse(obs.hasAdBadge)
        assertFalse(obs.hasAdCta)
        assertFalse(obs.isAdPresent)
    }

    @Test
    fun parsesZeroSecondOrNoNumberReadyBanner() {
        val ready = AdTextParser.parseBottomRoi(
            listOf(OcrLine("上滑看短剧 ↑", 0.945f)),
            bottomBarLuma = 10f
        )
        assertTrue(ready.isReadyToSwipeBanner)
        assertNull(ready.countdownSeconds)

        val zero = AdTextParser.parseBottomRoi(
            listOf(OcrLine("0秒后可上滑看短剧 ↑", 0.945f)),
            bottomBarLuma = 10f
        )
        assertTrue(zero.isReadyToSwipeBanner)
    }

    @Test
    fun ignoresMainVideoSubtitlesContainingAdOrSeconds() {
        val lines = listOf(
            OcrLine("3秒后可上滑看短剧", 0.45f),
            OcrLine("这个广告做得不错", 0.62f),
            OcrLine("第12集 · 选集>", 0.95f)
        )
        val obs = AdTextParser.parseBottomRoi(lines, bottomBarLuma = 20f)
        assertTrue(obs.hasDramaUi)
        assertEquals(12, obs.episodeNumber)
        assertNull(obs.countdownSeconds)
        assertFalse(obs.isAdPresent)
    }

    @Test
    fun detectsTerminalPaywallPopupOnFullScreen() {
        assertTrue(AdTextParser.parseTerminalPopup(listOf(OcrLine("付费解锁下一集", 0.50f))))
        assertTrue(AdTextParser.parseTerminalPopup(listOf(OcrLine("已看完全集", 0.48f))))
        assertFalse(AdTextParser.parseTerminalPopup(listOf(OcrLine("正在加载下一集", 0.50f))))
    }

    @Test
    fun parsesWiderBannerZoneAndExpandedCtaAndCountdownPhrasing() {
        val obs = AdTextParser.parseBottomRoi(
            listOf(
                OcrLine("立即玩", 0.82f),
                OcrLine("3秒后", 0.81f)
            ),
            bottomBarLuma = 20f
        )
        assertEquals(3, obs.countdownSeconds)
        assertTrue(obs.hasAdCta)
        assertTrue(obs.isDarkBottomBar)

        val ready = AdTextParser.parseBottomRoi(
            listOf(OcrLine("上滑观看", 0.83f)),
            bottomBarLuma = 15f
        )
        assertTrue(ready.isReadyToSwipeBanner)
    }

    @Test
    fun parsesTallScreenDramaUiAt073To080WithoutFalseAd() {
        val drama = AdTextParser.parseBottomRoi(
            listOf(
                OcrLine("309.3万热度", 0.74f),
                OcrLine("第9集·选集>", 0.798f),
                OcrLine("广告", 0.78f)
            ),
            bottomBarLuma = 36f
        )
        assertTrue(drama.hasDramaUi)
        assertEquals(9, drama.episodeNumber)
        assertFalse(drama.hasAdBadge)
        assertFalse(drama.isAdPresent)
        assertFalse(drama.matchedSummary.contains("adBadge"))

        val browse = AdTextParser.parseBottomRoi(
            listOf(
                OcrLine("稍后看", 0.73f),
                OcrLine("有好剧提醒我>", 0.90f)
            ),
            bottomBarLuma = 18f
        )
        assertTrue(browse.hasDramaUi)
        assertFalse(browse.isAdPresent)
    }
}
