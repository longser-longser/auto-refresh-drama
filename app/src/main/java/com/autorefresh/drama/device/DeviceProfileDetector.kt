package com.autorefresh.drama.device

import android.os.Build

enum class RomType(val displayName: String) {
    MIUI_HYPEROS("小米 / 红米 (MIUI / HyperOS)"),
    COLOROS_OPLUS("OPPO / 一加 / 真我 (ColorOS)"),
    ORIGINOS_VIVO("vivo / iQOO (OriginOS)"),
    HARMONY_EMUI_MAGIC("华为 / 荣耀 (HarmonyOS / MagicOS)"),
    ONEUI_SAMSUNG("三星 (One UI)"),
    AOSP_OTHER("原生 / 其他 Android")
}

data class DeviceProfile(
    val brand: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val androidSdkInt: Int,
    val romType: RomType,
    val romVersion: String
)

object DeviceProfileDetector {

    fun detectFromFields(
        brand: String,
        manufacturer: String,
        model: String,
        androidVersion: String,
        androidSdkInt: Int,
        properties: Map<String, String>
    ): DeviceProfile {
        val brandLower = brand.lowercase()
        val mfgLower = manufacturer.lowercase()

        val hyperOsVer = properties["ro.mi.os.version.name"].orEmpty()
        val miuiVer = properties["ro.miui.ui.version.name"].orEmpty()
        val oplusVer = properties["ro.build.version.oplusrom"].orEmpty()
        val oppoVer = properties["ro.build.version.opporom"].orEmpty()
        val vivoVer = properties["ro.vivo.os.version"].orEmpty()
        val harmonyVer = properties["hw_sc.build.platform.version"].orEmpty()
        val emuiVer = properties["ro.build.version.emui"].orEmpty()
        val magicVer = properties["ro.build.version.magic"].orEmpty()
        val oneUiVer = properties["ro.build.version.oneui"].orEmpty()

        val (romType, romVer) = when {
            hyperOsVer.isNotBlank() || miuiVer.isNotBlank() ||
                brandLower.contains("xiaomi") || brandLower.contains("redmi") || brandLower.contains("poco") -> {
                RomType.MIUI_HYPEROS to (hyperOsVer.ifBlank { miuiVer }.ifBlank { "MIUI/HyperOS" })
            }
            oplusVer.isNotBlank() || oppoVer.isNotBlank() ||
                brandLower.contains("oppo") || brandLower.contains("oneplus") || brandLower.contains("realme") -> {
                RomType.COLOROS_OPLUS to (oplusVer.ifBlank { oppoVer }.ifBlank { "ColorOS" })
            }
            vivoVer.isNotBlank() || brandLower.contains("vivo") || brandLower.contains("iqoo") -> {
                RomType.ORIGINOS_VIVO to vivoVer.ifBlank { "OriginOS" }
            }
            harmonyVer.isNotBlank() || magicVer.isNotBlank() || emuiVer.isNotBlank() ||
                brandLower.contains("huawei") || brandLower.contains("honor") -> {
                RomType.HARMONY_EMUI_MAGIC to (harmonyVer.ifBlank { magicVer }.ifBlank { emuiVer }.ifBlank { "HarmonyOS/MagicOS" })
            }
            oneUiVer.isNotBlank() || brandLower.contains("samsung") || mfgLower.contains("samsung") -> {
                RomType.ONEUI_SAMSUNG to oneUiVer.ifBlank { "One UI" }
            }
            else -> RomType.AOSP_OTHER to "Android $androidVersion"
        }

        return DeviceProfile(
            brand = brand,
            manufacturer = manufacturer,
            model = model,
            androidVersion = androidVersion,
            androidSdkInt = androidSdkInt,
            romType = romType,
            romVersion = romVer
        )
    }

    fun detectLocal(propReader: (String) -> String = ::readSystemPropertyLocal): DeviceProfile {
        val keys = listOf(
            "ro.mi.os.version.name",
            "ro.miui.ui.version.name",
            "ro.build.version.oplusrom",
            "ro.build.version.opporom",
            "ro.vivo.os.version",
            "hw_sc.build.platform.version",
            "ro.build.version.emui",
            "ro.build.version.magic",
            "ro.build.version.oneui"
        )
        val props = keys.associateWith { runCatching { propReader(it) }.getOrDefault("") }
        return detectFromFields(
            brand = Build.BRAND.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            androidSdkInt = Build.VERSION.SDK_INT,
            properties = props
        )
    }

    private fun readSystemPropertyLocal(key: String): String {
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java, String::class.java)
            (m.invoke(null, key, "") as? String).orEmpty()
        }.getOrDefault("")
    }
}
