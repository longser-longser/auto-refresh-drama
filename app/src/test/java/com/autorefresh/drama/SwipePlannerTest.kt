package com.autorefresh.drama

import com.autorefresh.drama.engine.SwipePlanner
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SwipePlannerTest {

    @Test
    fun staysStrictlyInsideSafeZoneForMainAndVirtualScreens() {
        val rng = Random(42)
        for ((w, h) in listOf(1220 to 2712, 720 to 1600)) {
            for (attempt in 0..2) {
                repeat(350) {
                    val t = SwipePlanner.planSwipe(w, h, attempt, rng)
                    assertTrue("y1=${t.y1} too low for h=$h", t.y1 <= (h * 0.75f).toInt())
                    assertTrue("y2=${t.y2} too high for h=$h", t.y2 >= (h * 0.14f).toInt())
                    assertTrue("swipe must go upward", t.y1 > t.y2)
                    assertTrue("x1 safe", t.x1 in (w * 0.40f).toInt()..(w * 0.60f).toInt())
                    assertTrue("x2 safe", t.x2 in (w * 0.40f).toInt()..(w * 0.60f).toInt())
                }
            }
        }
    }
}
