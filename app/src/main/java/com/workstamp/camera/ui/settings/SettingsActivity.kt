package com.workstamp.camera.ui.settings

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.workstamp.camera.BuildConfig
import com.workstamp.camera.R
import com.workstamp.camera.databinding.ActivitySettingsBinding
import com.workstamp.camera.i18n.AppLanguage
import com.workstamp.camera.i18n.LocaleManager
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.ThemeMode
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.ui.base.FontScaleActivity
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.LogExporter
import com.workstamp.camera.utils.MultiTapDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 应用设置页面。
 */
class SettingsActivity : FontScaleActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val viewModel: SettingsViewModel by viewModels()

    private var bindingState = false
    private val aboutTapDetector = MultiTapDetector()
    private var exportJob: Job? = null
    private var createdLocale: Locale? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(topView = binding.settingsTopBar, bottomView = binding.settingsScrollView)

        binding.tvAppVersion.text = "v${BuildConfig.VERSION_NAME}"
        createdLocale = resources.configuration.locales[0]
        intent.getIntExtra(EXTRA_SCROLL_Y, 0).takeIf { it > 0 }?.let { y ->
            binding.settingsScrollView.post { binding.settingsScrollView.scrollTo(0, y) }
        }

        setupListeners()
        observeSettings()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newLocale = newConfig.locales[0]
        if (newLocale != null && newLocale != createdLocale) restartSmoothly()
    }

    /**
     * 用当前语言与字号重新打开本页：新页面淡入覆盖旧页面后再关闭旧页面，并保留滚动位置。
     * 代替系统销毁重建（中间会露出空白帧导致整页闪烁）。
     */
    private fun restartSmoothly() {
        if (isFinishing) return
        val restart = Intent(this, SettingsActivity::class.java)
            .putExtra(EXTRA_SCROLL_Y, binding.settingsScrollView.scrollY)
        startActivity(restart)
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnThemeSystem.setOnClickListener { viewModel.setThemeMode(ThemeMode.SYSTEM) }
        binding.btnThemeLight.setOnClickListener { viewModel.setThemeMode(ThemeMode.LIGHT) }
        binding.btnThemeDark.setOnClickListener { viewModel.setThemeMode(ThemeMode.DARK) }

        languageButtons().forEach { (language, view) ->
            view.setOnClickListener { LocaleManager.apply(language) }
        }

        binding.btnFontSystem.setOnClickListener { selectFontScale(FontScaleLevel.FOLLOW_SYSTEM) }
        binding.btnFontStandard.setOnClickListener { selectFontScale(FontScaleLevel.STANDARD) }
        binding.btnFontLarge.setOnClickListener { selectFontScale(FontScaleLevel.LARGE) }
        binding.btnFontExtraLarge.setOnClickListener { selectFontScale(FontScaleLevel.EXTRA_LARGE) }

        binding.rowImageQuality.setOnClickListener { viewModel.toggleImageQuality() }

        binding.btnPosBottomLeft.setOnClickListener { viewModel.setWatermarkPosition(WatermarkPosition.BOTTOM_LEFT) }
        binding.btnPosTopLeft.setOnClickListener { viewModel.setWatermarkPosition(WatermarkPosition.TOP_LEFT) }

        binding.switchGridLines.setOnCheckedChangeListener { _, isChecked ->
            if (!bindingState) viewModel.setShowGridLines(isChecked)
        }
        binding.switchShowDate.setOnCheckedChangeListener { _, isChecked ->
            if (!bindingState) viewModel.setShowDate(isChecked)
        }
        binding.switchShowWeekday.setOnCheckedChangeListener { _, isChecked ->
            if (!bindingState) viewModel.setShowWeekday(isChecked)
        }
        binding.switch24Hour.setOnCheckedChangeListener { _, isChecked ->
            if (!bindingState) viewModel.setUse24HourFormat(isChecked)
        }

        binding.rowAbout.setOnClickListener {
            if (aboutTapDetector.onTap(SystemClock.uptimeMillis())) exportLogs()
        }
    }

    private fun exportLogs() {
        if (exportJob?.isActive == true) return
        Toast.makeText(this, R.string.log_export_running, Toast.LENGTH_SHORT).show()
        exportJob = lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { LogExporter.export(applicationContext) }
                    .onFailure { AppLogger.e(TAG, "导出日志失败", it) }
                    .getOrNull()
            }
            if (file == null) {
                Toast.makeText(this@SettingsActivity, R.string.log_export_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            runCatching { startActivity(LogExporter.shareIntent(this@SettingsActivity, file)) }
                .onFailure {
                    AppLogger.e(TAG, "分享日志失败", it)
                    Toast.makeText(this@SettingsActivity, R.string.log_export_failed, Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun selectFontScale(target: FontScaleLevel) {
        if (target != viewModel.settings.value.fontScale) {
            viewModel.setFontScale(target)
            restartSmoothly()
        }
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.settings.collect { settings ->
                    renderSettings(settings)
                }
            }
        }
    }

    private fun renderSettings(settings: AppSettings) {
        bindingState = true
        try {
            styleCardSegment(binding.btnThemeSystem, settings.themeMode == ThemeMode.SYSTEM)
            styleCardSegment(binding.btnThemeLight, settings.themeMode == ThemeMode.LIGHT)
            styleCardSegment(binding.btnThemeDark, settings.themeMode == ThemeMode.DARK)

            stylePillSegment(binding.btnFontSystem, settings.fontScale == FontScaleLevel.FOLLOW_SYSTEM)
            stylePillSegment(binding.btnFontStandard, settings.fontScale == FontScaleLevel.STANDARD)
            stylePillSegment(binding.btnFontLarge, settings.fontScale == FontScaleLevel.LARGE)
            stylePillSegment(binding.btnFontExtraLarge, settings.fontScale == FontScaleLevel.EXTRA_LARGE)

            val currentLanguage = LocaleManager.current()
            languageButtons().forEach { (language, view) -> styleCardSegment(view, language == currentLanguage) }

            binding.tvQualityDesc.setText(settings.imageQuality.labelRes)
            binding.tvQualityBadge.setText(settings.imageQuality.badgeRes)

            stylePillSegment(binding.btnPosBottomLeft, settings.watermarkPosition == WatermarkPosition.BOTTOM_LEFT)
            stylePillSegment(binding.btnPosTopLeft, settings.watermarkPosition == WatermarkPosition.TOP_LEFT)

            binding.switchGridLines.isChecked = settings.showGridLines
            binding.switchShowDate.isChecked = settings.showDate
            binding.switchShowWeekday.isChecked = settings.showWeekday
            binding.switch24Hour.isChecked = settings.use24HourFormat
        } finally {
            bindingState = false
        }
    }

    private fun languageButtons(): List<Pair<AppLanguage, TextView>> = listOf(
        AppLanguage.SYSTEM to binding.btnLanguageSystem,
        AppLanguage.ZH_CN to binding.btnLanguageZh,
        AppLanguage.EN to binding.btnLanguageEn,
    )

    private fun styleCardSegment(view: TextView, selected: Boolean) {
        view.setBackgroundResource(
            if (selected) R.drawable.bg_segment_btn_selected else R.drawable.bg_segment_btn_normal,
        )
        view.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.surface_light else R.color.text_primary,
            ),
        )
    }

    private fun stylePillSegment(view: TextView, selected: Boolean) {
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_segment_selected)
            view.setTextColor(ContextCompat.getColor(this, R.color.surface_light))
        } else {
            view.background = null
            view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private companion object {
        const val TAG = "Settings"
        const val EXTRA_SCROLL_Y = "settings_scroll_y"
    }
}
