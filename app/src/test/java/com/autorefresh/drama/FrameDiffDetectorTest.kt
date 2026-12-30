package com.autorefresh.drama

import com.autorefresh.drama.vision.FrameDiffDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameDiffDetectorTest {

    @Test
    fun detectsStaticAndMovingFramesAndRespectsExclusionMask() {
        val a = intArrayOf(10, 10, 10, 10)
        val b = intArrayOf(10, 10, 10, 200)
        val mask = booleanArrayOf(false, false, false, true)

        assertTrue(FrameDiffDetector.isFrameStatic(FrameDiffDetector.computeMad(a, a)))
        assertFalse(FrameDiffDetector.isFrameStatic(FrameDiffDetector.computeMad(a, b)))
        // When the changing pixel (floating pill area) is masked out, MAD is 0 -> static
        assertEquals(0f, FrameDiffDetector.computeMad(a, b, mask), 0.001f)
    }
}
