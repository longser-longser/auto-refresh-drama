package com.autorefresh.drama.vision

data class OcrLine(
    val text: String,
    val centerYRatio: Float
)

data class AdParserConfig(
    val dramaKeywords: List<String> = listOf("选集", "稍后看", "热度", "可能使用AI技术生成", "AI技术生成", "有好剧提醒我"),
    val adBadgeKeywords: List<String> = listOf("广告"),
    val adCtaKeywords: List<String> = listOf(
        "打开游戏", "查看详情", "立即下载", "进入小程序", "立即体验", "去看看", "了解详情", "打开应用", "点击下载",
        "立即玩", "去玩", "免费玩", "试玩", "立即进入", "点击查看", "立即领取", "下载", "预约"
    ),
    val terminalKeywords: List<String> = listOf(
        "已看完全集", "全集已看完", "解锁下一集", "付费解锁", "开通会员",
        "立即充值", "看视频解锁", "购买全集", "已更新至最新", "解锁本集"
    ),
    val darkBarLumaThreshold: Float = 60f
)

data class FrameObservation(
    val hasDramaUi: Boolean = false,
    val episodeNumber: Int? = null,
    val countdownSeconds: Int? = null,
    val isReadyToSwipeBanner: Boolean = false,
    val hasAdBadge: Boolean = false,
    val hasAdCta: Boolean = false,
    val isDarkBottomBar: Boolean = false,
    val isTerminalPopup: Boolean = false,
    val matchedSummary: String = "",
    val rawBottomTexts: List<String> = emptyList()
) {
    val isAdPresent: Boolean
        get() = countdownSeconds != null || isReadyToSwipeBanner || hasAdBadge || hasAdCta
}

/**
 * Pure Kotlin OCR parser calibrated from real short-drama screenshots:
 * - Normal drama bottom UI (y in [0.80, 0.995]): "第94集 · 选集 >", "稍后看", "热度"
 * - Ad metadata card (y in [0.74, 0.93]): "广告", "打开游戏" on dark bar
 * - Ad countdown banner (y in [0.78, 0.995]): "3秒后可上滑看短剧 ↑" -> "上滑看短剧 ↑"
 * Wider banner Y zone accommodates 3-button navigation bars and varied aspect ratios
 * while still ignoring main video subtitles (y < 0.72).
 */
object AdTextParser {

    private val EPISODE_REGEX = Regex("""第\s*(\d{1,4})\s*集""")
    private val COUNTDOWN_REGEX_1 = Regex("""(\d{1,2})\s*[秒sS]\s*(?:后)?.*(?:上滑|向上滑|滑动|看短剧|看剧|继续|下一集|跳过|观看)""")
    private val COUNTDOWN_REGEX_2 = Regex("""(\d{1,2})\s*[秒sS]\s*后(?:可)?""")
    private val COUNTDOWN_REGEX_3 = Regex("""(?:倒计时|还剩|剩余)\s*(\d{1,2})\s*[秒sS]?""")
    private val READY_SWIPE_REGEX = Regex("""(?:可上滑|上滑|向上滑|滑动)\s*(?:看短剧|看剧|继续|下一集|跳过|观看|看下一集)""")
    private val HAS_SECONDS_REGEX = Regex("""\d{1,2}\s*[秒sS]""")

    fun parseBottomRoi(
        lines: List<OcrLine>,
        bottomBarLuma: Float = 0f,
        config: AdParserConfig = AdParserConfig()
    ): FrameObservation {
        var hasDramaUi = false
        var episodeNumber: Int? = null
        var countdownSeconds: Int? = null
        var isReadyToSwipeBanner = false
        var hasAdBadge = false
        var hasAdCta = false
        val summary = mutableListOf<String>()
        val rawBottom = mutableListOf<String>()

        val isDarkBottom = bottomBarLuma <= config.darkBarLumaThreshold

        for (line in lines) {
            val txt = line.text.trim()
            if (txt.isEmpty()) continue
            val y = line.centerYRatio

            // Ignore main video subtitles completely (outside bottom UI region)
            if (y < 0.72f) continue

            if (rawBottom.size < 6) {
                rawBottom.add("${txt.take(28)}@${"%.2f".format(y)}")
            }

            // 1. Positive Drama UI check (lowered to y >= 0.72f for tall 1080x2460 screens)
            if (y >= 0.72f) {
                EPISODE_REGEX.find(txt)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { ep ->
                    episodeNumber = ep
                    hasDramaUi = true
                    summary.add("ep=$ep")
                }
                if (config.dramaKeywords.any { kw -> kw.isNotBlank() && txt.contains(kw, ignoreCase = true) }) {
                    hasDramaUi = true
                    summary.add("dramaUi")
                }
            }

            // 2. Ad countdown & ready-to-swipe banner check (widened to y in [0.78, 0.995])
            if (y >= 0.78f) {
                val cdMatch = COUNTDOWN_REGEX_1.find(txt)
                    ?: COUNTDOWN_REGEX_2.find(txt)
                    ?: COUNTDOWN_REGEX_3.find(txt)
                if (cdMatch != null) {
                    val secs = cdMatch.groupValues[1].toIntOrNull()
                    if (secs != null && secs in 0..120) {
                        if (secs == 0) {
                            isReadyToSwipeBanner = true
                            summary.add("cd=0->ready")
                        } else {
                            countdownSeconds = if (countdownSeconds == null) secs else minOf(countdownSeconds, secs)
                            summary.add("cd=${secs}s")
                        }
                    }
                } else if ((READY_SWIPE_REGEX.containsMatchIn(txt) || txt.contains("可上滑")) && !HAS_SECONDS_REGEX.containsMatchIn(txt)) {
                    isReadyToSwipeBanner = true
                    summary.add("readyBanner")
                }
            }

            // 3. Ad metadata card check (y in [0.74, 0.94], dark bottom bar)
            if (y in 0.74f..0.94f && isDarkBottom) {
                if (txt.length <= 18 && config.adBadgeKeywords.any { kw -> kw.isNotBlank() && txt.contains(kw, ignoreCase = true) }) {
                    hasAdBadge = true
                }
                if (config.adCtaKeywords.any { kw -> kw.isNotBlank() && txt.contains(kw, ignoreCase = true) }) {
                    hasAdCta = true
                }
            }
        }

        // Strict conflict rule: if normal drama UI is clearly visible and there is NO countdown banner,
        // suppress spurious ad badge/CTA matches from drama titles/descriptions.
        val finalAdBadge = if (hasDramaUi && countdownSeconds == null && !isReadyToSwipeBanner) false else hasAdBadge
        val finalAdCta = if (hasDramaUi && countdownSeconds == null && !isReadyToSwipeBanner) false else hasAdCta
        if (finalAdBadge) summary.add("adBadge")
        if (finalAdCta) summary.add("adCta")

        return FrameObservation(
            hasDramaUi = hasDramaUi,
            episodeNumber = episodeNumber,
            countdownSeconds = countdownSeconds,
            isReadyToSwipeBanner = isReadyToSwipeBanner,
            hasAdBadge = finalAdBadge,
            hasAdCta = finalAdCta,
            isDarkBottomBar = isDarkBottom,
            isTerminalPopup = false,
            matchedSummary = summary.distinct().joinToString(", "),
            rawBottomTexts = rawBottom
        )
    }

    fun parseTerminalPopup(
        fullScreenLines: List<OcrLine>,
        config: AdParserConfig = AdParserConfig()
    ): Boolean {
        return fullScreenLines.any { line ->
            val txt = line.text.trim()
            txt.isNotEmpty() && config.terminalKeywords.any { kw ->
                kw.isNotBlank() && txt.contains(kw, ignoreCase = true)
            }
        }
    }
}
