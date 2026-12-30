package com.autorefresh.drama.device

data class MiniProgramTaskInfo(
    val taskId: Int,
    val displayId: Int,
    val component: String,
    val label: String,
    val processName: String,
    val pid: Int
) {
    /** Strictly true only for isolated Mini Program processes (:appbrandX), never main WeChat process. */
    val isIsolatedAppBrandProcess: Boolean
        get() = processName.startsWith("com.tencent.mm:appbrand") && pid > 0
}

object MiniProgramMatcher {

    /**
     * Finds the exact isolated Mini Program task matching any target label (e.g. "绿泡泡短剧").
     * Strictly rejects main WeChat process (`com.tencent.mm`) so chats/calls are never touched.
     */
    fun matchTargetMiniProgram(
        tasks: List<MiniProgramTaskInfo>,
        targetNames: List<String>
    ): MiniProgramTaskInfo? {
        val cleaned = targetNames.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null

        val isolated = tasks.filter { it.isIsolatedAppBrandProcess }
        // Exact label match first
        for (name in cleaned) {
            isolated.firstOrNull { it.label.equals(name, ignoreCase = true) }?.let { return it }
        }
        // Contains match fallback
        for (name in cleaned) {
            isolated.firstOrNull { it.label.contains(name, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    /** Returns the active isolated Mini Program currently visible on the given display. */
    fun findActiveMiniProgramOnDisplay(
        tasks: List<MiniProgramTaskInfo>,
        displayId: Int
    ): MiniProgramTaskInfo? {
        return tasks.firstOrNull { it.isIsolatedAppBrandProcess && it.displayId == displayId }
    }
}
