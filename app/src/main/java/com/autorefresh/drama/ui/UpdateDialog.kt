package com.autorefresh.drama.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.autorefresh.drama.update.AppReleaseInfo
import com.autorefresh.drama.update.UpdatePolicy

object UpdateDialog {

    fun showAvailable(
        activity: Activity,
        currentVersionName: String,
        release: AppReleaseInfo,
        onIgnore: () -> Unit
    ) {
        val message = buildString {
            append("当前版本：v$currentVersionName\n")
            append("最新版本：v${release.versionName}\n\n")
            append("【更新内容】\n")
            append(release.changelog.ifBlank { "优化稳定性与广告识别体验" })
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle("发现新版本 v${release.versionName}")
            .setMessage(message)
            .setCancelable(!release.forceUpdate)
            .setPositiveButton("立即下载更新") { dialog, _ ->
                if (UpdatePolicy.isSafeDownloadUrl(release.downloadUrl)) {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl))
                        activity.startActivity(intent)
                    }.onFailure {
                        Toast.makeText(activity, "无法打开浏览器下载链接", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(activity, "下载链接格式无效", Toast.LENGTH_SHORT).show()
                }
                if (!release.forceUpdate) dialog.dismiss()
            }

        if (!release.forceUpdate) {
            builder.setNegativeButton("稍后再说") { dialog, _ -> dialog.dismiss() }
            builder.setNeutralButton("忽略此版本") { dialog, _ ->
                onIgnore()
                dialog.dismiss()
            }
        }
        builder.show()
    }

    fun showWhatsNew(
        activity: Activity,
        versionName: String,
        notes: String
    ) {
        AlertDialog.Builder(activity)
            .setTitle("已升级至 v$versionName")
            .setMessage(notes)
            .setPositiveButton("知道了", null)
            .show()
    }
}
