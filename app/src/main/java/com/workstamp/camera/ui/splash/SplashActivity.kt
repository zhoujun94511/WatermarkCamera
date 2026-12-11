package com.workstamp.camera.ui.splash

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.animation.PathInterpolator
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.databinding.ActivitySplashBinding
import com.workstamp.camera.ui.base.FontScaleActivity
import com.workstamp.camera.ui.camera.CameraActivity
import com.workstamp.camera.utils.PermissionUtils

/**
 * 开屏欢迎页（浅色 / 暗色）：
 * - 系统启动画面与本页第一帧使用同一背景和居中 Logo，交接时直接揭掉、不交叉淡化；
 * - 揭掉后再淡入双层雷达脉冲轨道与底部文案、三点指示；
 * - 首次启动约 2.8 秒、之后约 2 秒自动进入拍照主界面，轻触屏幕可立即跳过。
 */
class SplashActivity : FontScaleActivity() {

    override val useDarkSystemBars: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private lateinit var binding: ActivitySplashBinding
    private val mainHandler = Handler(Looper.getMainLooper())
    private var navigated = false

    private val autoEnterRunnable = Runnable { enterCamera() }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyBottomSystemBarInset(binding.splashTextGroup)

        splashScreen.setOnExitAnimationListener { screen ->
            screen.remove()
            if (!isDestroyed) playEntranceMotion()
        }

        // 开屏动画期间提前定位：首个坐标与逆地理在进入拍照页前即可就绪
        if (PermissionUtils.hasLocationPermission(this)) {
            (application as WatermarkCameraApplication).locationService.startLocating()
        }

        // 点击屏幕任意区域可立即进入拍照页，无需等待
        binding.splashRoot.setOnClickListener { enterCamera() }
        mainHandler.postDelayed(autoEnterRunnable, splashDurationMs())
    }

    private fun splashDurationMs(): Long {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_FIRST_SHOWN, false)) return SPLASH_DURATION_MS
        prefs.edit().putBoolean(KEY_FIRST_SHOWN, true).apply()
        return FIRST_SPLASH_DURATION_MS
    }

    override fun onStop() {
        super.onStop()
        // 未进入拍照页就离开（如按 Home）时停止提前启动的定位，避免后台耗电
        if (!navigated) {
            (application as WatermarkCameraApplication).locationService.stopLocating()
        }
    }

    private fun playEntranceMotion() {
        val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        val offsetPx = 4f * resources.displayMetrics.density

        binding.lottieSplashStage.animate()
            .alpha(1f)
            .setDuration(RING_FADE_MS)
            .setInterpolator(interpolator)
            .start()

        binding.splashTextGroup.translationY = offsetPx
        binding.splashTextGroup.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(420L)
            .setInterpolator(interpolator)
            .start()
    }

    private fun enterCamera() {
        if (navigated || isFinishing || isDestroyed) return
        navigated = true
        mainHandler.removeCallbacks(autoEnterRunnable)
        startActivity(Intent(this, CameraActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoEnterRunnable)
        super.onDestroy()
    }

    private companion object {
        const val RING_FADE_MS = 200L
        const val FIRST_SPLASH_DURATION_MS = 2800L
        const val SPLASH_DURATION_MS = 2000L
        const val PREFS_NAME = "splash"
        const val KEY_FIRST_SHOWN = "first_shown"
    }
}
