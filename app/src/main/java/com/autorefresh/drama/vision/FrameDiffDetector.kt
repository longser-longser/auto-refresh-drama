package com.autorefresh.drama.vision

import kotlin.math.abs

/**
 * Pure Kotlin frame difference detector using Mean Absolute Difference (MAD) on grayscale luma samples.
 * Supports optional boolean mask (true = excluded, e.g. floating pill area).
 */
object FrameDiffDetector {

    fun computeMad(
        previousLuma: IntArray,
        currentLuma: IntArray,
        excludeMask: BooleanArray? = null
    ): Float {
        if (previousLuma.isEmpty() || previousLuma.size != currentLuma.size) return 255f
        var sum = 0L
        var count = 0
        for (i in previousLuma.indices) {
            if (excludeMask != null && i < excludeMask.size && excludeMask[i]) continue
            sum += abs(currentLuma[i] - previousLuma[i])
            count++
        }
        return if (count == 0) 0f else sum.toFloat() / count.toFloat()
    }

    fun isFrameStatic(mad: Float, threshold: Float = 2.8f): Boolean = mad < threshold
}
