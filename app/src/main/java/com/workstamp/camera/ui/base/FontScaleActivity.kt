package com.workstamp.camera.ui.base

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.workstamp.camera.data.repository.SettingsRepository
import com.workstamp.camera.i18n.LocaleManager
import com.workstamp.camera.model.FontScaleLevel

/**
 * 支持全局四档字体缩放与 Android 15/16 Edge-to-Edge 安全区适配的 Activity 基类。
 * 1. 尊重 Android 系统字体缩放，并叠加应用内四档字号倍率（上限 1.8x 防止极端叠加导致布局裁切）；
 * 2. 统一启用 Edge-to-Edge 透明系统栏，并提供 applySystemBarInsets() 防止挖孔屏/状态栏/手势条遮挡控件；
 * 3. 返回页面时若检测到字体档位已更改，自动重建页面即时生效；
 * 4. 应用语言由 AppCompat 在 super.attachBaseContext 中叠加到上面的字体配置之上，页面创建时同步内容语言。
 */
abstract class FontScaleActivity : AppCompatActivity() {

    private var appliedFontScale: FontScaleLevel = FontScaleLevel.FOLLOW_SYSTEM

    /**
     * 当前页面是否采用深色顶部栏（如相机页、大图预览页）；
     * true = 状态栏与导航栏使用浅色图标；false = 随日间/夜间主题自动切换图标明暗。
     */
    protected open val useDarkSystemBars: Boolean = false

    override fun attachBaseContext(newBase: Context) {
        val level = SettingsRepository.readFontScaleForBaseContext(newBase)
        appliedFontScale = level
        val baseConfig = newBase.resources.configuration
        val targetScale = when (level) {
            FontScaleLevel.FOLLOW_SYSTEM -> baseConfig.fontScale.coerceIn(0.85f, 1.8f)
            else -> level.factor.coerceIn(0.85f, 1.8f)
        }
        val config = Configuration(baseConfig).apply {
            fontScale = targetScale
        }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        LocaleManager.sync(this)
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()
    }

    override fun onResume() {
        super.onResume()
        val latest = SettingsRepository.readFontScaleForBaseContext(this)
        if (latest != appliedFontScale) {
            recreate()
        }
    }

    private fun configureEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Android 15 (API 35) 起系统强制透明 Edge-to-Edge 并弃用 statusBarColor/navigationBarColor
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
        }

        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val lightBars = !useDarkSystemBars && !nightMode

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    /**
     * 为顶部栏与底部栏安全叠加系统栏 + 挖孔屏安全区内边距，保留 XML 原始 padding 不重复叠加。
     * 当 topView 与 bottomView 指向同一个 View 时合并为单个监听，避免第二次注册覆盖顶部安全区。
     */
    protected fun applySystemBarInsets(
        topView: View? = null,
        bottomView: View? = null,
    ) {
        if (topView != null && topView === bottomView) {
            val origLeft = topView.paddingLeft
            val origTop = topView.paddingTop
            val origRight = topView.paddingRight
            val origBottom = topView.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(topView) { v, insets ->
                val topBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                val bottomBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(
                    origLeft + maxOf(topBars.left, bottomBars.left),
                    origTop + topBars.top,
                    origRight + maxOf(topBars.right, bottomBars.right),
                    origBottom + bottomBars.bottom,
                )
                insets
            }
            ViewCompat.requestApplyInsets(topView)
            return
        }

        topView?.let { view ->
            val origLeft = view.paddingLeft
            val origTop = view.paddingTop
            val origRight = view.paddingRight
            val origBottom = view.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                v.setPadding(
                    origLeft + bars.left,
                    origTop + bars.top,
                    origRight + bars.right,
                    origBottom,
                )
                insets
            }
            ViewCompat.requestApplyInsets(view)
        }

        bottomView?.let { view ->
            applyBottomSystemBarInset(view)
        }
    }

    /**
     * 仅为单个滚动容器或底部栏叠加底部系统导航栏/手势条安全区内边距。
     */
    protected fun applyBottomSystemBarInset(view: View) {
        val origLeft = view.paddingLeft
        val origTop = view.paddingTop
        val origRight = view.paddingRight
        val origBottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                origLeft + bars.left,
                origTop,
                origRight + bars.right,
                origBottom + bars.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }
}
