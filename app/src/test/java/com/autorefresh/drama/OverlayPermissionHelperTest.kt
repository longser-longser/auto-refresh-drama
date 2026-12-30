package com.autorefresh.drama

import com.autorefresh.drama.device.OverlayIntentKind
import com.autorefresh.drama.device.OverlayPermissionHelper
import com.autorefresh.drama.device.RomType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPermissionHelperTest {

    @Test
    fun miuiHyperOsUsesAppPermEditorThenAppDetails() {
        val plan = OverlayPermissionHelper.buildDirectOverlayPlan(RomType.MIUI_HYPEROS, 34)
        assertEquals(
            listOf(OverlayIntentKind.MIUI_APP_PERM_EDITOR, OverlayIntentKind.APP_DETAILS),
            plan
        )
    }

    @Test
    fun android11PlusNonMiuiUsesAppDetailsWithoutFullOverlayList() {
        val roms = listOf(
            RomType.COLOROS_OPLUS,
            RomType.ORIGINOS_VIVO,
            RomType.HARMONY_EMUI_MAGIC,
            RomType.ONEUI_SAMSUNG,
            RomType.AOSP_OTHER
        )
        for (rom in roms) {
            val plan = OverlayPermissionHelper.buildDirectOverlayPlan(rom, 34)
            assertEquals(listOf(OverlayIntentKind.APP_DETAILS), plan)
            assertFalse(plan.contains(OverlayIntentKind.OVERLAY_LIST))
            assertFalse(plan.contains(OverlayIntentKind.OVERLAY_LIST_WITH_PACKAGE))
        }
    }

    @Test
    fun android10AndBelowUsesPackageOverlayIntentThenAppDetails() {
        val plan = OverlayPermissionHelper.buildDirectOverlayPlan(RomType.AOSP_OTHER, 29)
        assertEquals(
            listOf(OverlayIntentKind.OVERLAY_LIST_WITH_PACKAGE, OverlayIntentKind.APP_DETAILS),
            plan
        )
    }

    @Test
    fun guidanceMessageCoversAllRomsAndShizukuTip() {
        for (rom in RomType.values()) {
            val msg = OverlayPermissionHelper.buildGuidanceMessage(
                romType = rom,
                shizukuRunning = false,
                hasShizukuPermission = false
            )
            assertTrue(msg.isNotBlank())
            assertFalse(msg.contains("授权 Shizuku"))
        }

        val withTip = OverlayPermissionHelper.buildGuidanceMessage(
            romType = RomType.MIUI_HYPEROS,
            shizukuRunning = true,
            hasShizukuPermission = false
        )
        assertTrue(withTip.contains("授权 Shizuku"))
    }
}
