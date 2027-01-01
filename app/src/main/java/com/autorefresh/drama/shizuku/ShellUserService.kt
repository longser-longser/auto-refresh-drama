package com.autorefresh.drama.shizuku

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (uid 2000).
 *
 * HARD INVARIANTS:
 * - Never calls AudioManager.setStreamVolume or adjustStreamVolume.
 * - Mutes strictly by clientPid == targetPid && usage == AudioAttributes.USAGE_MEDIA.
 * - Never writes screenshots to flash storage; streams via ParcelFileDescriptor pipe.
 * - Cleans up VirtualDisplay, audio muting, and audio focus appops on destroy().
 */
@Keep
class ShellUserService : IShellService.Stub {

    private var appContext: Context? = null

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile
    private var currentVirtualDisplayId: Int = Display.INVALID_DISPLAY
    @Volatile
    private var currentVirtualTier: String = "NONE"
    @Volatile
    private var hostedTaskId: Int = -1
    private val latestVirtualBitmap = AtomicReference<Bitmap?>(null)
    @Volatile
    private var virtualFrameCount: Long = 0L

    private val mutedPids = ConcurrentHashMap<Int, Boolean>() // pid -> strongGuard
    private var audioCallback: AudioManager.AudioPlaybackCallback? = null
    private val guardScheduler = Executors.newSingleThreadScheduledExecutor()
    private var guardFuture: ScheduledFuture<*>? = null
    @Volatile
    private var audioFocusIgnoredPkg: String? = null

    @Keep
    constructor() : super()

    @Keep
    constructor(context: Context) : super() {
        this.appContext = context.applicationContext ?: context
    }

    override fun destroy() {
        runCatching {
            // 1. Restore muted PIDs
            for (pid in mutedPids.keys.toList()) {
                applyVolumeForPid(pid, 1.0f)
            }
            mutedPids.clear()
            stopGuardLoop()
            unregisterAudioCallback()

            // 2. Restore audio focus appop if modified
            audioFocusIgnoredPkg?.let { pkg ->
                execShell(arrayOf("/system/bin/cmd", "appops", "set", pkg, "TAKE_AUDIO_FOCUS", "allow"))
                audioFocusIgnoredPkg = null
            }

            // 3. Return hosted task to main display & tear down virtual display
            destroyVirtualDisplayInternal()
            guardScheduler.shutdownNow()
        }
        exitProcess(0)
    }

    override fun ping(): String {
        val obj = JSONObject()
        obj.put("ok", true)
        obj.put("uid", android.os.Process.myUid())
        obj.put("pid", android.os.Process.myPid())
        obj.put("sdk", Build.VERSION.SDK_INT)
        obj.put("virtualDisplayId", currentVirtualDisplayId)
        obj.put("virtualTier", currentVirtualTier)
        obj.put("virtualFrames", virtualFrameCount)
        return obj.toString()
    }

    override fun captureMainScreenToFd(outFd: ParcelFileDescriptor?): Int {
        if (outFd == null) return -1
        var process: Process? = null
        return try {
            ParcelFileDescriptor.AutoCloseOutputStream(outFd).use { out ->
                process = ProcessBuilder("/system/bin/screencap", "-p")
                    .redirectErrorStream(false)
                    .start()
                val p = process!!
                p.inputStream.use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
                p.waitFor()
            }
        } catch (e: IOException) {
            runCatching { outFd.close() }
            -2
        } catch (e: Exception) {
            runCatching { outFd.close() }
            -3
        } finally {
            runCatching { process?.destroy() }
        }
    }

    override fun captureVirtualDisplayToFd(outFd: ParcelFileDescriptor?): Int {
        if (outFd == null) return -1
        val bmp = latestVirtualBitmap.get()
        return try {
            ParcelFileDescriptor.AutoCloseOutputStream(outFd).use { out ->
                if (bmp == null || bmp.isRecycled) {
                    return -4
                }
                val copy = synchronized(latestVirtualBitmap) {
                    if (bmp.isRecycled) null else bmp.copy(Bitmap.Config.ARGB_8888, false)
                } ?: return -4
                try {
                    val ok = copy.compress(Bitmap.CompressFormat.PNG, 90, out)
                    out.flush()
                    if (ok) 0 else -5
                } finally {
                    copy.recycle()
                }
            }
        } catch (e: Exception) {
            runCatching { outFd.close() }
            -6
        }
    }

    override fun swipeOnDisplay(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): String {
        val motionRes = injectSmoothFingerSwipe(displayId, x1, y1, x2, y2, durationMs)
        if (motionRes.optBoolean("ok") || motionRes.optBoolean("securityBlocked")) {
            return motionRes.toString()
        }
        val args = if (displayId > Display.DEFAULT_DISPLAY) {
            arrayOf(
                "/system/bin/input", "-d", displayId.toString(),
                "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), durationMs.toString()
            )
        } else {
            arrayOf(
                "/system/bin/input",
                "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), durationMs.toString()
            )
        }
        val fallback = execShellJson(args)
        val note = "method=shell_input_fallback (${motionRes.optString("stderr").take(80)})"
        val prev = fallback.optString("stdout")
        fallback.put("stdout", if (prev.isBlank()) note else "$prev | $note")
        return fallback.toString()
    }

    private fun injectSmoothFingerSwipe(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): JSONObject {
        val resp = JSONObject()
        val (injector, method, label) = resolveInputInjector()
            ?: return resp.put("ok", false).put("exitCode", -1)
                .put("stdout", "").put("stderr", "no input injector")
                .put("securityBlocked", false)

        val setDisplayIdMethod = runCatching {
            MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        }.getOrNull()
        val deviceId = findTouchscreenDeviceId()

        val prop = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val props = arrayOf(prop)
        val coord = MotionEvent.PointerCoords().apply {
            pressure = 1.0f
            size = 0.08f
            touchMajor = 18.0f
            touchMinor = 16.0f
        }
        val coords = arrayOf(coord)

        val dur = durationMs.coerceIn(140, 1200)
        val stepMs = 10L
        val steps = (dur / stepMs).toInt().coerceIn(14, 90)
        val downTime = SystemClock.uptimeMillis()

        fun dispatchPoint(action: Int, x: Float, y: Float, pressure: Float, eventTime: Long): Boolean {
            coord.x = x
            coord.y = y
            coord.pressure = pressure
            coord.size = if (pressure > 0f) 0.08f else 0f
            coord.touchMajor = if (pressure > 0f) 18.0f else 0f
            coord.touchMinor = if (pressure > 0f) 16.0f else 0f
            val ev = MotionEvent.obtain(
                downTime,
                eventTime,
                action,
                1,
                props,
                coords,
                0,
                0,
                1.0f,
                1.0f,
                deviceId,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            return try {
                if (displayId > Display.DEFAULT_DISPLAY && setDisplayIdMethod != null) {
                    runCatching { setDisplayIdMethod.invoke(ev, displayId) }
                }
                (method.invoke(injector, ev, 0) as? Boolean) == true
            } finally {
                ev.recycle()
            }
        }

        return try {
            if (!dispatchPoint(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat(), 1.0f, downTime)) {
                return resp.put("ok", false).put("exitCode", -1)
                    .put("stdout", "").put("stderr", "$label ACTION_DOWN returned false")
                    .put("securityBlocked", false)
            }
            for (i in 1 until steps) {
                Thread.sleep(stepMs)
                val t = i.toFloat() / steps.toFloat()
                val progress = 0.20f * t + 0.80f * Math.pow(t.toDouble(), 1.25).toFloat()
                val wobble = Math.sin(Math.PI * t).toFloat() * 6f
                val cx = x1 + (x2 - x1) * progress + wobble
                val cy = y1 + (y2 - y1) * progress
                dispatchPoint(MotionEvent.ACTION_MOVE, cx, cy, 1.0f, SystemClock.uptimeMillis())
            }
            Thread.sleep(stepMs)
            val upOk = dispatchPoint(MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat(), 0.0f, SystemClock.uptimeMillis())
            resp.put("ok", upOk)
                .put("exitCode", if (upOk) 0 else -1)
                .put("stdout", "method=$label dev=$deviceId steps=$steps")
                .put("stderr", if (upOk) "" else "$label ACTION_UP returned false")
                .put("securityBlocked", false)
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            val msg = "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
            val sec = msg.contains("SecurityException", ignoreCase = true) ||
                msg.contains("INJECT_EVENTS", ignoreCase = true)
            resp.put("ok", false)
                .put("exitCode", -1)
                .put("stdout", "")
                .put("stderr", msg)
                .put("securityBlocked", sec)
        }
    }

    private fun resolveInputInjector(): Triple<Any, Method, String>? {
        runCatching {
            val cls = Class.forName("android.hardware.input.InputManagerGlobal")
            val inst = cls.getMethod("getInstance").invoke(null) ?: return@runCatching null
            val m = cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            Triple(inst, m, "InputManagerGlobal")
        }.getOrNull()?.let { return it }

        runCatching {
            val cls = Class.forName("android.hardware.input.InputManager")
            val inst = cls.getMethod("getInstance").invoke(null) ?: return@runCatching null
            val m = cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            Triple(inst, m, "InputManager")
        }.getOrNull()?.let { return it }

        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "input") as? IBinder
                ?: return@runCatching null
            val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
            val inst = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return@runCatching null
            val m = inst.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            Triple(inst, m, "IInputManager")
        }.getOrNull()?.let { return it }

        return null
    }

    private fun findTouchscreenDeviceId(): Int {
        return runCatching {
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                if (!dev.isVirtual && (dev.sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) {
                    return@runCatching id
                }
            }
            0
        }.getOrDefault(0)
    }

    override fun tapOnDisplay(displayId: Int, x: Int, y: Int): String {
        val args = if (displayId > Display.DEFAULT_DISPLAY) {
            arrayOf("/system/bin/input", "-d", displayId.toString(), "tap", x.toString(), y.toString())
        } else {
            arrayOf("/system/bin/input", "tap", x.toString(), y.toString())
        }
        return execShellJson(args).toString()
    }

    override fun keyEventOnDisplay(displayId: Int, keyCode: Int): String {
        val args = if (displayId > Display.DEFAULT_DISPLAY) {
            arrayOf("/system/bin/input", "-d", displayId.toString(), "keyevent", keyCode.toString())
        } else {
            arrayOf("/system/bin/input", "keyevent", keyCode.toString())
        }
        return execShellJson(args).toString()
    }

    override fun getCurrentFocus(): String {
        val winOut = execShell(arrayOf("/system/bin/dumpsys", "window", "displays"))
        val regexList = listOf(
            Regex("""mCurrentFocus=Window\{[^}]*\s+(\S+/\S+)\}"""),
            Regex("""mFocusedApp=ActivityRecord\{[^}]*\s+(\S+/\S+)""")
        )
        for (r in regexList) {
            val m = r.find(winOut.stdout)
            if (m != null) return m.groupValues[1]
        }
        val actOut = execShell(arrayOf("/system/bin/dumpsys", "activity", "activities"))
        val topRegex = Regex("""topResumedActivity=ActivityRecord\{[^}]*\s+(\S+/\S+)""")
        topRegex.find(actOut.stdout)?.let { return it.groupValues[1] }
        val resumedRegex = Regex("""mResumedActivity:\s+ActivityRecord\{[^}]*\s+(\S+/\S+)""")
        resumedRegex.find(actOut.stdout)?.let { return it.groupValues[1] }
        return ""
    }

    override fun listMiniProgramTasksJson(): String {
        val result = JSONArray()
        val pidMap = readAppBrandProcessPids()
        val tasksFromBinder = queryRootTasksViaAtm()
        if (tasksFromBinder.isNotEmpty()) {
            for (t in tasksFromBinder) {
                val comp = t.optString("component")
                if (!comp.contains("AppBrandUI", ignoreCase = true) &&
                    !comp.contains("com.tencent.mm/.plugin.appbrand", ignoreCase = true)
                ) {
                    continue
                }
                val proc = t.optString("processName").ifBlank { guessAppBrandProcess(comp, pidMap) }
                val pid = pidMap[proc] ?: -1
                t.put("processName", proc)
                t.put("pid", pid)
                result.put(t)
            }
        }
        if (result.length() == 0) {
            val fallback = parseMiniProgramTasksFromDumpsys(pidMap)
            for (t in fallback) result.put(t)
        }
        return result.toString()
    }

    override fun createVirtualDisplay(width: Int, height: Int, dpi: Int, tryTrusted: Boolean): String {
        val resp = JSONObject()
        destroyVirtualDisplayInternal()
        ensureHandlerThread()

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ ir ->
            drainImageReaderFrame(ir, width, height)
        }, handler)
        imageReader = reader

        val flagsTrusted =
            (1 shl 0) or // VIRTUAL_DISPLAY_FLAG_PUBLIC
            (1 shl 3) or // VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            (1 shl 6) or // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
            (1 shl 9) or // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
            (1 shl 10) or // VIRTUAL_DISPLAY_FLAG_TRUSTED
            (1 shl 11)   // VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED

        val flagsUntrusted =
            (1 shl 0) or // VIRTUAL_DISPLAY_FLAG_PUBLIC
            (1 shl 3) or // VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            (1 shl 6) or // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
            (1 shl 9)    // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL

        val dm = getDisplayManager()
        if (dm == null) {
            reader.close()
            imageReader = null
            resp.put("ok", false)
            resp.put("tier", "TIER3_BLOCKED")
            resp.put("error", "DisplayManager unavailable")
            return resp.toString()
        }

        val attempts = if (tryTrusted) {
            listOf(
                Pair("TIER1_TRUSTED", flagsTrusted),
                Pair("TIER2_UNTRUSTED", flagsUntrusted)
            )
        } else {
            listOf(Pair("TIER2_UNTRUSTED", flagsUntrusted))
        }

        var lastError = ""
        for ((tier, flags) in attempts) {
            try {
                val vd = invokeCreateVirtualDisplay(dm, "AutoRefreshVD", width, height, dpi, reader.surface, flags)
                if (vd != null) {
                    virtualDisplay = vd
                    val id = vd.display?.displayId ?: Display.INVALID_DISPLAY
                    currentVirtualDisplayId = id
                    currentVirtualTier = tier
                    virtualFrameCount = 0L
                    resp.put("ok", id > Display.DEFAULT_DISPLAY)
                    resp.put("displayId", id)
                    resp.put("tier", tier)
                    resp.put("width", width)
                    resp.put("height", height)
                    if (lastError.isNotBlank()) {
                        resp.put("fallbackFromError", lastError)
                    }
                    return resp.toString()
                }
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                val msg = "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
                lastError = if (msg.contains("packageName", ignoreCase = true)) {
                    "$msg (opPkg=${runCatching { dm.javaClass.getDeclaredField("mContext").apply { isAccessible = true }.get(dm)?.let { (it as? Context)?.opPackageName } }.getOrNull()})"
                } else {
                    msg
                }
            }
        }

        runCatching { reader.close() }
        imageReader = null
        currentVirtualDisplayId = Display.INVALID_DISPLAY
        currentVirtualTier = "TIER3_BLOCKED"
        resp.put("ok", false)
        resp.put("tier", "TIER3_BLOCKED")
        resp.put("error", lastError.ifBlank { "createVirtualDisplay failed" })
        return resp.toString()
    }

    override fun destroyVirtualDisplay(): String {
        destroyVirtualDisplayInternal()
        return JSONObject().put("ok", true).toString()
    }

    override fun moveTaskToDisplay(taskId: Int, displayId: Int): String {
        val resp = JSONObject()
        if (taskId <= 0) {
            return resp.put("ok", false).put("error", "Invalid taskId=$taskId").toString()
        }
        // Try IActivityTaskManager.moveRootTaskToDisplay(int, int)
        try {
            val atm = getIActivityTaskManager()
            if (atm != null) {
                val m = atm.javaClass.getMethod(
                    "moveRootTaskToDisplay",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                m.invoke(atm, taskId, displayId)
                if (displayId > Display.DEFAULT_DISPLAY) {
                    hostedTaskId = taskId
                } else if (hostedTaskId == taskId) {
                    hostedTaskId = -1
                }
                return resp.put("ok", true).put("method", "IActivityTaskManager").toString()
            }
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            resp.put("atmError", "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}")
        }

        // Fallback: am display move-stack <taskId> <displayId>
        val shell = execShell(arrayOf("/system/bin/am", "display", "move-stack", taskId.toString(), displayId.toString()))
        val ok = shell.exitCode == 0 && !shell.stderr.contains("Exception", ignoreCase = true)
        if (ok) {
            if (displayId > Display.DEFAULT_DISPLAY) {
                hostedTaskId = taskId
            } else if (hostedTaskId == taskId) {
                hostedTaskId = -1
            }
        }
        resp.put("ok", ok)
        resp.put("method", "am_display_move_stack")
        resp.put("stdout", shell.stdout.trim())
        resp.put("stderr", shell.stderr.trim())
        resp.put("exitCode", shell.exitCode)
        return resp.toString()
    }

    override fun tryFreeformTask(taskId: Int): String {
        val resp = JSONObject()
        if (taskId <= 0) {
            return resp.put("ok", false).put("error", "Invalid taskId").toString()
        }
        // WINDOWING_MODE_FREEFORM = 5
        val shell = execShell(arrayOf("/system/bin/am", "task", "set-windowing-mode", taskId.toString(), "5"))
        val ok = shell.exitCode == 0 &&
            !shell.stdout.contains("Error", ignoreCase = true) &&
            !shell.stderr.contains("Exception", ignoreCase = true)
        resp.put("ok", ok)
        resp.put("stdout", shell.stdout.trim())
        resp.put("stderr", shell.stderr.trim())
        resp.put("exitCode", shell.exitCode)
        return resp.toString()
    }

    override fun setAudioFocusIgnored(pkgName: String?, ignored: Boolean): String {
        val pkg = pkgName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "empty pkg").toString()
        }
        val mode = if (ignored) "ignore" else "allow"
        val res = execShellJson(arrayOf("/system/bin/cmd", "appops", "set", pkg, "TAKE_AUDIO_FOCUS", mode))
        if (res.optBoolean("ok")) {
            audioFocusIgnoredPkg = if (ignored) pkg else null
        }
        return res.toString()
    }

    override fun setTargetPidMuted(pid: Int, muted: Boolean, strongGuard: Boolean): String {
        val resp = JSONObject()
        if (pid <= 0) {
            return resp.put("ok", false).put("error", "Invalid pid").toString()
        }
        if (muted) {
            mutedPids[pid] = strongGuard
            ensureAudioCallbackRegistered()
            if (strongGuard) {
                ensureGuardLoopRunning()
            }
            val applied = applyVolumeForPid(pid, 0.0f)
            resp.put("ok", applied.optBoolean("ok"))
            resp.put("matchedPlayers", applied.optInt("matchedPlayers"))
            resp.put("mutedPlayers", applied.optInt("mutedPlayers"))
            resp.put("error", applied.optString("error"))
            resp.put("code", applied.optString("code"))
        } else {
            mutedPids.remove(pid)
            val restored = applyVolumeForPid(pid, 1.0f)
            if (mutedPids.isEmpty()) {
                stopGuardLoop()
                unregisterAudioCallback()
            } else if (mutedPids.values.none { it }) {
                stopGuardLoop()
            }
            resp.put("ok", restored.optBoolean("ok"))
            resp.put("restoredPlayers", restored.optInt("mutedPlayers"))
        }
        return resp.toString()
    }

    override fun inspectActiveAudioStreamsJson(): String {
        val arr = JSONArray()
        val pidToName = readAllProcessNamesByPid()
        val am = getAudioManager() ?: return arr.toString()
        val configs = runCatching { getActivePlaybackConfigs(am) }.getOrDefault(emptyList())
        for (cfg in configs) {
            val obj = JSONObject()
            val cPid = invokeIntMethod(cfg, "getClientPid") ?: -1
            val cUid = invokeIntMethod(cfg, "getClientUid") ?: -1
            val piid = invokeIntMethod(cfg, "getPlayerInterfaceId") ?: -1
            val state = invokeIntMethod(cfg, "getPlayerState") ?: -1
            val usage = cfg.audioAttributes?.usage ?: -1
            val proxy = invokeMethodNoArg(cfg, "getPlayerProxy")
            obj.put("pid", cPid)
            obj.put("uid", cUid)
            obj.put("piid", piid)
            obj.put("state", state)
            obj.put("usage", usage)
            obj.put("usageName", usageName(usage))
            obj.put("processName", pidToName[cPid] ?: "")
            obj.put("hasPlayerProxy", proxy != null)
            arr.put(obj)
        }
        return arr.toString()
    }

    override fun probeAudioIsolationCapability(): String {
        val resp = JSONObject()
        val am = getAudioManager()
        if (am == null) {
            return resp.put("ok", false).put("code", "AUDIO_MANAGER_NULL")
                .put("error", "AudioManager unavailable in UserService context").toString()
        }
        try {
            val configs = getActivePlaybackConfigs(am)
            resp.put("activeConfigCount", configs.size)

            val cfgClass = AudioPlaybackConfiguration::class.java
            val getProxy = runCatching { cfgClass.getMethod("getPlayerProxy") }.getOrNull()
            if (getProxy == null) {
                return resp.put("ok", false).put("code", "NO_PLAYER_PROXY_METHOD")
                    .put("error", "AudioPlaybackConfiguration.getPlayerProxy missing").toString()
            }

            // Probe PlayerProxy class methods (1-arg or 2-arg setVolume)
            val proxyClass = Class.forName("android.media.PlayerProxy")
            val setVol1 = runCatching { proxyClass.getMethod("setVolume", Float::class.javaPrimitiveType) }.getOrNull()
            val setVol2 = runCatching {
                proxyClass.getMethod(
                    "setVolume",
                    Float::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType
                )
            }.getOrNull()

            if (setVol1 == null && setVol2 == null) {
                return resp.put("ok", false).put("code", "NO_SET_VOLUME_METHOD")
                    .put("error", "PlayerProxy.setVolume not accessible").toString()
            }

            var proxyAccessible = false
            var anyProxySeen = false
            for (cfg in configs) {
                val p = runCatching { getProxy.invoke(cfg) }.getOrNull()
                if (p != null) {
                    anyProxySeen = true
                    proxyAccessible = true
                    break
                }
            }

            resp.put("ok", true)
            resp.put("hasActiveProxy", anyProxySeen)
            resp.put("proxyAccessible", proxyAccessible)
            resp.put("setVolumeArity", if (setVol1 != null) 1 else 2)
            resp.put("code", if (anyProxySeen) "SUPPORTED_VERIFIED" else "SUPPORTED_API_NO_ACTIVE_STREAM")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            resp.put("ok", false)
            resp.put("code", cause.javaClass.simpleName)
            resp.put("error", "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}")
        }
        return resp.toString()
    }

    override fun getSystemProperty(key: String?): String {
        if (key.isNullOrBlank()) return ""
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java, String::class.java)
            (m.invoke(null, key, "") as? String).orEmpty()
        }.getOrElse {
            execShell(arrayOf("/system/bin/getprop", key)).stdout.trim()
        }
    }

    override fun grantOverlayPermission(pkgName: String?): String {
        val pkg = pkgName?.trim().orEmpty()
        if (pkg != "com.autorefresh.drama") {
            return JSONObject().put("ok", false).put("error", "only self package allowed").toString()
        }
        val first = execShellJson(arrayOf("/system/bin/cmd", "appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow"))
        if (first.optBoolean("ok")) return first.toString()
        return execShellJson(arrayOf("/system/bin/appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow")).toString()
    }

    // ---- Internal Helpers ----

    private fun destroyVirtualDisplayInternal() {
        val tid = hostedTaskId
        if (tid > 0) {
            runCatching { moveTaskToDisplay(tid, Display.DEFAULT_DISPLAY) }
            hostedTaskId = -1
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        currentVirtualDisplayId = Display.INVALID_DISPLAY
        currentVirtualTier = "NONE"

        runCatching { imageReader?.close() }
        imageReader = null

        synchronized(latestVirtualBitmap) {
            val old = latestVirtualBitmap.getAndSet(null)
            runCatching { old?.recycle() }
        }
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        handler = null
    }

    private fun ensureHandlerThread() {
        if (handlerThread == null || handlerThread?.isAlive != true) {
            handlerThread = HandlerThread("AutoRefreshVDThread").also { it.start() }
            handler = Handler(handlerThread!!.looper)
        }
    }

    /**
     * Continuously drains ImageReader buffers to prevent BufferQueue stalls.
     * Handles rowStride > width * pixelStride properly without skew/crash.
     */
    private fun drainImageReaderFrame(reader: ImageReader, width: Int, height: Int) {
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return
            val plane = image.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val bmpWidth = width + if (rowPadding > 0) rowPadding / pixelStride else 0
            val temp = Bitmap.createBitmap(bmpWidth, height, Bitmap.Config.ARGB_8888)
            temp.copyPixelsFromBuffer(buffer)
            val cropped = if (bmpWidth != width) {
                Bitmap.createBitmap(temp, 0, 0, width, height).also { temp.recycle() }
            } else {
                temp
            }
            val old = synchronized(latestVirtualBitmap) {
                latestVirtualBitmap.getAndSet(cropped)
            }
            runCatching { old?.recycle() }
            virtualFrameCount++
        } catch (_: Exception) {
            // Drain safely on transient surface resize/teardown
        } finally {
            runCatching { image?.close() }
        }
    }

    private fun getDisplayManager(): DisplayManager? {
        // ShellUserService runs under uid 2000 (com.android.shell). On Android 14/15,
        // DisplayManager.createVirtualDisplay enforces opPackageName matches calling uid.
        runCatching {
            appContext
                ?.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)
                ?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        }.getOrNull()?.let { return it }

        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            val sysCtx = thread?.javaClass?.getMethod("getSystemContext")?.invoke(thread) as? Context
            sysCtx
                ?.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)
                ?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        }.getOrNull()?.let { return it }

        return appContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    }

    private fun invokeCreateVirtualDisplay(
        dm: DisplayManager,
        name: String,
        width: Int,
        height: Int,
        dpi: Int,
        surface: android.view.Surface,
        flags: Int
    ): VirtualDisplay? {
        return dm.createVirtualDisplay(name, width, height, dpi, surface, flags)
    }

    private fun getIActivityTaskManager(): Any? {
        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)
        val binder = getService.invoke(null, "activity_task") as? IBinder ?: return null
        val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, binder)
    }

    private fun queryRootTasksViaAtm(): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        try {
            val atm = getIActivityTaskManager() ?: return out
            val m = atm.javaClass.getMethod("getAllRootTaskInfos")
            val list = m.invoke(atm) as? List<*> ?: return out
            for (item in list) {
                if (item == null) continue
                val cls = item.javaClass
                val taskId = runCatching { cls.getField("taskId").getInt(item) }.getOrDefault(-1)
                val displayId = runCatching { cls.getField("displayId").getInt(item) }.getOrDefault(0)
                val topActivity = runCatching { cls.getField("topActivity").get(item)?.toString().orEmpty() }.getOrDefault("")
                val label = runCatching {
                    val td = cls.getField("taskDescription").get(item)
                    td?.javaClass?.getMethod("getLabel")?.invoke(td)?.toString().orEmpty()
                }.getOrDefault("")
                val obj = JSONObject()
                obj.put("taskId", taskId)
                obj.put("displayId", displayId)
                obj.put("component", topActivity.replace("ComponentInfo{", "").replace("}", ""))
                obj.put("label", label)
                obj.put("processName", "")
                out.add(obj)
            }
        } catch (_: Throwable) {
            // Fallback to dumpsys parser
        }
        return out
    }

    private fun parseMiniProgramTasksFromDumpsys(pidMap: Map<String, Int>): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val dump = execShell(arrayOf("/system/bin/dumpsys", "activity", "activities")).stdout
        var currentTaskId = -1
        var currentDisplayId = 0
        var currentComp = ""
        var currentLabel = ""
        var currentProc = ""

        val taskHeader = Regex("""\* Task\{[0-9a-fA-F]+\s+#(\d+)\s+type=\S+""")
        val displayLine = Regex("""mDisplayId=(\d+)""")
        val activityLine = Regex("""ActivityRecord\{[^}]*\s+(\S+AppBrandUI\S*)""")
        val labelLine = Regex("""taskDescription:.*label="([^"]*)"""")
        val procLine = Regex("""processName=(\S+:appbrand\d*)""")

        fun flushIfMiniProgram() {
            if (currentTaskId > 0 && currentComp.contains("AppBrandUI", ignoreCase = true)) {
                val proc = currentProc.ifBlank { guessAppBrandProcess(currentComp, pidMap) }
                val obj = JSONObject()
                obj.put("taskId", currentTaskId)
                obj.put("displayId", currentDisplayId)
                obj.put("component", currentComp)
                obj.put("label", currentLabel)
                obj.put("processName", proc)
                obj.put("pid", pidMap[proc] ?: -1)
                out.add(obj)
            }
        }

        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            val th = taskHeader.find(line)
            if (th != null) {
                flushIfMiniProgram()
                currentTaskId = th.groupValues[1].toIntOrNull() ?: -1
                currentComp = ""
                currentLabel = ""
                currentProc = ""
                continue
            }
            displayLine.find(line)?.let {
                currentDisplayId = it.groupValues[1].toIntOrNull() ?: currentDisplayId
            }
            activityLine.find(line)?.let {
                if (currentComp.isBlank()) currentComp = it.groupValues[1]
            }
            labelLine.find(line)?.let {
                if (currentLabel.isBlank()) currentLabel = it.groupValues[1]
            }
            procLine.find(line)?.let {
                if (currentProc.isBlank()) currentProc = it.groupValues[1]
            }
        }
        flushIfMiniProgram()
        return out
    }

    private fun readAppBrandProcessPids(): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        val res = execShell(arrayOf("/system/bin/ps", "-A", "-o", "PID,NAME"))
        for (line in res.stdout.lineSequence()) {
            val parts = line.trim().split(Regex("""\s+"""))
            if (parts.size >= 2) {
                val pid = parts[0].toIntOrNull() ?: continue
                val name = parts[1]
                if (name.contains("com.tencent.mm:appbrand")) {
                    map[name] = pid
                }
            }
        }
        return map
    }

    private fun readAllProcessNamesByPid(): Map<Int, String> {
        val map = mutableMapOf<Int, String>()
        val res = execShell(arrayOf("/system/bin/ps", "-A", "-o", "PID,NAME"))
        for (line in res.stdout.lineSequence()) {
            val parts = line.trim().split(Regex("""\s+"""))
            if (parts.size >= 2) {
                val pid = parts[0].toIntOrNull() ?: continue
                map[pid] = parts[1]
            }
        }
        return map
    }

    private fun guessAppBrandProcess(component: String, pidMap: Map<String, Int>): String {
        val idxMatch = Regex("""AppBrandUI0?(\d+)""").find(component)
        if (idxMatch != null) {
            val candidate = "com.tencent.mm:appbrand${idxMatch.groupValues[1]}"
            if (pidMap.containsKey(candidate)) return candidate
        }
        return ""
    }

    private fun getAudioManager(): AudioManager? {
        return appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    @Suppress("UNCHECKED_CAST")
    private fun getActivePlaybackConfigs(am: AudioManager): List<AudioPlaybackConfiguration> {
        return am.activePlaybackConfigurations
    }

    /**
     * Strictly filters by clientPid == targetPid AND audioAttributes.usage == USAGE_MEDIA.
     * Explicitly NEVER touches USAGE_VOICE_COMMUNICATION, USAGE_NOTIFICATION_RINGTONE,
     * USAGE_NOTIFICATION, USAGE_ALARM, or global STREAM_MUSIC volume.
     */
    private fun applyVolumeForPid(targetPid: Int, volume: Float): JSONObject {
        val resp = JSONObject()
        val am = getAudioManager()
            ?: return resp.put("ok", false).put("code", "AUDIO_MANAGER_NULL")
                .put("error", "AudioManager unavailable").toString().let { JSONObject(it) }

        var matched = 0
        var applied = 0
        var lastError = ""
        try {
            val configs = getActivePlaybackConfigs(am)
            for (cfg in configs) {
                val cPid = invokeIntMethod(cfg, "getClientPid") ?: -1
                if (cPid != targetPid) continue
                val usage = cfg.audioAttributes?.usage ?: -1
                if (usage != AudioAttributes.USAGE_MEDIA) continue
                matched++
                val proxy = invokeMethodNoArg(cfg, "getPlayerProxy")
                if (proxy == null) {
                    lastError = "getPlayerProxy returned null"
                    continue
                }
                if (invokeSetVolume(proxy, volume)) {
                    applied++
                } else {
                    lastError = "PlayerProxy.setVolume failed"
                }
            }
            resp.put("ok", matched == 0 || applied > 0)
            resp.put("matchedPlayers", matched)
            resp.put("mutedPlayers", applied)
            if (lastError.isNotBlank()) resp.put("error", lastError)
            resp.put("code", when {
                applied > 0 -> "APPLIED"
                matched == 0 -> "NO_ACTIVE_MEDIA_TRACK"
                else -> "PROXY_BLOCKED"
            })
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            resp.put("ok", false)
            resp.put("code", cause.javaClass.simpleName)
            resp.put("error", "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}")
        }
        return resp
    }

    private fun invokeSetVolume(proxy: Any, volume: Float): Boolean {
        val cls = proxy.javaClass
        val v = volume.coerceIn(0.0f, 1.0f)
        val m1 = runCatching { cls.getMethod("setVolume", Float::class.javaPrimitiveType) }.getOrNull()
        if (m1 != null) {
            return runCatching { m1.invoke(proxy, v); true }.getOrDefault(false)
        }
        val m2 = runCatching {
            cls.getMethod("setVolume", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        }.getOrNull()
        if (m2 != null) {
            return runCatching { m2.invoke(proxy, v, v); true }.getOrDefault(false)
        }
        return false
    }

    private fun ensureAudioCallbackRegistered() {
        if (audioCallback != null) return
        val am = getAudioManager() ?: return
        ensureHandlerThread()
        val cb = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                if (configs.isNullOrEmpty() || mutedPids.isEmpty()) return
                for (pid in mutedPids.keys) {
                    applyVolumeForPid(pid, 0.0f)
                }
            }
        }
        runCatching {
            am.registerAudioPlaybackCallback(cb, handler)
            audioCallback = cb
        }
    }

    private fun unregisterAudioCallback() {
        val cb = audioCallback ?: return
        val am = getAudioManager()
        if (am != null) {
            runCatching { am.unregisterAudioPlaybackCallback(cb) }
        }
        audioCallback = null
    }

    private fun ensureGuardLoopRunning() {
        if (guardFuture != null && guardFuture?.isCancelled == false) return
        guardFuture = guardScheduler.scheduleWithFixedDelay({
            for ((pid, strong) in mutedPids) {
                if (strong) {
                    runCatching { applyVolumeForPid(pid, 0.0f) }
                }
            }
        }, 300L, 300L, TimeUnit.MILLISECONDS)
    }

    private fun stopGuardLoop() {
        guardFuture?.cancel(false)
        guardFuture = null
    }

    private fun invokeIntMethod(target: Any, name: String): Int? {
        return runCatching {
            val m: Method = target.javaClass.getMethod(name)
            m.invoke(target) as? Int
        }.getOrNull()
    }

    private fun invokeMethodNoArg(target: Any, name: String): Any? {
        return runCatching {
            val m: Method = target.javaClass.getMethod(name)
            m.invoke(target)
        }.getOrNull()
    }

    private fun usageName(usage: Int): String = when (usage) {
        AudioAttributes.USAGE_MEDIA -> "USAGE_MEDIA"
        AudioAttributes.USAGE_VOICE_COMMUNICATION -> "USAGE_VOICE_COMMUNICATION"
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> "USAGE_NOTIFICATION_RINGTONE"
        AudioAttributes.USAGE_NOTIFICATION -> "USAGE_NOTIFICATION"
        AudioAttributes.USAGE_ALARM -> "USAGE_ALARM"
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "USAGE_ASSISTANCE_SONIFICATION"
        else -> "USAGE_$usage"
    }

    private data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String)

    private fun execShell(cmd: Array<String>): ShellResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder(*cmd).start()
            val p = process!!
            val outBuf = ByteArrayOutputStream()
            val errBuf = ByteArrayOutputStream()
            val errThread = Thread {
                runCatching { p.errorStream.copyTo(errBuf) }
            }.also { it.start() }
            runCatching { p.inputStream.copyTo(outBuf) }
            errThread.join(3000)
            val code = p.waitFor()
            ShellResult(code, outBuf.toString(Charsets.UTF_8.name()), errBuf.toString(Charsets.UTF_8.name()))
        } catch (e: Exception) {
            ShellResult(-1, "", "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun execShellJson(cmd: Array<String>): JSONObject {
        val r = execShell(cmd)
        val combinedErr = (r.stderr + "\n" + r.stdout).trim()
        val hasSecurityException = combinedErr.contains("SecurityException", ignoreCase = true) ||
            combinedErr.contains("INJECT_EVENTS", ignoreCase = true)
        return JSONObject()
            .put("ok", r.exitCode == 0 && !hasSecurityException)
            .put("exitCode", r.exitCode)
            .put("stdout", r.stdout.trim())
            .put("stderr", r.stderr.trim())
            .put("securityBlocked", hasSecurityException)
    }
}
