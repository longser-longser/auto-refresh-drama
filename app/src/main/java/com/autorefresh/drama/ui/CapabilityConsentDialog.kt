package com.autorefresh.drama.ui

import android.app.Activity
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import com.autorefresh.drama.databinding.DialogCapabilityConsentBinding
import com.autorefresh.drama.device.DeviceProfile

/**
 * Mandatory non-cancelable modal consent dialog shown BEFORE running device capability probes.
 * Includes a separate opt-in checkbox for anonymous compatibility report upload.
 */
object CapabilityConsentDialog {

    fun show(
        activity: Activity,
        profile: DeviceProfile,
        defaultTelemetryOptIn: Boolean,
        onAgree: (telemetryOptIn: Boolean) -> Unit,
        onDecline: () -> Unit = {}
    ) {
        val binding = DialogCapabilityConsentBinding.inflate(LayoutInflater.from(activity))
        binding.tvConsentDevice.text =
            "已识别设备：${profile.brand} ${profile.model} · ${profile.romType.displayName} (${profile.romVersion}) · Android ${profile.androidVersion}"
        binding.cbTelemetryOptIn.isChecked = defaultTelemetryOptIn

        AlertDialog.Builder(activity)
            .setView(binding.root)
            .setCancelable(false)
            .setPositiveButton("同意并开始检测") { dialog, _ ->
                dialog.dismiss()
                onAgree(binding.cbTelemetryOptIn.isChecked)
            }
            .setNegativeButton("暂不检测") { dialog, _ ->
                dialog.dismiss()
                onDecline()
            }
            .show()
    }
}
