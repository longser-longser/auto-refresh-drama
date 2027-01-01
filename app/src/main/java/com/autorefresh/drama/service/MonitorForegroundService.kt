package com.autorefresh.drama.service

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import com.autorefresh.drama.R
import com.autorefresh.drama.accessibility.AccessibilityHelper
import com.autorefresh.drama.accessibility.DramaAccessibilityService
import com.autorefresh.drama.accessibility.SwipeDispatchResult
import com.autorefresh.drama.device.DeviceProfileDetector
import com.autorefresh.drama.device.MiniProgramMatcher
import com.autorefresh.drama.engine.ActiveEngine
import com.autorefresh.drama.engine.AppConfigStore
import com.autorefresh.drama.engine.ConfigSnapshot
import com.autorefresh.drama.engine.DramaWatchStateMachine
import com.autorefresh.drama.engine.EngineResolver
import com.autorefresh.drama.engine.EngineSelectionResult
import com.autorefresh.drama.engine.MachineAction
import com.autorefresh.drama.engine.MachineInput
import com.autorefresh.drama.engine.RunLogger
import com.autorefresh.drama.engine.RunMode
import com.autorefresh.drama.engine.SwipePlanner
import com.autorefresh.drama.engine.WatchState
import com.autorefresh.drama.shizuku.ShizukuShellClient
import com.autorefresh.drama.telemetry.BugReportPayload
import com.autorefresh.drama.telemetry.CompatibilityReportClient
import com.autorefresh.drama.ui.AudioPermissionRationaleDialog
import com.autorefresh.drama.ui.BlackSaverActivity
import com.autorefresh.drama.ui.FloatingPillController
import com.autorefresh.drama.ui.MainActivity
import com.autorefresh.drama.vision.FrameDiffDetector
import com.autorefresh.drama.vision.FrameRegionExtractor
import com.autorefresh.drama.vision.OfflineOcrEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ServiceUiState(
    val running: Boolean = false,
    val statusText: String = "待机",
    val skippedAdsCount: Int = 0,
    val currentEpisode: Int? = null,
    val backgroundDisplayId: Int = Display.INVALID_DISPLAY,
    val mutedMiniProgramLabel: String = "",
    val mutedPid: Int = -1,
    val baselineFocus: String = "",
    val lastFocus: String = "",
    val lastOcrSummary: String = "",
    val lastBottomOcrHint: String = "",
    val lastError: String = "",
    val activeEngineLabel: String = ""
)

class MonitorForegroundService : LifecycleService() {

    companion object {
        const val CHANNEL_ID = "drama_watch_channel"
        const val NOTIF_ID = 10086
        const val ACTION_SHOW_PILL = "com.autorefresh.drama.action.SHOW_PILL"
        const val ACTION_HIDE_PILL = "com.autorefresh.drama.action.HIDE_PILL"
        const val ACTION_START = "com.autorefresh.drama.action.START"
        const val ACTION_STOP = "com.autorefresh.drama.action.STOP"
        const val ACTION_PULLBACK = "com.autorefresh.drama.action.PULLBACK"

        private val _uiState = MutableStateFlow(ServiceUiState())
        val uiState: StateFlow<ServiceUiState> = _uiState

        fun sendCommand(context: Context, action: String) {
            val intent = Intent(context, MonitorForegroundService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var configStore: AppConfigStore
    private lateinit var shizuku: ShizukuShellClient
    private lateinit var ocrEngine: OfflineOcrEngine
    private lateinit var telemetryClient: CompatibilityReportClient
    private lateinit var pill: FloatingPillController
    private var wakeLock: PowerManager.WakeLock? = null

    private var loopJob: Job? = null
    private var machine: DramaWatchStateMachine? = null
    private var prevLuma: IntArray? = null
    private var baselineFocus: String = ""
    private var lastFocusSeen: String = ""
    private var lastOcrSummary: String = ""
    private var lastBottomOcrHint: String = ""
    private var lastErrorMsg: String = ""
    private var activeDisplayId: Int = Display.DEFAULT_DISPLAY
    private var hostedTaskId: Int = -1
    private var mutedPid: Int = -1
    private var mutedLabel: String = ""
    private var audioRationaleShownThisSession = false
    private var isBackgroundModeActive = false
    private var activeEngine: ActiveEngine = ActiveEngine.ACCESSIBILITY

    override fun onCreate() {
        super.onCreate()
        configStore = AppConfigStore(this)
        shizuku = ShizukuShellClient(this).also { it.registerListeners() }
        ocrEngine = OfflineOcrEngine()
        telemetryClient = CompatibilityReportClient(this)
        pill = FloatingPillController(
            context = this,
            onToggleRun = {
                if (loopJob?.isActive == true) {
                    stopMonitoring(pullBack = isBackgroundModeActive || activeDisplayId > Display.DEFAULT_DISPLAY)
                } else {
                    startMonitoring()
                }
            },
            onLongPressMenu = { showPillMenu() }
        )
        createNotificationChannel()
        startForegroundSafe("待机中")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_SHOW_PILL -> {
                if (Settings.canDrawOverlays(this)) {
                    pill.show()
                    pill.updateStatus("待机 · 点按启停", R.color.status_idle)
                } else {
                    mainHandler.post {
                        Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            ACTION_HIDE_PILL -> {
                stopMonitoring(pullBack = true)
                pill.hide()
                stopSelf()
            }
            ACTION_START -> startMonitoring()
            ACTION_STOP -> stopMonitoring(pullBack = false)
            ACTION_PULLBACK -> pullBackAndStop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopMonitoring(pullBack = true)
        pill.hide()
        ocrEngine.close()
        shizuku.unbind()
        shizuku.unregisterListeners()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun startMonitoring() {
        if (loopJob?.isActive == true) return
        val cfg = configStore.load()
        audioRationaleShownThisSession = false

        scope.launch {
            val selection = EngineResolver.resolve(
                runMode = cfg.runMode,
                accessibilityConnected = DramaAccessibilityService.isConnected(),
                accessibilityCanScreenshot = AccessibilityHelper.supportsNativeScreenshot(),
                shizukuReady = shizuku.isShizukuRunning() && shizuku.hasShizukuPermission()
            )
            val chosen = when (selection) {
                is EngineSelectionResult.Unavailable -> {
                    alertUser(selection.userMessage)
                    pill.updateStatus(
                        if (selection.needAccessibility) "请开无障碍" else "需Shizuku",
                        R.color.status_fail
                    )
                    if (selection.needAccessibility) {
                        showAccessibilityGuideOverlay(selection.userMessage)
                    }
                    return@launch
                }
                is EngineSelectionResult.Ready -> selection.engine
            }

            activeEngine = chosen
            acquireWakeLock()
            prevLuma = null
            lastOcrSummary = ""
            lastBottomOcrHint = ""
            lastErrorMsg = ""
            activeDisplayId = Display.DEFAULT_DISPLAY
            hostedTaskId = -1

            val dm = resources.displayMetrics
            var targetWidth = dm.widthPixels
            var targetHeight = dm.heightPixels

            if (chosen == ActiveEngine.ACCESSIBILITY) {
                isBackgroundModeActive = false
                val rawFocus = DramaAccessibilityService.getInstance()?.queryCurrentFocus().orEmpty()
                baselineFocus = if (rawFocus.isBlank() || rawFocus.startsWith(packageName)) "" else rawFocus
                lastFocusSeen = rawFocus

                val sm = DramaWatchStateMachine(
                    normalPollMs = cfg.normalPollMs.coerceAtLeast(1100L),
                    countdownPollMs = cfg.countdownPollMs.coerceAtLeast(1050L),
                    stuckTimeoutMs = cfg.stuckTimeoutSec * 1000L,
                    maxSwipeRetries = cfg.maxSwipeRetries,
                    maxBackRetries = cfg.maxBackRetries,
                    autoStopMs = if (cfg.autoStopMinutes > 0) cfg.autoStopMinutes * 60_000L else 0L,
                    lowBatteryStopPercent = cfg.lowBatteryStopPercent
                )
                sm.start(System.currentTimeMillis())
                machine = sm
                RunLogger.log("ENGINE", "已启动 [无障碍免Shizuku · 前台看剧] baseline=$baselineFocus")
                updateNotification("免Shizuku看剧中")
                pill.updateStatus("看剧中", R.color.status_pass)

                loopJob = scope.launch {
                    runMonitorLoop(cfg, sm, targetWidth, targetHeight)
                }
                return@launch
            }

            if (!shizuku.ensureConnected(5000L)) {
                alertUser("Shizuku 服务连接失败")
                pill.updateStatus("连接失败", R.color.status_fail)
                releaseWakeLock()
                return@launch
            }

            val rawFocus = shizuku.queryFocusComponent()
            // NEVER lock our own app/floating dialog as baselineFocus!
            baselineFocus = if (rawFocus.isBlank() || rawFocus.startsWith(packageName)) "" else rawFocus
            lastFocusSeen = rawFocus
            isBackgroundModeActive = cfg.runMode == RunMode.BACKGROUND_VIRTUAL_DISPLAY

            val tasks = shizuku.listMiniProgramTasks()
            val normFocus = normalizeComponent(rawFocus)
            val focusedTarget = if (normFocus.contains("AppBrandUI", ignoreCase = true)) {
                tasks.firstOrNull {
                    it.displayId == Display.DEFAULT_DISPLAY &&
                        normalizeComponent(it.component).equals(normFocus, ignoreCase = true)
                }
            } else {
                null
            }
            val matchedTarget = focusedTarget
                ?: MiniProgramMatcher.matchTargetMiniProgram(tasks, cfg.muteTargets)
                ?: MiniProgramMatcher.findActiveMiniProgramOnDisplay(tasks, Display.DEFAULT_DISPLAY)

            val (physW, physH) = getPhysicalDisplaySize()
            targetWidth = physW
            targetHeight = physH

            if (isBackgroundModeActive) {
                if (matchedTarget == null) {
                    alertUser("未检测到运行中的短剧小程序，请先在微信打开短剧后再点开始")
                    pill.updateStatus("未见小程序", R.color.status_warn)
                    releaseWakeLock()
                    return@launch
                }
                val vdW = 720
                val vdH = (720f * (physH.toFloat() / physW.toFloat())).toInt().coerceIn(1280, 1720)
                val vd = shizuku.createVirtualDisplay(vdW, vdH, 320, tryTrusted = true)
                if (!vd.ok || vd.displayId <= Display.DEFAULT_DISPLAY) {
                    RunLogger.log("VD", "虚拟副屏创建失败(${vd.tier}): ${vd.error}")
                    // 3-tier fallback: try system freeform window (NEVER blindly click Mini Program PiP button!)
                    val ff = shizuku.tryFreeformTask(matchedTarget.taskId)
                    if (ff.ok) {
                        alertUser("当前系统限制隐藏虚拟屏，已自动切换为系统级自由小窗")
                    } else {
                        alertUser("当前系统限制后台虚拟屏与自由小窗，已回退为前台看剧辅助模式")
                    }
                    isBackgroundModeActive = false
                    activeDisplayId = Display.DEFAULT_DISPLAY
                } else {
                    val mv = shizuku.moveTaskToDisplay(matchedTarget.taskId, vd.displayId)
                    if (!mv.ok) {
                        shizuku.destroyVirtualDisplay()
                        alertUser("迁移小程序到后台虚拟屏失败：${mv.stderr.ifBlank { mv.stdout }}")
                        isBackgroundModeActive = false
                        activeDisplayId = Display.DEFAULT_DISPLAY
                    } else {
                        activeDisplayId = vd.displayId
                        hostedTaskId = matchedTarget.taskId
                        if (matchedTarget.component.isNotBlank()) {
                            baselineFocus = matchedTarget.component
                        }
                        targetWidth = vdW
                        targetHeight = vdH
                        RunLogger.log("VD", "已迁移「${matchedTarget.label}」(task=${matchedTarget.taskId}, ${vdW}x${vdH}) 到虚拟屏 #$activeDisplayId (${vd.tier})")
                        if (cfg.ignoreAudioFocusInBg) {
                            shizuku.setAudioFocusIgnored("com.tencent.mm", true)
                            RunLogger.log("AUDIO", "已开启后台防抢音频焦点")
                        }
                        // Settle time then verify task actually stayed on virtual display
                        delay(1200L)
                        val postTasks = shizuku.listMiniProgramTasks()
                        val aliveOnVd = postTasks.any {
                            it.taskId == matchedTarget.taskId && it.displayId == vd.displayId
                        }
                        val firstFrame = shizuku.captureVirtualDisplayPng()
                        val frames = shizuku.ping()?.optLong("virtualFrames", 0L) ?: 0L
                        if (!aliveOnVd) {
                            val detail = "VD_TASK_LOST: task=${matchedTarget.taskId} frames=$frames postTasks=${postTasks.joinToString { "${it.taskId}@d${it.displayId}" }}"
                            RunLogger.log("VD", "迁移后小程序未停留在虚拟屏 #$activeDisplayId（可能被系统或微信退回主屏），已自动释放虚拟屏并切回前台模式 | $detail")
                            shizuku.destroyVirtualDisplay()
                            isBackgroundModeActive = false
                            activeDisplayId = Display.DEFAULT_DISPLAY
                            hostedTaskId = -1
                            targetWidth = physW
                            targetHeight = physH
                            reportBugAsync(BugReportPayload.TRIGGER_CAPTURE_FAILED, detail)
                            alertUser("系统/微信将小程序退回了主屏，已自动切回前台安全模式（不会退出短剧）")
                        } else {
                            RunLogger.log("VD", "后台虚拟屏运行正常 (frames=$frames, firstFrame=${firstFrame?.size ?: 0}B)")
                            mainHandler.post {
                                Toast.makeText(
                                    this@MonitorForegroundService,
                                    "✅ 短剧已移入后台隐藏副屏挂机！现在可自由刷其他 App（再点胶囊停止会自动拉回主屏，长按可窥屏）",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            }

            // Lazy quick-attempt per-Mini-Program audio isolation (NEVER modifies global STREAM_MUSIC!)
            if (isBackgroundModeActive && matchedTarget != null && matchedTarget.isIsolatedAppBrandProcess) {
                attemptPerMiniProgramMute(matchedTarget.pid, matchedTarget.label, cfg.strongMuteGuard)
            }

            val sm = DramaWatchStateMachine(
                normalPollMs = cfg.normalPollMs,
                countdownPollMs = cfg.countdownPollMs,
                stuckTimeoutMs = cfg.stuckTimeoutSec * 1000L,
                maxSwipeRetries = cfg.maxSwipeRetries,
                maxBackRetries = cfg.maxBackRetries,
                autoStopMs = if (cfg.autoStopMinutes > 0) cfg.autoStopMinutes * 60_000L else 0L,
                lowBatteryStopPercent = cfg.lowBatteryStopPercent
            )
            sm.start(System.currentTimeMillis())
            machine = sm
            RunLogger.log("ENGINE", "已启动 [${if (isBackgroundModeActive) "后台虚拟屏" else "前台看剧"}] baseline=$baselineFocus")
            updateNotification(if (isBackgroundModeActive) "后台挂机中" else "前台看剧中")
            pill.updateStatus(if (isBackgroundModeActive) "后台 · 看剧中" else "看剧中", R.color.status_pass)

            loopJob = scope.launch {
                runMonitorLoop(cfg, sm, targetWidth, targetHeight)
            }
        }
    }

    private suspend fun attemptPerMiniProgramMute(pid: Int, label: String, strongGuard: Boolean) {
        val probe = shizuku.probeAudioIsolationCapability()
        if (!probe.optBoolean("ok", false)) {
            val detail = probe.optString("error").ifBlank { "code=${probe.optString("code")}" }
            RunLogger.log("AUDIO", "独立静音能力探测未通过: $detail")
            showAudioRationaleIfNeeded(detail)
            return
        }

        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volBefore = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        val res = shizuku.setTargetPidMuted(pid, muted = true, strongGuard = strongGuard)
        val volAfter = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        val ok = res.optBoolean("ok", false)
        val code = res.optString("code")
        RunLogger.log("AUDIO", "单小程序静音「$label」(pid=$pid): ok=$ok code=$code 全局音量=$volBefore→$volAfter")

        if (ok) {
            mutedPid = pid
            mutedLabel = label
        } else {
            val detail = res.optString("error").ifBlank { "code=$code" }
            showAudioRationaleIfNeeded(detail)
        }
    }

    private fun reportBugAsync(
        triggerType: String,
        errorDetail: String,
        bypassThrottle: Boolean = false,
        showToast: Boolean = false
    ) {
        scope.launch {
            val cfg = configStore.load()
            val profile = DeviceProfileDetector.detectLocal()
            val payload = BugReportPayload.buildJson(
                triggerType = triggerType,
                appVersion = com.autorefresh.drama.BuildConfig.VERSION_NAME,
                profile = profile,
                runMode = "${cfg.runMode.name}[${activeEngine.tag}]",
                watchState = machine?.state?.name ?: WatchState.IDLE.name,
                baselineFocus = baselineFocus,
                lastFocus = lastFocusSeen,
                lastOcrSummary = lastOcrSummary,
                lastBottomOcrHint = lastBottomOcrHint,
                lastError = errorDetail,
                recentLogs = RunLogger.logs.value
            )
            val res = telemetryClient.uploadBugReportIfAllowed(
                optIn = cfg.telemetryOptIn || triggerType == BugReportPayload.TRIGGER_USER_MANUAL_REPORT,
                serverBaseUrl = cfg.telemetryServerUrl,
                apiKey = cfg.telemetryApiKey,
                payload = payload,
                bypassThrottle = bypassThrottle
            )
            RunLogger.log("TELEMETRY", "[$triggerType] ${res.message}")
            if (showToast) {
                mainHandler.post {
                    Toast.makeText(this@MonitorForegroundService, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showAudioRationaleIfNeeded(detail: String) {
        if (audioRationaleShownThisSession) return
        audioRationaleShownThisSession = true
        reportBugAsync(BugReportPayload.TRIGGER_AUDIO_MUTE_FAILED, detail)
        val profile = DeviceProfileDetector.detectLocal()
        mainHandler.post {
            AudioPermissionRationaleDialog.show(
                context = this,
                romType = profile.romType,
                reasonDetail = detail,
                asOverlay = true,
                onOpenSoundSettings = {
                    val intent = Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { startActivity(intent) }
                },
                onDismissKeepSound = {
                    RunLogger.log("AUDIO", "用户选择暂不授权静音，保持有声运行")
                }
            )
        }
    }

    private suspend fun runMonitorLoop(
        cfg: ConfigSnapshot,
        sm: DramaWatchStateMachine,
        targetW: Int,
        targetH: Int
    ) {
        val parserConfig = cfg.toParserConfig()
        val dm = resources.displayMetrics
        var needFullScreenOcrNext = false
        var lastIdleOcrLogMs = 0L
        var consecutiveCaptureFails = 0

        while (scope.isActive && sm.state != WatchState.IDLE && sm.state != WatchState.PAUSED_ALERT) {
            // Query focus BEFORE screenshot/OCR in foreground mode so we never OCR our own app.
            val currentFocus = if (activeEngine == ActiveEngine.ACCESSIBILITY) {
                DramaAccessibilityService.getInstance()?.queryCurrentFocus().orEmpty()
            } else if (!isBackgroundModeActive) {
                shizuku.queryFocusComponent()
            } else if (activeDisplayId > Display.DEFAULT_DISPLAY) {
                shizuku.listMiniProgramTasks().firstOrNull { it.displayId == activeDisplayId }?.component.orEmpty()
            } else {
                baselineFocus
            }
            lastFocusSeen = currentFocus
            if (baselineFocus.isBlank() && !isBackgroundModeActive &&
                (currentFocus.contains("AppBrandUI", ignoreCase = true) ||
                    (currentFocus.startsWith("com.tencent.mm") && !currentFocus.contains("LauncherUI")))
            ) {
                baselineFocus = currentFocus
                RunLogger.log("ENGINE", "已自动锁定目标小程序焦点: $baselineFocus")
            }

            val inOwnApp = !isBackgroundModeActive &&
                currentFocus.isNotBlank() &&
                currentFocus.startsWith(packageName)
            val standingByAway = !isBackgroundModeActive &&
                sm.state == WatchState.STANDBY_OUT_OF_APP &&
                baselineFocus.isNotBlank() &&
                currentFocus.isNotBlank() &&
                !currentFocus.equals(baselineFocus, ignoreCase = true)

            val nowLoopMs: Long
            val obs: com.autorefresh.drama.vision.FrameObservation
            var frameStatic = false
            var terminalFound = false
            var swipeW = targetW
            var swipeH = targetH

            if (inOwnApp || standingByAway) {
                nowLoopMs = System.currentTimeMillis()
                obs = com.autorefresh.drama.vision.FrameObservation()
            } else if (activeEngine == ActiveEngine.ACCESSIBILITY) {
                val a11y = DramaAccessibilityService.getInstance()
                if (a11y == null) {
                    lastErrorMsg = "无障碍服务已断开"
                    alertUser("无障碍服务已断开，请重新开启后继续")
                    stopMonitoring(pullBack = false)
                    break
                }
                val screenBmp = a11y.captureScreenBitmap()
                if (screenBmp == null) {
                    consecutiveCaptureFails++
                    lastErrorMsg = "无障碍取帧失败 (连续第${consecutiveCaptureFails}次)"
                    RunLogger.log("CAPTURE", "$lastErrorMsg，等待重试")
                    if (consecutiveCaptureFails == 5) {
                        reportBugAsync(BugReportPayload.TRIGGER_CAPTURE_FAILED, lastErrorMsg)
                    }
                    delay(1200L)
                    continue
                }
                consecutiveCaptureFails = 0

                val bottomLuma: Float
                val bottomLines: List<com.autorefresh.drama.vision.OcrLine>
                try {
                    swipeW = screenBmp.width
                    swipeH = screenBmp.height
                    val excl = pill.getScreenRect()
                    val bottomBmp = FrameRegionExtractor.cropRegionFromBitmap(
                        source = screenBmp,
                        topRatio = FrameRegionExtractor.BOTTOM_ROI_TOP_RATIO,
                        heightRatio = FrameRegionExtractor.BOTTOM_ROI_HEIGHT_RATIO,
                        sampleSize = 1,
                        exclusionRectScreen = excl,
                        screenWidth = swipeW,
                        screenHeight = swipeH
                    )
                    val videoBmp = FrameRegionExtractor.cropRegionFromBitmap(
                        source = screenBmp,
                        topRatio = FrameRegionExtractor.VIDEO_THUMB_TOP_RATIO,
                        heightRatio = FrameRegionExtractor.VIDEO_THUMB_HEIGHT_RATIO,
                        sampleSize = 8,
                        exclusionRectScreen = excl,
                        screenWidth = swipeW,
                        screenHeight = swipeH
                    )
                    if (videoBmp != null) {
                        val curr = FrameRegionExtractor.extractLumaArray(videoBmp)
                        val prev = prevLuma
                        if (prev != null && prev.size == curr.size) {
                            val mad = FrameDiffDetector.computeMad(prev, curr)
                            frameStatic = FrameDiffDetector.isFrameStatic(mad)
                        }
                        prevLuma = curr
                        videoBmp.recycle()
                    }
                    bottomLuma = bottomBmp?.let { FrameRegionExtractor.computeBottomBarLuma(it) } ?: 255f
                    bottomLines = if (bottomBmp != null) {
                        try {
                            ocrEngine.recognizeLines(
                                bottomBmp,
                                FrameRegionExtractor.BOTTOM_ROI_TOP_RATIO,
                                FrameRegionExtractor.BOTTOM_ROI_HEIGHT_RATIO
                            )
                        } finally {
                            bottomBmp.recycle()
                        }
                    } else {
                        emptyList()
                    }
                    if (needFullScreenOcrNext) {
                        needFullScreenOcrNext = false
                        val fullBmp = FrameRegionExtractor.scaleDownBitmap(screenBmp, sampleSize = 2)
                        if (fullBmp != null) {
                            try {
                                val fullLines = ocrEngine.recognizeLines(fullBmp, 0f, 1f)
                                terminalFound = com.autorefresh.drama.vision.AdTextParser.parseTerminalPopup(fullLines, parserConfig)
                            } finally {
                                fullBmp.recycle()
                            }
                        }
                    }
                } finally {
                    screenBmp.recycle()
                }

                obs = com.autorefresh.drama.vision.AdTextParser.parseBottomRoi(bottomLines, bottomLuma, parserConfig)
                nowLoopMs = System.currentTimeMillis()
                lastOcrSummary = obs.matchedSummary
                lastBottomOcrHint = obs.rawBottomTexts.joinToString(" | ")
                if (obs.matchedSummary.isNotBlank()) {
                    RunLogger.log("OCR", "${obs.matchedSummary} (a11y, luma=${bottomLuma.toInt()}, ${swipeW}x${swipeH})")
                } else if (nowLoopMs - lastIdleOcrLogMs >= 3000L) {
                    lastIdleOcrLogMs = nowLoopMs
                    RunLogger.log("OCR", "无规则命中 (a11y, luma=${bottomLuma.toInt()}) 底部=${lastBottomOcrHint.take(120)}")
                }
            } else {
                val pngBytes = if (isBackgroundModeActive && activeDisplayId > Display.DEFAULT_DISPLAY) {
                    shizuku.captureVirtualDisplayPng()
                } else {
                    shizuku.captureMainScreenPng()
                }

                if (pngBytes == null) {
                    consecutiveCaptureFails++
                    lastErrorMsg = "取帧失败 (连续第${consecutiveCaptureFails}次)"
                    RunLogger.log("CAPTURE", "$lastErrorMsg，等待重试")
                    if (consecutiveCaptureFails == 5) {
                        reportBugAsync(BugReportPayload.TRIGGER_CAPTURE_FAILED, lastErrorMsg)
                    }
                    delay(1200L)
                    continue
                }
                consecutiveCaptureFails = 0

                // Always use real PNG pixel dimensions for swipe coordinates (avoids Xiaomi nav-bar height mismatch)
                val (realW, realH) = FrameRegionExtractor.decodeBounds(pngBytes)
                swipeW = if (realW > 0) realW else targetW
                swipeH = if (realH > 0) realH else targetH

                val excl = if (!isBackgroundModeActive) pill.getScreenRect() else null
                val bottomBmp = FrameRegionExtractor.decodeRegion(
                    pngBytes = pngBytes,
                    topRatio = FrameRegionExtractor.BOTTOM_ROI_TOP_RATIO,
                    heightRatio = FrameRegionExtractor.BOTTOM_ROI_HEIGHT_RATIO,
                    sampleSize = 1,
                    exclusionRectScreen = excl,
                    screenWidth = dm.widthPixels,
                    screenHeight = dm.heightPixels
                )
                val videoBmp = FrameRegionExtractor.decodeRegion(
                    pngBytes = pngBytes,
                    topRatio = FrameRegionExtractor.VIDEO_THUMB_TOP_RATIO,
                    heightRatio = FrameRegionExtractor.VIDEO_THUMB_HEIGHT_RATIO,
                    sampleSize = 8,
                    exclusionRectScreen = excl,
                    screenWidth = dm.widthPixels,
                    screenHeight = dm.heightPixels
                )

                if (videoBmp != null) {
                    val curr = FrameRegionExtractor.extractLumaArray(videoBmp)
                    val prev = prevLuma
                    if (prev != null && prev.size == curr.size) {
                        val mad = FrameDiffDetector.computeMad(prev, curr)
                        frameStatic = FrameDiffDetector.isFrameStatic(mad)
                    }
                    prevLuma = curr
                    videoBmp.recycle()
                }

                val bottomLuma = bottomBmp?.let { FrameRegionExtractor.computeBottomBarLuma(it) } ?: 255f
                val bottomLines = if (bottomBmp != null) {
                    try {
                        ocrEngine.recognizeLines(
                            bottomBmp,
                            FrameRegionExtractor.BOTTOM_ROI_TOP_RATIO,
                            FrameRegionExtractor.BOTTOM_ROI_HEIGHT_RATIO
                        )
                    } finally {
                        bottomBmp.recycle()
                    }
                } else {
                    emptyList()
                }

                if (needFullScreenOcrNext) {
                    needFullScreenOcrNext = false
                    val fullBmp = FrameRegionExtractor.decodeFullBitmap(pngBytes, sampleSize = 2)
                    if (fullBmp != null) {
                        try {
                            val fullLines = ocrEngine.recognizeLines(fullBmp, 0f, 1f)
                            terminalFound = com.autorefresh.drama.vision.AdTextParser.parseTerminalPopup(fullLines, parserConfig)
                        } finally {
                            fullBmp.recycle()
                        }
                    }
                }

                obs = com.autorefresh.drama.vision.AdTextParser.parseBottomRoi(bottomLines, bottomLuma, parserConfig)
                nowLoopMs = System.currentTimeMillis()
                lastOcrSummary = obs.matchedSummary
                lastBottomOcrHint = obs.rawBottomTexts.joinToString(" | ")
                if (obs.matchedSummary.isNotBlank()) {
                    RunLogger.log("OCR", "${obs.matchedSummary} (luma=${bottomLuma.toInt()}, ${swipeW}x${swipeH})")
                } else if (nowLoopMs - lastIdleOcrLogMs >= 3000L) {
                    lastIdleOcrLogMs = nowLoopMs
                    RunLogger.log("OCR", "无规则命中 (luma=${bottomLuma.toInt()}) 底部=${lastBottomOcrHint.take(120)}")
                }
            }

            val action = sm.onTick(
                MachineInput(
                    nowMs = nowLoopMs,
                    observation = obs,
                    currentFocus = currentFocus,
                    baselineFocus = baselineFocus,
                    frameStatic = frameStatic,
                    fullScreenTerminalDetected = terminalFound,
                    isBackgroundMode = isBackgroundModeActive,
                    batteryPercent = readBatteryPercent()
                )
            )

            val snap = sm.snapshot()
            val prefix = if (isBackgroundModeActive) "后台·" else ""
            val pillLabel = prefix + snap.statusText
            val dotColor = when (snap.state) {
                WatchState.WATCHING_DRAMA -> R.color.status_pass
                WatchState.AD_COUNTDOWN, WatchState.AD_READY_TO_SWIPE, WatchState.VERIFYING_SWIPE -> R.color.status_warn
                WatchState.PAUSED_ALERT -> R.color.status_fail
                else -> R.color.status_idle
            }
            pill.updateStatus(pillLabel, dotColor)
            updateNotification("$pillLabel · 已跳过 ${snap.skippedAdsCount} 次广告")
            _uiState.value = ServiceUiState(
                running = snap.state != WatchState.IDLE && snap.state != WatchState.PAUSED_ALERT,
                statusText = pillLabel,
                skippedAdsCount = snap.skippedAdsCount,
                currentEpisode = snap.currentEpisode,
                backgroundDisplayId = if (isBackgroundModeActive) activeDisplayId else Display.INVALID_DISPLAY,
                mutedMiniProgramLabel = mutedLabel,
                mutedPid = mutedPid,
                baselineFocus = baselineFocus,
                lastFocus = lastFocusSeen,
                lastOcrSummary = lastOcrSummary,
                lastBottomOcrHint = lastBottomOcrHint,
                lastError = lastErrorMsg,
                activeEngineLabel = activeEngine.displayName
            )

            val nextDelay = when (action) {
                is MachineAction.None -> action.nextPollMs
                is MachineAction.SwipeUp -> {
                    val traj = SwipePlanner.planSwipe(swipeW, swipeH, action.retryAttempt)
                    if (activeEngine == ActiveEngine.ACCESSIBILITY) {
                        val res = DramaAccessibilityService.getInstance()
                            ?.dispatchSwipe(traj.x1, traj.y1, traj.x2, traj.y2, traj.durationMs)
                            ?: SwipeDispatchResult(false, "a11y_service_null")
                        RunLogger.log("ACTION", "上滑(a11y, #${action.retryAttempt}, ${swipeW}x${swipeH}): (${traj.x1},${traj.y1})→(${traj.x2},${traj.y2}) ${traj.durationMs}ms | ${res.detail} | ${action.reason}")
                        if (!res.ok) {
                            lastErrorMsg = res.detail
                            RunLogger.log("ERROR", "无障碍上滑失败: $lastErrorMsg")
                            reportBugAsync(BugReportPayload.TRIGGER_SWIPE_FAILED, lastErrorMsg)
                        }
                    } else {
                        val r = shizuku.swipe(activeDisplayId, traj.x1, traj.y1, traj.x2, traj.y2, traj.durationMs)
                        val methodInfo = r.stdout.ifBlank { "exit=${r.exitCode}" }
                        RunLogger.log("ACTION", "上滑(d=$activeDisplayId, #${action.retryAttempt}, ${swipeW}x${swipeH}): (${traj.x1},${traj.y1})→(${traj.x2},${traj.y2}) ${traj.durationMs}ms | $methodInfo | ${action.reason}")
                        if (!r.ok) {
                            lastErrorMsg = "exit=${r.exitCode} ${r.stderr.ifBlank { r.stdout }}"
                            RunLogger.log("ERROR", "上滑失败: $lastErrorMsg")
                            reportBugAsync(BugReportPayload.TRIGGER_SWIPE_FAILED, lastErrorMsg)
                        }
                    }
                    action.nextPollMs
                }
                is MachineAction.PressBack -> {
                    if (activeEngine == ActiveEngine.ACCESSIBILITY) {
                        RunLogger.log("ACTION", "返回恢复(a11y, 第${action.attempt}次): ${action.reason}")
                        DramaAccessibilityService.getInstance()?.pressBack()
                    } else {
                        RunLogger.log("ACTION", "返回恢复(d=$activeDisplayId, 第${action.attempt}次): ${action.reason}")
                        shizuku.pressBack(activeDisplayId)
                    }
                    action.nextPollMs
                }
                is MachineAction.RequestFullScreenOcr -> {
                    needFullScreenOcrNext = true
                    RunLogger.log("STUCK", "触发全屏 OCR 排查完结/付费弹窗")
                    action.nextPollMs
                }
                is MachineAction.PauseAndAlert -> {
                    lastErrorMsg = action.reason
                    val trigger = when {
                        action.reason.contains("上滑未离开") -> BugReportPayload.TRIGGER_SWIPE_INEFFECTIVE
                        action.reason.contains("返回未回到") -> BugReportPayload.TRIGGER_BACK_RECOVERY_FAILED
                        action.reason.contains("静止") -> BugReportPayload.TRIGGER_STUCK_PAUSED
                        else -> null
                    }
                    if (trigger != null) {
                        reportBugAsync(trigger, action.reason)
                    }
                    alertUser(action.reason)
                    stopMonitoring(pullBack = false)
                    break
                }
            }
            delay(nextDelay)
        }
    }

    private fun stopMonitoring(pullBack: Boolean) {
        loopJob?.cancel()
        loopJob = null
        machine?.stop()
        machine = null
        prevLuma = null

        val pidToRestore = mutedPid
        val shouldTearDownVd = pullBack && (isBackgroundModeActive || activeDisplayId > Display.DEFAULT_DISPLAY)
        val tid = hostedTaskId

        if (pidToRestore > 0 || shouldTearDownVd || (activeEngine == ActiveEngine.SHIZUKU && isBackgroundModeActive)) {
            scope.launch {
                if (pidToRestore > 0) {
                    shizuku.setTargetPidMuted(pidToRestore, muted = false, strongGuard = false)
                    RunLogger.log("AUDIO", "已恢复「$mutedLabel」(pid=$pidToRestore)音量")
                    mutedPid = -1
                    mutedLabel = ""
                }
                shizuku.setAudioFocusIgnored("com.tencent.mm", false)
                if (shouldTearDownVd) {
                    if (tid > 0) {
                        shizuku.moveTaskToDisplay(tid, Display.DEFAULT_DISPLAY)
                    }
                    shizuku.destroyVirtualDisplay()
                    RunLogger.log("VD", "已拉回小程序并释放后台虚拟屏")
                    activeDisplayId = Display.DEFAULT_DISPLAY
                    hostedTaskId = -1
                    isBackgroundModeActive = false
                }
            }
        }

        releaseWakeLock()
        pill.updateStatus("待机 · 点按启停", R.color.status_idle)
        updateNotification("已停止")
        _uiState.value = _uiState.value.copy(running = false, statusText = "待机")
    }

    private fun pullBackAndStop() {
        stopMonitoring(pullBack = true)
    }

    private fun showPillMenu() {
        mainHandler.post {
            val items = mutableListOf(
                if (loopJob?.isActive == true) "暂停监控" else "开始监控",
                "单次采样 OCR 诊断",
                "一键上报本次异常日志",
                "后台窥屏快照预览",
                "将当前小程序加入静音名单",
                "拉回小程序到主屏并停止",
                "打开纯黑 AMOLED 省电页",
                "打开主界面",
                "隐藏悬浮胶囊并退出"
            )
            val dlg = AlertDialog.Builder(this)
                .setTitle("短剧助手快捷菜单")
                .setItems(items.toTypedArray()) { d, which ->
                    d.dismiss()
                    when (which) {
                        0 -> if (loopJob?.isActive == true) stopMonitoring(false) else startMonitoring()
                        1 -> runOneShotOcrDiagnostic()
                        2 -> reportBugAsync(BugReportPayload.TRIGGER_USER_MANUAL_REPORT, lastErrorMsg.ifBlank { "用户手动上报异常日志" }, bypassThrottle = true, showToast = true)
                        3 -> showVirtualDisplayPeek()
                        4 -> bindCurrentMiniProgramToMuteList()
                        5 -> pullBackAndStop()
                        6 -> startActivity(Intent(this, BlackSaverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        7 -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        8 -> {
                            stopMonitoring(pullBack = true)
                            pill.hide()
                            stopSelf()
                        }
                    }
                }
                .create()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            dlg.window?.setType(type)
            runCatching { dlg.show() }
        }
    }

    private fun bindCurrentMiniProgramToMuteList() {
        scope.launch {
            if (!shizuku.ensureConnected(4000L)) {
                mainHandler.post { Toast.makeText(this@MonitorForegroundService, "单小程序独立静音需 Shizuku 后台模式", Toast.LENGTH_SHORT).show() }
                return@launch
            }
            val tasks = shizuku.listMiniProgramTasks()
            val target = MiniProgramMatcher.findActiveMiniProgramOnDisplay(tasks, activeDisplayId)
                ?: tasks.firstOrNull { it.isIsolatedAppBrandProcess }
            val label = target?.label?.trim().orEmpty()
            if (label.isEmpty()) {
                mainHandler.post { Toast.makeText(this@MonitorForegroundService, "未检测到正在运行的小程序标题", Toast.LENGTH_SHORT).show() }
                return@launch
            }
            configStore.addMuteTarget(label)
            RunLogger.log("AUDIO", "已将「$label」加入静音名单")
            mainHandler.post { Toast.makeText(this@MonitorForegroundService, "已加入静音名单：$label", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun runOneShotOcrDiagnostic() {
        scope.launch {
            val useA11y = !isBackgroundModeActive &&
                DramaAccessibilityService.isConnected() &&
                AccessibilityHelper.supportsNativeScreenshot()
            val bmp: android.graphics.Bitmap?
            val srcTag: String
            if (useA11y) {
                srcTag = "a11y"
                val screenBmp = DramaAccessibilityService.getInstance()?.captureScreenBitmap()
                if (screenBmp == null) {
                    RunLogger.log("DIAG", "无障碍截图失败")
                    return@launch
                }
                bmp = try {
                    FrameRegionExtractor.cropRegionFromBitmap(screenBmp, 0.72f, 0.28f, 1)
                } finally {
                    screenBmp.recycle()
                }
            } else {
                srcTag = "shizuku"
                if (!shizuku.ensureConnected(4000L)) {
                    RunLogger.log("DIAG", "请先开启免 Shizuku 无障碍服务或连接 Shizuku")
                    return@launch
                }
                val bytes = if (isBackgroundModeActive && activeDisplayId > Display.DEFAULT_DISPLAY) {
                    shizuku.captureVirtualDisplayPng()
                } else {
                    shizuku.captureMainScreenPng()
                }
                if (bytes == null) {
                    RunLogger.log("DIAG", "截图失败")
                    return@launch
                }
                bmp = FrameRegionExtractor.decodeRegion(bytes, 0.72f, 0.28f, 1)
            }
            if (bmp == null) return@launch
            val luma = FrameRegionExtractor.computeBottomBarLuma(bmp)
            val lines = try {
                ocrEngine.recognizeLines(bmp, 0.72f, 0.28f)
            } finally {
                bmp.recycle()
            }
            val obs = com.autorefresh.drama.vision.AdTextParser.parseBottomRoi(lines, luma, configStore.load().toParserConfig())
            RunLogger.log("DIAG", "[$srcTag] 底部亮度=${luma.toInt()} | 命中=${obs.matchedSummary} | 原文=${lines.joinToString(" / ") { "${it.text}(y=${"%.2f".format(it.centerYRatio)})" }}")
            mainHandler.post { Toast.makeText(this@MonitorForegroundService, "诊断完成，已写入主界面日志", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun showAccessibilityGuideOverlay(reason: String) {
        mainHandler.post {
            val profile = DeviceProfileDetector.detectLocal()
            val state = AccessibilityHelper.getState(this)
            val guide = AccessibilityHelper.buildGuidanceMessage(
                romType = profile.romType,
                sdkInt = Build.VERSION.SDK_INT,
                state = state
            )
            val builder = AlertDialog.Builder(this)
                .setTitle("需要开启无障碍服务（免 Shizuku）")
                .setMessage("$reason\n\n$guide")
                .setPositiveButton("去开启无障碍") { d, _ ->
                    d.dismiss()
                    AccessibilityHelper.openAccessibilitySettings(this)
                }
                .setNegativeButton("取消") { d, _ -> d.dismiss() }
            if (AccessibilityHelper.needsRestrictedSettingsHint()) {
                builder.setNeutralButton("先去允许受限设置") { d, _ ->
                    d.dismiss()
                    AccessibilityHelper.openAppDetails(this)
                    Toast.makeText(this, "点右上角 ⋮ → 允许受限设置，再返回开启无障碍", Toast.LENGTH_LONG).show()
                }
            }
            val dlg = builder.create()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            dlg.window?.setType(type)
            runCatching { dlg.show() }
        }
    }

    private fun showVirtualDisplayPeek() {
        scope.launch {
            if (!isBackgroundModeActive || activeDisplayId <= Display.DEFAULT_DISPLAY) {
                mainHandler.post { Toast.makeText(this@MonitorForegroundService, "当前不在后台虚拟屏模式", Toast.LENGTH_SHORT).show() }
                return@launch
            }
            val bytes = shizuku.captureVirtualDisplayPng() ?: return@launch
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@launch
            mainHandler.post {
                val iv = ImageView(this@MonitorForegroundService).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    setPadding(12, 12, 12, 12)
                }
                val dlg = AlertDialog.Builder(this@MonitorForegroundService)
                    .setTitle("后台虚拟屏 #$activeDisplayId 窥屏快照")
                    .setView(iv)
                    .setPositiveButton("关闭") { d, _ -> d.dismiss(); bmp.recycle() }
                    .setNeutralButton("拉回主屏") { d, _ -> d.dismiss(); bmp.recycle(); pullBackAndStop() }
                    .create()
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                dlg.window?.setType(type)
                runCatching { dlg.show() }
            }
        }
    }

    private fun normalizeComponent(raw: String): String {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash <= 0 || slash >= s.length - 1) return s
        val pkg = s.substring(0, slash)
        val cls = s.substring(slash + 1)
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else s
    }

    private fun getPhysicalDisplaySize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun readBatteryPercent(): Int {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) (level * 100 / scale) else 100
    }

    private fun alertUser(message: String) {
        RunLogger.log("ALERT", message)
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(300L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    @Suppress("DEPRECATION")
                    v?.vibrate(300L)
                }
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoRefreshDrama:WatchLock").apply {
            setReferenceCounted(false)
            acquire(2 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, MonitorForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pullIntent = PendingIntent.getService(
            this, 2, Intent(this, MonitorForegroundService::class.java).setAction(ACTION_PULLBACK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)
            .addAction(0, getString(R.string.notif_action_pullback), pullIntent)
            .build()
    }

    private fun startForegroundSafe(text: String) {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_ID, buildNotification(text))
    }
}
