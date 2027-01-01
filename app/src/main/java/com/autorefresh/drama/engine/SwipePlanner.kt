package com.autorefresh.drama.engine

import kotlin.random.Random

data class SwipeTrajectory(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val durationMs: Int
)

/**
 * Generates humanized upward swipe trajectories with multi-zone escalation across retries:
 * - attempt 0: Safe video zone (y: 0.69..0.73 -> 0.20..0.25)
 * - attempt 1: Black strip below video, above ad CTA card (y: 0.78..0.81 -> 0.18..0.23, x >= 0.48)
 * - attempt 2: Bottom "可上滑看短剧 ↑" banner, strictly below CTA card (0.835..0.915)
 *              and above Xiaomi gesture pill (>= 0.98) (y: 0.935..0.955 -> 0.26..0.32)
 * - attempt 3+: Left-mid alternate brisk fling (y: 0.62..0.66 -> 0.16..0.20)
 */
object SwipePlanner {

    fun planSwipe(
        width: Int,
        height: Int,
        retryAttempt: Int = 0,
        random: Random = Random.Default
    ): SwipeTrajectory {
        val w = width.coerceAtLeast(360)
        val h = height.coerceAtLeast(640)

        val x1Ratio: Float
        val x2Ratio: Float
        val y1Ratio: Float
        val y2Ratio: Float
        val durationMs: Int

        when {
            retryAttempt <= 0 -> {
                x1Ratio = 0.46f + random.nextFloat() * 0.10f // [0.46, 0.56]
                x2Ratio = (x1Ratio + (random.nextFloat() - 0.5f) * 0.05f).coerceIn(0.42f, 0.58f)
                y1Ratio = 0.69f + random.nextFloat() * 0.04f // [0.69, 0.73]
                y2Ratio = 0.20f + random.nextFloat() * 0.05f // [0.20, 0.25]
                durationMs = 340 + random.nextInt(81)        // [340, 420] ms
            }
            retryAttempt == 1 -> {
                x1Ratio = 0.48f + random.nextFloat() * 0.12f // [0.48, 0.60] clear of left speaker icon
                x2Ratio = (x1Ratio + (random.nextFloat() - 0.5f) * 0.05f).coerceIn(0.45f, 0.62f)
                y1Ratio = 0.78f + random.nextFloat() * 0.03f // [0.78, 0.81] above CTA card
                y2Ratio = 0.18f + random.nextFloat() * 0.05f // [0.18, 0.23]
                durationMs = 480 + random.nextInt(81)        // [480, 560] ms
            }
            retryAttempt == 2 -> {
                x1Ratio = 0.44f + random.nextFloat() * 0.12f // [0.44, 0.56]
                x2Ratio = (x1Ratio + (random.nextFloat() - 0.5f) * 0.04f).coerceIn(0.42f, 0.58f)
                y1Ratio = 0.935f + random.nextFloat() * 0.02f // [0.935, 0.955] bottom ready banner
                y2Ratio = 0.26f + random.nextFloat() * 0.06f  // [0.26, 0.32]
                durationMs = 380 + random.nextInt(81)         // [380, 460] ms
            }
            else -> {
                x1Ratio = 0.30f + random.nextFloat() * 0.10f // [0.30, 0.40] left-mid alternate
                x2Ratio = (x1Ratio + (random.nextFloat() - 0.5f) * 0.04f).coerceIn(0.28f, 0.42f)
                y1Ratio = 0.62f + random.nextFloat() * 0.04f // [0.62, 0.66]
                y2Ratio = 0.16f + random.nextFloat() * 0.04f // [0.16, 0.20]
                durationMs = 240 + random.nextInt(61)        // [240, 300] ms
            }
        }

        val y1 = (h * y1Ratio).toInt().coerceAtMost((h * 0.96f).toInt())
        val y2 = (h * y2Ratio).toInt().coerceAtLeast((h * 0.14f).toInt())
        return SwipeTrajectory(
            x1 = (w * x1Ratio).toInt(),
            y1 = y1,
            x2 = (w * x2Ratio).toInt(),
            y2 = y2,
            durationMs = durationMs
        )
    }
}
