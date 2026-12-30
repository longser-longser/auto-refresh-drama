package com.autorefresh.drama.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.autorefresh.drama.databinding.ActivityBlackSaverBinding
import com.autorefresh.drama.service.MonitorForegroundService
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Pure #000000 AMOLED low-brightness desk hang screen saver with anti-burn-in drifting text.
 * Double-tap anywhere to exit.
 */
class BlackSaverActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBlackSaverBinding
    private val handler = Handler(Looper.getMainLooper())
    private var lastTapMs = 0L

    private val driftRunnable = object : Runnable {
        override fun run() {
            val dx = (Random.nextInt(121) - 60).toFloat()
            val dy = (Random.nextInt(241) - 120).toFloat()
            binding.tvSaverStatus.animate().translationX(dx).translationY(dy).setDuration(1200L).start()
            handler.postDelayed(this, 20_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBlackSaverBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.02f }

        binding.blackSaverRoot.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastTapMs < 400L) {
                finish()
            } else {
                lastTapMs = now
            }
        }

        lifecycleScope.launch {
            MonitorForegroundService.uiState.collect { st ->
                val ep = st.currentEpisode?.let { " · 第${it}集" }.orEmpty()
                binding.tvSaverStatus.text = "${st.statusText}$ep\n已跳过广告 ${st.skippedAdsCount} 次\n双击屏幕退出黑屏省电页"
            }
        }
        handler.postDelayed(driftRunnable, 5_000L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(driftRunnable)
        super.onDestroy()
    }
}
