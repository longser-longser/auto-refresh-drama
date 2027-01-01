package com.autorefresh.drama.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class SwipeDispatchResult(
    val ok: Boolean,
    val detail: String
)

/**
 * Privacy-first no-Shizuku AccessibilityService engine.
 * - canRetrieveWindowContent is strictly FALSE in XML config (never reads WeChat chats/inputs).
 * - Uses Android 11+ takeScreenshot() for local OCR frame capture (rate-limited >= 1050ms).
 * - Uses dispatchGesture() for human-like curved upward swipe gestures.
 */
class DramaAccessibilityService : AccessibilityService() {

    companion object {
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1050L

        @Volatile
        private var instanceRef: WeakReference<DramaAccessibilityService>? = null

        private val _isConnectedFlow = MutableStateFlow(false)
        val isConnectedFlow: StateFlow<Boolean> = _isConnectedFlow

        fun getInstance(): DramaAccessibilityService? = instanceRef?.get()

        fun isConnected(): Boolean = getInstance() != null
    }

    private val latestFocus = AtomicReference("")
    private val lastScreenshotRequestMs = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        _isConnectedFlow.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instanceRef = null
        _isConnectedFlow.value = false
        latestFocus.set("")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instanceRef = null
        _isConnectedFlow.value = false
        latestFocus.set("")
        super.onDestroy()
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val updated = AccessibilityFocusTracker.resolveFocusUpdate(
            previousFocus = latestFocus.get(),
            pkgRaw = event.packageName?.toString(),
            clsRaw = event.className?.toString(),
            ownPackage = packageName
        )
        latestFocus.set(updated)
    }

    fun queryCurrentFocus(): String = latestFocus.get().orEmpty()

    suspend fun captureScreenBitmap(timeoutMs: Long = 3500L): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val now = System.currentTimeMillis()
        val elapsed = now - lastScreenshotRequestMs.get()
        if (elapsed in 0 until MIN_SCREENSHOT_INTERVAL_MS) {
            delay(MIN_SCREENSHOT_INTERVAL_MS - elapsed)
        }

        val (firstBmp, firstErr) = takeScreenshotOnceApi30(timeoutMs)
        if (firstBmp != null) return firstBmp

        if (firstErr == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(600L)
            return takeScreenshotOnceApi30(timeoutMs).first
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotOnceApi30(timeoutMs: Long): Pair<Bitmap?, Int> {
        lastScreenshotRequestMs.set(System.currentTimeMillis())
        val deferred = CompletableDeferred<Pair<Bitmap?, Int>>()
        val started = runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        var softBmp: Bitmap? = null
                        val hb = result.hardwareBuffer
                        try {
                            val hwBmp = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                            try {
                                softBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hwBmp?.recycle()
                            }
                        } catch (_: Throwable) {
                            softBmp?.recycle()
                            softBmp = null
                        } finally {
                            runCatching { hb.close() }
                        }

                        if (!deferred.complete(softBmp to 0)) {
                            softBmp?.recycle()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        deferred.complete(null to errorCode)
                    }
                }
            )
            true
        }.getOrDefault(false)

        if (!started) return null to -1
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: (null to -2)
    }

    suspend fun dispatchSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): SwipeDispatchResult {
        val (maxW, maxH) = getPhysicalScreenBounds()
        val maxWf = (maxW - 2).coerceAtLeast(10).toFloat()
        val maxHf = (maxH - 2).coerceAtLeast(10).toFloat()

        val fx1 = x1.toFloat().coerceIn(2f, maxWf)
        val fy1 = y1.toFloat().coerceIn(2f, maxHf)
        val fx2 = x2.toFloat().coerceIn(2f, maxWf)
        val fy2 = y2.toFloat().coerceIn(2f, maxHf)

        val ctrlX = ((fx1 + fx2) / 2f + ((fx2 - fx1) * 0.15f)).coerceIn(2f, maxWf)
        val ctrlY = (fy1 + (fy2 - fy1) * 0.45f).coerceIn(2f, maxHf)
        val path = Path().apply {
            moveTo(fx1, fy1)
            quadTo(ctrlX, ctrlY, fx2, fy2)
        }

        val dur = durationMs.toLong().coerceIn(120L, 600L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()

        val deferred = CompletableDeferred<SwipeDispatchResult>()
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                deferred.complete(
                    SwipeDispatchResult(true, "method=AccessibilityGesture dur=${dur}ms")
                )
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                deferred.complete(
                    SwipeDispatchResult(false, "method=AccessibilityGesture cancelled dur=${dur}ms")
                )
            }
        }

        mainHandler.post {
            val ok = runCatching { dispatchGesture(gesture, callback, null) }.getOrDefault(false)
            if (!ok) {
                deferred.complete(
                    SwipeDispatchResult(false, "method=AccessibilityGesture dispatch_returned_false")
                )
            }
        }

        return withTimeoutOrNull(dur + 1800L) { deferred.await() }
            ?: SwipeDispatchResult(false, "method=AccessibilityGesture timeout dur=${dur}ms")
    }

    fun pressBack(): Boolean = runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    private fun getPhysicalScreenBounds(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(dm)
        return if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            dm.widthPixels to dm.heightPixels
        } else {
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
    }
}
