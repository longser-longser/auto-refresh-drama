package com.autorefresh.drama.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.autorefresh.drama.R
import com.autorefresh.drama.databinding.ViewFloatingPillBinding
import kotlin.math.abs

class FloatingPillController(
    private val context: Context,
    private val onToggleRun: () -> Unit,
    private val onLongPressMenu: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var binding: ViewFloatingPillBinding? = null
    private var params: WindowManager.LayoutParams? = null
    @Volatile
    var isShowing: Boolean = false
        private set

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (isShowing) return@post
            val b = ViewFloatingPillBinding.inflate(LayoutInflater.from(context))
            val dm = context.resources.displayMetrics
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 12
                y = (dm.heightPixels * 0.34f).toInt()
            }

            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var moved = false
            var longPressed = false
            val longPressRunnable = Runnable {
                if (!moved) {
                    longPressed = true
                    onLongPressMenu()
                }
            }

            b.pillRoot.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = lp.x
                        startY = lp.y
                        moved = false
                        longPressed = false
                        mainHandler.postDelayed(longPressRunnable, 550L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (abs(dx) > 10 || abs(dy) > 10) {
                            moved = true
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                        if (moved) {
                            lp.x = (startX + dx.toInt()).coerceIn(0, dm.widthPixels - 80)
                            lp.y = (startY + dy.toInt()).coerceIn(80, dm.heightPixels - 120)
                            runCatching { wm.updateViewLayout(b.root, lp) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (moved) {
                            // Snap to nearest horizontal edge
                            lp.x = if (lp.x + (b.root.width / 2) < dm.widthPixels / 2) 12 else (dm.widthPixels - b.root.width - 12).coerceAtLeast(12)
                            runCatching { wm.updateViewLayout(b.root, lp) }
                        } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                            onToggleRun()
                        }
                        true
                    }
                    else -> false
                }
            }

            runCatching {
                wm.addView(b.root, lp)
                binding = b
                params = lp
                isShowing = true
            }
        }
    }

    fun hide() {
        mainHandler.post {
            val v = binding?.root ?: return@post
            runCatching { wm.removeView(v) }
            binding = null
            params = null
            isShowing = false
        }
    }

    fun updateStatus(text: String, colorRes: Int) {
        mainHandler.post {
            val b = binding ?: return@post
            b.tvPillText.text = text
            val bg = b.statusDot.background
            if (bg is GradientDrawable) {
                bg.setColor(ContextCompat.getColor(context, colorRes))
            }
        }
    }

    /** Returns live screen rectangle so OCR and frame-diff engines mask out the pill itself. */
    fun getScreenRect(): Rect? {
        val v = binding?.root ?: return null
        if (!isShowing || v.visibility != View.VISIBLE) return null
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        if (v.width <= 0 || v.height <= 0) return null
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }
}
