package com.autorefresh.drama.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.autorefresh.drama.BuildConfig
import com.autorefresh.drama.R
import com.autorefresh.drama.accessibility.AccessibilityHelper
import com.autorefresh.drama.accessibility.AccessibilityState
import com.autorefresh.drama.accessibility.DramaAccessibilityService
import com.autorefresh.drama.databinding.ActivityMainBinding
import com.autorefresh.drama.device.CapabilityProber
import com.autorefresh.drama.device.CheckStatus
import com.autorefresh.drama.device.DeviceProfileDetector
import com.autorefresh.drama.device.OverlayPermissionHelper
import com.autorefresh.drama.device.RemediationItem
import com.autorefresh.drama.device.SystemSettingsAction
import com.autorefresh.drama.engine.AppConfigStore
import com.autorefresh.drama.engine.RunLogger
import com.autorefresh.drama.engine.RunMode
import com.autorefresh.drama.service.MonitorForegroundService
import com.autorefresh.drama.shizuku.ShizukuShellClient
import com.autorefresh.drama.telemetry.BugReportPayload
import com.autorefresh.drama.telemetry.CompatibilityReportClient
import com.autorefresh.drama.telemetry.CompatibilityReportPayload
import com.autorefresh.drama.update.UpdateCheckOutcome
import com.autorefresh.drama.update.UpdateChecker
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: AppConfigStore
    private lateinit var shizuku: ShizukuShellClient
    private lateinit var telemetryClient: CompatibilityReportClient
    private lateinit var updateChecker: UpdateChecker
    private var devTapCount = 0
    private var devLastTapMs = 0L
    private var isAuditExpanded = true
    private var isRulesExpanded = false
    private var pendingOpenPillAfterOverlayGrant = false

    private val shizukuPermResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU_FOR_OVERLAY &&
            grantResult == PackageManager.PERMISSION_GRANTED &&
            pendingOpenPillAfterOverlayGrant
        ) {
            tryAutoGrantOverlayViaShizuku(showDialogOnFailure = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configStore = AppConfigStore(this)
        shizuku = ShizukuShellClient(this).also { it.registerListeners() }
        Shizuku.addRequestPermissionResultListener(shizukuPermResultListener)
        telemetryClient = CompatibilityReportClient(this)
        updateChecker = UpdateChecker(this)

        requestNotificationPermissionIfNeeded()
        bindDeviceHeader()
        loadConfigIntoUi()
        setupListeners()
        observeFlows()
        refreshEngineStatusUi()
        maybeShowWhatsNew()
        checkForUpdates(manual = false)
        flushPendingTelemetry()
    }

    override fun onResume() {
        super.onResume()
        refreshEngineStatusUi()
        if (pendingOpenPillAfterOverlayGrant && Settings.canDrawOverlays(this)) {
            pendingOpenPillAfterOverlayGrant = false
            launchFloatingPill("已检测到悬浮窗权限开启，悬浮胶囊已自动弹出")
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermResultListener) }
        shizuku.unbind()
        shizuku.unregisterListeners()
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    private fun bindDeviceHeader() {
        val profile = DeviceProfileDetector.detectLocal()
        binding.tvDeviceHeader.text =
            "v${BuildConfig.VERSION_NAME} · ${profile.brand} ${profile.model} · ${profile.romType.displayName} (${profile.romVersion}) · Android ${profile.androidVersion}"
    }

    private fun loadConfigIntoUi() {
        val cfg = configStore.load()
        binding.rbForeground.isChecked = cfg.runMode == RunMode.FOREGROUND_WATCH
        binding.rbBackground.isChecked = cfg.runMode == RunMode.BACKGROUND_VIRTUAL_DISPLAY
        binding.etMuteTargets.setText(cfg.muteTargets.joinToString("\n"))
        binding.cbStrongMuteGuard.isChecked = cfg.strongMuteGuard
        binding.cbIgnoreAudioFocus.isChecked = cfg.ignoreAudioFocusInBg
        binding.etAutoStopMin.setText(cfg.autoStopMinutes.toString())
        binding.etLowBattery.setText(cfg.lowBatteryStopPercent.toString())
        binding.etStuckTimeout.setText(cfg.stuckTimeoutSec.toString())
        binding.etAdCtaKeywords.setText(cfg.adCtaKeywords.joinToString("\n"))
        binding.etTerminalKeywords.setText(cfg.terminalKeywords.joinToString("\n"))
        binding.cbTelemetryOptIn.isChecked = cfg.telemetryOptIn
    }

    private fun saveConfigFromUi() {
        val old = configStore.load()
        val mode = if (binding.rbBackground.isChecked) RunMode.BACKGROUND_VIRTUAL_DISPLAY else RunMode.FOREGROUND_WATCH
        val updated = old.copy(
            runMode = mode,
            muteTargets = binding.etMuteTargets.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { listOf("绿泡泡短剧") },
            strongMuteGuard = binding.cbStrongMuteGuard.isChecked,
            ignoreAudioFocusInBg = binding.cbIgnoreAudioFocus.isChecked,
            autoStopMinutes = binding.etAutoStopMin.text.toString().toIntOrNull()?.coerceIn(0, 600) ?: 60,
            lowBatteryStopPercent = binding.etLowBattery.text.toString().toIntOrNull()?.coerceIn(0, 50) ?: 15,
            stuckTimeoutSec = binding.etStuckTimeout.text.toString().toIntOrNull()?.coerceIn(15, 180) ?: 35,
            adCtaKeywords = binding.etAdCtaKeywords.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { old.adCtaKeywords },
            terminalKeywords = binding.etTerminalKeywords.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { old.terminalKeywords },
            telemetryOptIn = binding.cbTelemetryOptIn.isChecked
        )
        configStore.save(updated)
        Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun setupListeners() {
        // Hidden developer-only trigger: tap app title 5 times within 2s to override diagnostics server
        binding.tvAppTitle.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - devLastTapMs > 2000L) devTapCount = 0
            devLastTapMs = now
            devTapCount++
            if (devTapCount >= 5) {
                devTapCount = 0
                showHiddenDeveloperServerDialog()
            }
        }

        binding.btnCheckUpdate.setOnClickListener { checkForUpdates(manual = true) }

        binding.auditHeaderRow.setOnClickListener {
            isAuditExpanded = !isAuditExpanded
            binding.auditBodyContainer.visibility = if (isAuditExpanded) View.VISIBLE else View.GONE
            binding.ivAuditToggle.animate()
                .rotation(if (isAuditExpanded) 0f else -90f)
                .setDuration(180L)
                .start()
        }

        binding.rulesHeaderRow.setOnClickListener {
            isRulesExpanded = !isRulesExpanded
            binding.rulesBodyContainer.visibility = if (isRulesExpanded) View.VISIBLE else View.GONE
            binding.ivRulesToggle.animate()
                .rotation(if (isRulesExpanded) 0f else -90f)
                .setDuration(180L)
                .start()
        }

        binding.rgMode.setOnCheckedChangeListener { _, checkedId ->
            val old = configStore.load()
            val mode = if (checkedId == R.id.rbBackground) RunMode.BACKGROUND_VIRTUAL_DISPLAY else RunMode.FOREGROUND_WATCH
            configStore.save(old.copy(runMode = mode))
            if (mode == RunMode.BACKGROUND_VIRTUAL_DISPLAY &&
                (!shizuku.isShizukuRunning() || !shizuku.hasShizukuPermission())
            ) {
                Toast.makeText(this, "后台隐身挂机与独立静音需可选 Shizuku；前台模式可免 Shizuku 直接使用", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnEnableAccessibility.setOnClickListener {
            showAccessibilityGuideDialog()
        }

        binding.btnTogglePill.setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                launchFloatingPill()
            } else {
                tryAutoGrantOverlayViaShizuku(showDialogOnFailure = true)
            }
        }

        binding.btnBlackSaver.setOnClickListener {
            startActivity(Intent(this, BlackSaverActivity::class.java))
        }

        binding.btnGrantShizuku.setOnClickListener {
            if (!shizuku.isShizukuRunning()) {
                Toast.makeText(this, "Shizuku 未运行，请先激活 Shizuku", Toast.LENGTH_LONG).show()
                handleSettingsAction(SystemSettingsAction.OPEN_SHIZUKU_APP)
            } else if (shizuku.hasShizukuPermission()) {
                Toast.makeText(this, "Shizuku 已授权", Toast.LENGTH_SHORT).show()
            } else {
                shizuku.requestPermission()
            }
        }

        binding.btnRunAudit.setOnClickListener {
            val profile = DeviceProfileDetector.detectLocal()
            val cfg = configStore.load()
            CapabilityConsentDialog.show(
                activity = this,
                profile = profile,
                defaultTelemetryOptIn = cfg.telemetryOptIn,
                onAgree = { optIn ->
                    configStore.save(cfg.copy(telemetryOptIn = optIn))
                    runCapabilityAuditWithConsent(optIn)
                }
            )
        }

        binding.btnExportReport.setOnClickListener {
            val raw = telemetryClient.getLastReportJson()
            if (raw.isBlank()) {
                Toast.makeText(this, "请先执行一次设备能力检测", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            copyToClipboard("compat_report", raw)
            Toast.makeText(this, "已复制匿名兼容性报告 JSON", Toast.LENGTH_SHORT).show()
        }

        binding.btnInspectAudio.setOnClickListener {
            inspectActiveAudio()
        }

        binding.btnSaveConfig.setOnClickListener { saveConfigFromUi() }
        binding.btnUploadBugLog.setOnClickListener {
            saveConfigFromUi()
            val cfg = configStore.load()
            val profile = DeviceProfileDetector.detectLocal()
            val st = MonitorForegroundService.uiState.value
            binding.btnUploadBugLog.isEnabled = false
            binding.btnUploadBugLog.text = "正在上传诊断日志..."
            lifecycleScope.launch {
                try {
                    val payload = BugReportPayload.buildJson(
                        triggerType = BugReportPayload.TRIGGER_USER_MANUAL_REPORT,
                        appVersion = BuildConfig.VERSION_NAME,
                        profile = profile,
                        runMode = cfg.runMode.name,
                        watchState = st.statusText,
                        baselineFocus = st.baselineFocus,
                        lastFocus = st.lastFocus,
                        lastOcrSummary = st.lastOcrSummary,
                        lastBottomOcrHint = st.lastBottomOcrHint,
                        lastError = st.lastError.ifBlank { "用户手动点击上报" },
                        recentLogs = RunLogger.logs.value
                    )
                    // Manual click is explicit user consent to upload immediately.
                    val res = telemetryClient.uploadBugReportIfAllowed(
                        optIn = true,
                        serverBaseUrl = cfg.telemetryServerUrl,
                        apiKey = cfg.telemetryApiKey,
                        payload = payload,
                        bypassThrottle = true
                    )
                    RunLogger.log("TELEMETRY", "[MANUAL] ${res.message}")
                    if (!res.ok) {
                        copyToClipboard("bug_report", payload.toString(2))
                    }
                    Toast.makeText(
                        this@MainActivity,
                        if (res.ok) "✅ 诊断日志已自动上传至云端数据库！" else "上传失败（${res.message}），已备份到剪贴板并将在联网后自动重试",
                        Toast.LENGTH_LONG
                    ).show()
                } finally {
                    binding.btnUploadBugLog.isEnabled = true
                    binding.btnUploadBugLog.text = "遇到问题？一键反馈给作者"
                }
            }
        }
        binding.btnResetConfig.setOnClickListener {
            configStore.resetDefaults()
            loadConfigIntoUi()
            Toast.makeText(this, "已恢复默认配置", Toast.LENGTH_SHORT).show()
        }

        binding.btnCopyLog.setOnClickListener {
            copyToClipboard("auto_refresh_log", RunLogger.exportText())
            Toast.makeText(this, "已复制日志", Toast.LENGTH_SHORT).show()
        }
        binding.btnClearLog.setOnClickListener { RunLogger.clear() }
    }

    private fun runCapabilityAuditWithConsent(telemetryOptIn: Boolean) {
        binding.tvAuditSummary.text = "正在检测本机 6 项能力，请稍候..."
        binding.adviceContainer.removeAllViews()
        lifecycleScope.launch {
            val prober = CapabilityProber(this@MainActivity, shizuku)
            val (report, advice) = prober.runFullAudit()
            val lines = listOf(
                report.accessibilityCheck,
                report.shizukuCheck,
                report.screenshotCheck,
                report.touchInjectionCheck,
                report.virtualDisplayCheck,
                report.audioMuteCheck,
                report.keepAliveCheck
            ).joinToString("\n") { c ->
                val icon = when (c.status) {
                    CheckStatus.PASS -> "✅"
                    CheckStatus.WARN -> "⚠️"
                    CheckStatus.FAIL -> "❌"
                    CheckStatus.SKIPPED -> "⏭️"
                }
                "$icon ${c.title}：${c.detail}"
            }

            val payload = CompatibilityReportPayload.buildJson(BuildConfig.VERSION_NAME, report, advice)
            val cfg = configStore.load()
            val uploadRes = telemetryClient.uploadIfAllowed(
                optIn = telemetryOptIn,
                serverBaseUrl = cfg.telemetryServerUrl,
                apiKey = cfg.telemetryApiKey,
                payload = payload
            )

            binding.tvAuditSummary.text = "$lines\n\n诊断回传：${uploadRes.message}"
            renderAdviceCards(advice)
            RunLogger.log("AUDIT", "检测完成: vdTier=${report.virtualDisplayTier} audio=${report.audioMuteStatus} upload=${uploadRes.message}")
        }
    }

    private fun renderAdviceCards(advice: List<RemediationItem>) {
        binding.adviceContainer.removeAllViews()
        if (advice.isEmpty()) {
            val okView = TextView(this).apply {
                text = "🎉 所有核心能力检测通过，可直接开启悬浮胶囊使用。"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.status_pass))
                textSize = 12f
                setPadding(0, 8, 0, 8)
            }
            binding.adviceContainer.addView(okView)
            return
        }
        for (item in advice) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 18, 24, 18)
                setBackgroundColor(0xFF262D33.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 12 }
            }
            val title = TextView(this).apply {
                val color = if (item.severity == CheckStatus.FAIL) R.color.status_fail else R.color.status_warn
                text = item.title
                setTextColor(ContextCompat.getColor(this@MainActivity, color))
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val body = TextView(this).apply {
                text = "${item.reason}\n应对方案：${item.suggestion}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_text_secondary))
                textSize = 12f
                setPadding(0, 6, 0, 8)
            }
            card.addView(title)
            card.addView(body)
            if (item.action != SystemSettingsAction.NONE) {
                val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = item.actionLabel
                    setOnClickListener { handleSettingsAction(item.action) }
                }
                card.addView(btn)
            }
            binding.adviceContainer.addView(card)
        }
    }

    private fun inspectActiveAudio() {
        lifecycleScope.launch {
            if (!shizuku.ensureConnected(4000L)) {
                Toast.makeText(this@MainActivity, "请先授权并启动 Shizuku", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val arr = shizuku.inspectActiveAudioStreams()
            val text = if (arr.length() == 0) {
                "当前没有活跃的音频播放流（请先打开短剧播放声音后再测）"
            } else {
                buildString {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        append("PID=${o.optInt("pid")} | ${o.optString("processName")} | ${o.optString("usageName")} | proxy=${o.optBoolean("hasPlayerProxy")}\n")
                    }
                }
            }
            RunLogger.log("AUDIO", "活跃音轨观测:\n$text")
            AlertDialog.Builder(this@MainActivity)
                .setTitle("当前活跃音轨观测")
                .setMessage(text)
                .setPositiveButton("确定", null)
                .show()
        }
    }

    @SuppressLint("BatteryLife")
    private fun handleSettingsAction(action: SystemSettingsAction) {
        when (action) {
            SystemSettingsAction.OPEN_DEVELOPER_OPTIONS ->
                startActivitySafe(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            SystemSettingsAction.OPEN_SOUND_SETTINGS ->
                startActivitySafe(Intent(Settings.ACTION_SOUND_SETTINGS))
            SystemSettingsAction.OPEN_OVERLAY_SETTINGS ->
                OverlayPermissionHelper.openDirectOverlaySettings(this, DeviceProfileDetector.detectLocal().romType)
            SystemSettingsAction.OPEN_BATTERY_OPTIMIZATION ->
                startActivitySafe(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            SystemSettingsAction.OPEN_APP_DETAILS ->
                startActivitySafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            SystemSettingsAction.OPEN_SHIZUKU_APP -> {
                val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (launch != null) startActivitySafe(launch)
                else Toast.makeText(this, "未安装 Shizuku，请先安装官方 Shizuku App", Toast.LENGTH_LONG).show()
            }
            SystemSettingsAction.OPEN_ACCESSIBILITY_SETTINGS ->
                showAccessibilityGuideDialog()
            SystemSettingsAction.ENABLE_STRONG_MUTE_GUARD -> {
                val old = configStore.load()
                configStore.save(old.copy(strongMuteGuard = true))
                binding.cbStrongMuteGuard.isChecked = true
                Toast.makeText(this, "已开启 300ms 强守护静音（仅针对目标小程序 PID）", Toast.LENGTH_SHORT).show()
            }
            SystemSettingsAction.NONE -> Unit
        }
    }

    private fun showHiddenDeveloperServerDialog() {
        val cfg = configStore.load()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etGitee = EditText(this).apply {
            hint = "Gitee 仓库（如 owner/repo，国内直连推荐）"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(cfg.updateGiteeRepo)
        }
        val etGithub = EditText(this).apply {
            hint = "GitHub 仓库（如 owner/repo）"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(cfg.updateGithubRepo)
        }
        val etManifest = EditText(this).apply {
            hint = "静态 latest.json 地址（可选）"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(cfg.updateManifestUrl)
        }
        val etUrl = EditText(this).apply {
            hint = "自建诊断服务器地址（可选）"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(cfg.telemetryServerUrl)
        }
        val etKey = EditText(this).apply {
            hint = "API Key（可选）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(cfg.telemetryApiKey)
        }
        container.addView(etGitee)
        container.addView(etGithub)
        container.addView(etManifest)
        container.addView(etUrl)
        container.addView(etKey)
        AlertDialog.Builder(this)
            .setTitle("开发者更新源与诊断配置")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                configStore.save(
                    cfg.copy(
                        updateGiteeRepo = etGitee.text.toString().trim(),
                        updateGithubRepo = etGithub.text.toString().trim(),
                        updateManifestUrl = etManifest.text.toString().trim(),
                        telemetryServerUrl = etUrl.text.toString().trim(),
                        telemetryApiKey = etKey.text.toString().trim()
                    )
                )
                Toast.makeText(this, "开发者更新源配置已更新", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun maybeShowWhatsNew() {
        if (updateChecker.consumeUpgradeNotice(BuildConfig.VERSION_CODE)) {
            UpdateDialog.showWhatsNew(
                activity = this,
                versionName = BuildConfig.VERSION_NAME,
                notes = "1. 新增「免 Shizuku 无障碍双引擎」：前台看剧自动跳广告彻底告别 Shizuku 与电脑，重启不失效，且关闭读取窗口内容权限保护隐私\n2. 后台虚拟屏挂机与单小程序静音保留为可选 Shizuku 增强模式，并修复 Android 15 / HyperOS 2.0 虚拟屏报错\n3. 升级滑动注入引擎（无障碍原生曲线手势 + Shizuku 真实手指 MotionEvent + 多区域递进重试），解决广告页滑不动\n4. 优化 1080×2460 全面屏正片识别阈值，离页与切回本应用时自动暂停 OCR"
            )
        }
    }

    private fun refreshEngineStatusUi() {
        val a11yState = AccessibilityHelper.getState(this)
        val a11yCanShot = AccessibilityHelper.supportsNativeScreenshot()
        val shizukuOk = shizuku.isShizukuRunning() && shizuku.hasShizukuPermission()
        when (a11yState) {
            AccessibilityState.CONNECTED -> {
                if (a11yCanShot) {
                    val tail = if (shizukuOk) " · Shizuku后台增强已就绪" else "（可选 Shizuku 仅后台挂机需要）"
                    binding.tvEngineStatus.text = "引擎状态：✅ 免 Shizuku 无障碍引擎已就绪$tail"
                    binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.status_pass))
                    binding.btnEnableAccessibility.text = "无障碍引擎已开启 ✓（免 Shizuku）"
                } else {
                    binding.tvEngineStatus.text = "引擎状态：⚠️ 当前系统低于 Android 11，无障碍不支持原生截屏"
                    binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                    binding.btnEnableAccessibility.text = "无障碍已开启（需 Android 11+ 或 Shizuku）"
                }
            }
            AccessibilityState.ENABLED_BUT_DISCONNECTED -> {
                binding.tvEngineStatus.text = "引擎状态：⚠️ 无障碍开关已开但服务断开，请关闭再重开"
                binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnEnableAccessibility.text = "无障碍已断开 · 点此重开"
            }
            AccessibilityState.NOT_ENABLED -> {
                if (shizukuOk) {
                    binding.tvEngineStatus.text = "引擎状态：✅ Shizuku 引擎已就绪（也可开启无障碍免 Shizuku 使用）"
                    binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.status_pass))
                } else {
                    binding.tvEngineStatus.text = "引擎状态：尚未开启无障碍服务（免 Shizuku 推荐）"
                    binding.tvEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                }
                binding.btnEnableAccessibility.text = "开启无障碍服务（免 Shizuku · 推荐）"
            }
        }
    }

    private fun showAccessibilityGuideDialog() {
        val profile = DeviceProfileDetector.detectLocal()
        val state = AccessibilityHelper.getState(this)
        val message = AccessibilityHelper.buildGuidanceMessage(
            romType = profile.romType,
            sdkInt = Build.VERSION.SDK_INT,
            state = state
        )
        val builder = AlertDialog.Builder(this)
            .setTitle("开启无障碍服务（免 Shizuku · 推荐）")
            .setMessage(message)
            .setPositiveButton("去开启无障碍") { _, _ ->
                AccessibilityHelper.openAccessibilitySettings(this)
            }
            .setNegativeButton("稍后再说", null)
        if (AccessibilityHelper.needsRestrictedSettingsHint()) {
            builder.setNeutralButton("先去允许受限设置") { _, _ ->
                AccessibilityHelper.openAppDetails(this)
                Toast.makeText(this, "点右上角 ⋮ → 允许受限设置，再返回开启无障碍", Toast.LENGTH_LONG).show()
            }
        }
        builder.show()
    }

    private fun flushPendingTelemetry() {
        val cfg = configStore.load()
        lifecycleScope.launch {
            telemetryClient.flushPendingReports(cfg.telemetryServerUrl, cfg.telemetryApiKey)
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        val cfg = configStore.load()
        lifecycleScope.launch {
            when (
                val res = updateChecker.checkForUpdate(
                    telemetryServerUrl = cfg.telemetryServerUrl,
                    updateManifestUrl = cfg.updateManifestUrl,
                    giteeRepo = cfg.updateGiteeRepo,
                    githubRepo = cfg.updateGithubRepo,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    manualCheck = manual
                )
            ) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    UpdateDialog.showAvailable(
                        activity = this@MainActivity,
                        currentVersionName = BuildConfig.VERSION_NAME,
                        release = res.release,
                        onIgnore = { updateChecker.ignoreVersion(res.release) }
                    )
                }
                is UpdateCheckOutcome.UpToDate -> {
                    if (manual) Toast.makeText(this@MainActivity, "当前已是最新版本 v${BuildConfig.VERSION_NAME}", Toast.LENGTH_SHORT).show()
                }
                is UpdateCheckOutcome.NotConfigured -> {
                    if (manual) Toast.makeText(this@MainActivity, "当前版本：v${BuildConfig.VERSION_NAME}（尚未绑定更新仓库）", Toast.LENGTH_SHORT).show()
                }
                is UpdateCheckOutcome.Error -> {
                    if (manual) Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchFloatingPill(
        toastMsg: String = "悬浮胶囊已开启，切到微信打开短剧点按胶囊即可启动"
    ) {
        saveConfigFromUi()
        MonitorForegroundService.sendCommand(this, MonitorForegroundService.ACTION_SHOW_PILL)
        Toast.makeText(this, toastMsg, Toast.LENGTH_LONG).show()
    }

    private fun tryAutoGrantOverlayViaShizuku(showDialogOnFailure: Boolean) {
        lifecycleScope.launch {
            if (shizuku.isShizukuRunning() && shizuku.hasShizukuPermission()) {
                if (shizuku.ensureConnected(3000L)) {
                    shizuku.grantOverlayPermission(packageName)
                    delay(150L)
                    if (Settings.canDrawOverlays(this@MainActivity)) {
                        pendingOpenPillAfterOverlayGrant = false
                        launchFloatingPill("已通过 Shizuku 自动授予悬浮窗权限，悬浮胶囊已开启")
                        return@launch
                    }
                }
            }
            if (showDialogOnFailure) {
                showOverlayPermissionDialog()
            }
        }
    }

    private fun showOverlayPermissionDialog() {
        val profile = DeviceProfileDetector.detectLocal()
        val running = shizuku.isShizukuRunning()
        val hasPerm = shizuku.hasShizukuPermission()
        val message = OverlayPermissionHelper.buildGuidanceMessage(
            romType = profile.romType,
            shizukuRunning = running,
            hasShizukuPermission = hasPerm
        )

        val builder = AlertDialog.Builder(this)
            .setTitle("需要开启悬浮窗权限")
            .setMessage(message)
            .setPositiveButton("直达本应用权限页") { _, _ ->
                pendingOpenPillAfterOverlayGrant = true
                OverlayPermissionHelper.openDirectOverlaySettings(this, profile.romType)
            }
            .setNegativeButton("稍后再说", null)

        if (running && !hasPerm) {
            builder.setNeutralButton("授权 Shizuku (一键免找)") { _, _ ->
                pendingOpenPillAfterOverlayGrant = true
                shizuku.requestPermission(REQ_SHIZUKU_FOR_OVERLAY)
            }
        } else {
            builder.setNeutralButton("打开系统总列表") { _, _ ->
                pendingOpenPillAfterOverlayGrant = true
                startActivitySafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                Toast.makeText(this, "可在列表顶部搜索「短剧」快速找到本应用", Toast.LENGTH_LONG).show()
            }
        }
        builder.show()
    }

    private fun startActivitySafe(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    private fun copyToClipboard(label: String, content: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, content))
    }

    private fun observeFlows() {
        lifecycleScope.launch {
            MonitorForegroundService.uiState.collect { st ->
                val ep = st.currentEpisode?.let { " · 第${it}集" }.orEmpty()
                val eng = if (st.running && st.activeEngineLabel.isNotBlank()) " · ${st.activeEngineLabel}" else ""
                binding.tvRuntimeStatus.text = "状态：${st.statusText}$ep · 已跳过广告 ${st.skippedAdsCount} 次$eng"
            }
        }
        lifecycleScope.launch {
            DramaAccessibilityService.isConnectedFlow.collect {
                refreshEngineStatusUi()
            }
        }
        lifecycleScope.launch {
            shizuku.shizukuReady.collect {
                refreshEngineStatusUi()
            }
        }
        lifecycleScope.launch {
            RunLogger.logs.collect { list ->
                binding.tvLogConsole.text = if (list.isEmpty()) "暂无日志" else list.takeLast(80).joinToString("\n")
            }
        }
    }

    companion object {
        private const val REQ_SHIZUKU_FOR_OVERLAY = 1002
    }
}
