package com.autorefresh.drama

import com.autorefresh.drama.device.MiniProgramMatcher
import com.autorefresh.drama.device.MiniProgramTaskInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniProgramMatcherTest {

    @Test
    fun matchesTargetMiniProgramAndNeverMatchesMainWeChatProcess() {
        val tasks = listOf(
            MiniProgramTaskInfo(101, 0, "com.tencent.mm/.ui.LauncherUI", "微信", "com.tencent.mm", 1000),
            MiniProgramTaskInfo(102, 0, "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI00", "绿泡泡短剧", "com.tencent.mm:appbrand0", 2048),
            MiniProgramTaskInfo(103, 0, "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01", "其他小程序", "com.tencent.mm:appbrand1", 3096)
        )
        val matched = MiniProgramMatcher.matchTargetMiniProgram(tasks, listOf("绿泡泡短剧"))
        assertEquals(102, matched?.taskId)
        assertEquals(2048, matched?.pid)

        assertNull(MiniProgramMatcher.matchTargetMiniProgram(tasks, listOf("微信")))
    }
}
