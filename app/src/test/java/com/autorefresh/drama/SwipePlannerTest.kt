package com.autorefresh.drama

import com.autorefresh.drama.engine.SwipePlanner
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SwipePlannerTest {

    @Test
    fun staysStrictlyInsideSafeZonesAcrossEscalatingRetries() {
        val rng = Random(42)
        for ((w, h) in listOf(1080 to 2460, 1220 to 2712, 720 to 1600)) {
            repeat(200) {
                val a0 = SwipePlanner.planSwipe(w, h, 0, rng)
                assertTrue("a0 y1=${a0.y1} too low for h=$h", a0.y1 <= (h * 0.75f).toInt())
                assertTrue("a0 y2=${a0.y2} too high for h=$h", a0.y2 >= (h * 0.14f).toInt())
                assertTrue("a0 x1 safe", a0.x1 in (w * 0.40f).toInt()..(w * 0.60f).toInt())
                assertTrue("a0 upward", a0.y1 > a0.y2)

                val a1 = SwipePlanner.planSwipe(w, h, 1, rng)
                assertTrue("a1 y1=${a1.y1} out of strip for h=$h", a1.y1 in (h * 0.77f).toInt()..(h * 0.82f).toInt())
                assertTrue("a1 x1=${a1.x1} too close to speaker icon", a1.x1 >= (w * 0.45f).toInt())
                assertTrue("a1 upward", a1.y1 > a1.y2)

                val a2 = SwipePlanner.planSwipe(w, h, 2, rng)
                assertTrue("a2 y1=${a2.y1} out of banner for h=$h", a2.y1 in (h * 0.93f).toInt()..(h * 0.965f).toInt())
                assertTrue("a2 upward", a2.y1 > a2.y2)

                val a3 = SwipePlanner.planSwipe(w, h, 3, rng)
                assertTrue("a3 y1=${a3.y1} too low for h=$h", a3.y1 <= (h * 0.68f).toInt())
                assertTrue("a3 y2=${a3.y2} too high for h=$h", a3.y2 >= (h * 0.14f).toInt())
                assertTrue("a3 upward", a3.y1 > a3.y2)
            }
        }
    }
}
