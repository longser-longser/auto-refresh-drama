package com.autorefresh.drama.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.view.Display
import com.autorefresh.drama.BuildConfig
import com.autorefresh.drama.device.MiniProgramTaskInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream

data class ShellCommandResult(
    val ok: Boolean,
    val exitCode: Int = 0,
    val stdout: String = "",
    val stderr: String = "",
    val securityBlocked: Boolean = false
)

data class VirtualDisplayResult(
    val ok: Boolean,
    val displayId: Int = Display.INVALID_DISPLAY,
    val tier: String = "TIER3_BLOCKED",
    val error: String = "",
    val fallbackFromError: String = ""
)

class ShizukuShellClient(private val context: Context) {

    private var remoteService: IShellService? = null
    private var boundOnce = false
    private var connectWaiter: CompletableDeferred<Boolean>? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _shizukuReady = MutableStateFlow(false)
    val shizukuReady: StateFlow<Boolean> = _shizukuReady

    private val deathRecipient = IBinder.DeathRecipient {
        remoteService = null
        _isConnected.value = false
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context, ShellUserService::class.java))
            .daemon(false)
            .processNameSuffix("shell_bridge")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                _isConnected.value = false
                connectWaiter?.complete(false)
                return
            }
            runCatching { binder.linkToDeath(deathRecipient, 0) }
            remoteService = IShellService.Stub.asInterface(binder)
            _isConnected.value = true
            connectWaiter?.complete(true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteService = null
            _isConnected.value = false
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        _shizukuReady.value = true
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        _shizukuReady.value = false
        remoteService = null
        _isConnected.value = false
    }

    fun registerListeners() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        _shizukuReady.value = isShizukuRunning()
    }

    fun unregisterListeners() {
        runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
    }

    fun isShizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuRunning()) return false
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission(requestCode: Int = 1001) {
        if (!isShizukuRunning()) return
        if (hasShizukuPermission()) return
        runCatching { Shizuku.requestPermission(requestCode) }
    }

    suspend fun ensureConnected(timeoutMs: Long = 5000L): Boolean = withContext(Dispatchers.Main) {
        if (remoteService != null && _isConnected.value) return@withContext true
        if (!isShizukuRunning() || !hasShizukuPermission()) return@withContext false

        val waiter = CompletableDeferred<Boolean>()
        connectWaiter = waiter
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
            boundOnce = true
        } catch (_: Exception) {
            return@withContext false
        }
        withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
    }

    fun unbind() {
        if (boundOnce) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            boundOnce = false
        }
        remoteService = null
        _isConnected.value = false
    }

    suspend fun ping(): JSONObject? = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext null
        runCatching { JSONObject(svc.ping()) }.getOrNull()
    }

    /**
     * Captures screen PNG via ParcelFileDescriptor.createPipe() with concurrent reader/writer
     * to prevent pipe buffer deadlocks and avoid Binder 1MB limit and disk wear.
     */
    suspend fun captureMainScreenPng(): ByteArray? = captureViaPipe(isVirtual = false)

    suspend fun captureVirtualDisplayPng(): ByteArray? = captureViaPipe(isVirtual = true)

    private suspend fun captureViaPipe(isVirtual: Boolean): ByteArray? = coroutineScope {
        val svc = remoteService ?: return@coroutineScope null
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return@coroutineScope null
        val readFd = pipe[0]
        val writeFd = pipe[1]

        val readerDeferred = async(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(readFd).use { input ->
                    val out = ByteArrayOutputStream(256 * 1024)
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            } catch (_: Exception) {
                null
            }
        }

        val writerDeferred = async(Dispatchers.IO) {
            try {
                if (isVirtual) svc.captureVirtualDisplayToFd(writeFd)
                else svc.captureMainScreenToFd(writeFd)
            } catch (_: Exception) {
                -99
            } finally {
                runCatching { writeFd.close() }
            }
        }

        val code = writerDeferred.await()
        val bytes = readerDeferred.await()
        if (code == 0 && bytes != null && bytes.size > 100) bytes else null
    }

    suspend fun swipe(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.swipeOnDisplay(displayId, x1, y1, x2, y2, durationMs) }.getOrNull())
    }

    suspend fun tap(displayId: Int, x: Int, y: Int): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.tapOnDisplay(displayId, x, y) }.getOrNull())
    }

    suspend fun pressBack(displayId: Int): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.keyEventOnDisplay(displayId, 4) }.getOrNull())
    }

    suspend fun queryFocusComponent(): String = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ""
        runCatching { svc.currentFocus.orEmpty() }.getOrDefault("")
    }

    suspend fun listMiniProgramTasks(): List<MiniProgramTaskInfo> = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext emptyList()
        val raw = runCatching { svc.listMiniProgramTasksJson() }.getOrNull() ?: return@withContext emptyList()
        val out = mutableListOf<MiniProgramTaskInfo>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    MiniProgramTaskInfo(
                        taskId = o.optInt("taskId", -1),
                        displayId = o.optInt("displayId", 0),
                        component = o.optString("component"),
                        label = o.optString("label"),
                        processName = o.optString("processName"),
                        pid = o.optInt("pid", -1)
                    )
                )
            }
        }
        out
    }

    suspend fun createVirtualDisplay(
        width: Int,
        height: Int,
        dpi: Int,
        tryTrusted: Boolean = true
    ): VirtualDisplayResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext VirtualDisplayResult(false, error = "Shizuku未连接")
        val raw = runCatching { svc.createVirtualDisplay(width, height, dpi, tryTrusted) }.getOrNull()
            ?: return@withContext VirtualDisplayResult(false, error = "Remote call failed")
        runCatching {
            val o = JSONObject(raw)
            VirtualDisplayResult(
                ok = o.optBoolean("ok", false),
                displayId = o.optInt("displayId", Display.INVALID_DISPLAY),
                tier = o.optString("tier", "TIER3_BLOCKED"),
                error = o.optString("error"),
                fallbackFromError = o.optString("fallbackFromError")
            )
        }.getOrElse {
            VirtualDisplayResult(false, error = it.message.orEmpty())
        }
    }

    suspend fun destroyVirtualDisplay(): Boolean = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext false
        runCatching { svc.destroyVirtualDisplay(); true }.getOrDefault(false)
    }

    suspend fun moveTaskToDisplay(taskId: Int, displayId: Int): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.moveTaskToDisplay(taskId, displayId) }.getOrNull())
    }

    suspend fun tryFreeformTask(taskId: Int): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.tryFreeformTask(taskId) }.getOrNull())
    }

    suspend fun setAudioFocusIgnored(pkgName: String, ignored: Boolean): ShellCommandResult =
        withContext(Dispatchers.IO) {
            val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
            parseShellResult(runCatching { svc.setAudioFocusIgnored(pkgName, ignored) }.getOrNull())
        }

    suspend fun setTargetPidMuted(pid: Int, muted: Boolean, strongGuard: Boolean): JSONObject =
        withContext(Dispatchers.IO) {
            val svc = remoteService ?: return@withContext JSONObject().put("ok", false).put("error", "Shizuku未连接")
            runCatching { JSONObject(svc.setTargetPidMuted(pid, muted, strongGuard)) }
                .getOrElse { JSONObject().put("ok", false).put("error", it.message.orEmpty()) }
        }

    suspend fun inspectActiveAudioStreams(): JSONArray = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext JSONArray()
        runCatching { JSONArray(svc.inspectActiveAudioStreamsJson()) }.getOrDefault(JSONArray())
    }

    suspend fun probeAudioIsolationCapability(): JSONObject = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext JSONObject().put("ok", false).put("code", "NOT_CONNECTED")
        runCatching { JSONObject(svc.probeAudioIsolationCapability()) }
            .getOrElse { JSONObject().put("ok", false).put("error", it.message.orEmpty()) }
    }

    suspend fun getSystemProperty(key: String): String = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ""
        runCatching { svc.getSystemProperty(key).orEmpty() }.getOrDefault("")
    }

    suspend fun grantOverlayPermission(pkgName: String): ShellCommandResult = withContext(Dispatchers.IO) {
        val svc = remoteService ?: return@withContext ShellCommandResult(false, -1, "", "Shizuku未连接")
        parseShellResult(runCatching { svc.grantOverlayPermission(pkgName) }.getOrNull())
    }

    private fun parseShellResult(raw: String?): ShellCommandResult {
        if (raw.isNullOrBlank()) return ShellCommandResult(false, -1, "", "empty response")
        return runCatching {
            val o = JSONObject(raw)
            ShellCommandResult(
                ok = o.optBoolean("ok", false),
                exitCode = o.optInt("exitCode", -1),
                stdout = o.optString("stdout"),
                stderr = o.optString("stderr"),
                securityBlocked = o.optBoolean("securityBlocked", false)
            )
        }.getOrElse {
            ShellCommandResult(false, -1, "", it.message.orEmpty())
        }
    }
}
