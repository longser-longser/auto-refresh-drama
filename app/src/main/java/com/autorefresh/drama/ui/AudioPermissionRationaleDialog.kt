package com.autorefresh.drama.ui

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import android.view.WindowManager
import com.autorefresh.drama.databinding.DialogAudioRationaleBinding
import com.autorefresh.drama.device.RomType

/**
 * Shown ONLY when quick per-Mini-Program silent audio isolation attempt fails/is blocked.
 * Explains explicitly what is and is NOT accessed so the user has full transparency.
 */
object AudioPermissionRationaleDialog {

    fun show(
        context: Context,
        romType: RomType,
        reasonDetail: String,
        asOverlay: Boolean,
        onOpenSoundSettings: () -> Unit,
        onDismissKeepSound: () -> Unit
    ) {
        val binding = DialogAudioRationaleBinding.inflate(LayoutInflater.from(context))
        binding.tvAudioRationaleReason.text =
            "快速尝试独立静音未生效：$reasonDetail\n（本应用不会偷偷调整你的全局音量键。）"
        binding.tvAudioBrandTip.text = when (romType) {
            RomType.MIUI_HYPEROS ->
                "小米 / 红米推荐替代方案：前往「声音设置 → 声音助手」开启「多应用媒体音调节」和「允许多应用同时发声」，然后单独将微信音量拉至 0%。"
            RomType.ONEUI_SAMSUNG ->
                "三星推荐替代方案：打开「Sound Assistant」对微信单独调整媒体音量。"
            else ->
                "替代方案：打开系统声音设置查看是否提供「分应用音量」，或选择继续保持有声运行。"
        }

        val dialog = AlertDialog.Builder(context)
            .setView(binding.root)
            .setCancelable(false)
            .setPositiveButton("理解并前往声音设置") { d, _ ->
                d.dismiss()
                onOpenSoundSettings()
            }
            .setNegativeButton("暂不授权（保持有声运行）") { d, _ ->
                d.dismiss()
                onDismissKeepSound()
            }
            .create()

        if (asOverlay) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            dialog.window?.setType(type)
        }
        runCatching { dialog.show() }
    }
}
