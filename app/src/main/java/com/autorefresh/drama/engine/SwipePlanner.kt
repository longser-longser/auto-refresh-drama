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
 * Generates humanized upward swipe trajectories strictly inside the safe video area:
 * - Start y in [0.68..0.74] (clear of bottom ad card y>=0.78, CTA buttons, and Xiaomi gesture pill)
 * - End y in [0.15..0.26] (clear of top Mini Program Home/PiP/capsule bar y<=0.11)
 * - Snappier fling speeds so WeChat Mini Program vertical Swiper reliably crosses fling threshold.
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

        val x1Ratio = 0.45f + random.nextFloat() * 0.11f // [0.45, 0.56]
        val x2Ratio = (x1Ratio + (random.nextFloat() - 0.5f) * 0.05f).coerceIn(0.42f, 0.58f)

        val (y1Ratio, y2Ratio, durationMs) = when {
            retryAttempt <= 0 -> Triple(
                0.69f + random.nextFloat() * 0.04f, // [0.69, 0.73]
                0.20f + random.nextFloat() * 0.06f, // [0.20, 0.26]
                250 + random.nextInt(81)            // [250, 330] ms snappy fling
            )
            retryAttempt == 1 -> Triple(
                0.70f + random.nextFloat() * 0.04f, // [0.70, 0.74]
                0.17f + random.nextFloat() * 0.05f, // [0.17, 0.22]
                190 + random.nextInt(51)            // [190, 240] ms faster fling
            )
            else -> Triple(
                0.71f + random.nextFloat() * 0.03f, // [0.71, 0.74]
                0.15f + random.nextFloat() * 0.04f, // [0.15, 0.19]
                160 + random.nextInt(51)            // [160, 210] ms longest/fastest fling
            )
        }

        val y1 = (h * y1Ratio).toInt().coerceAtMost((h * 0.75f).toInt())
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
