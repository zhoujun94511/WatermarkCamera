package com.workstamp.camera.data.repository

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.workstamp.camera.data.local.SettingsKeys
import com.workstamp.camera.data.local.appDataStore
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.CaptureAspectRatio
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.ImageQualityLevel
import com.workstamp.camera.model.ThemeMode
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * 应用设置仓库：以 Jetpack DataStore 为主持久化存储，
 * 同时在轻量同步缓存中镜像字体档位与主题模式供冷启动零阻塞读取。
 */
class SettingsRepository(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bootPrefs = appContext.getSharedPreferences(BOOT_PREF, Context.MODE_PRIVATE)

    val settingsFlow: Flow<AppSettings> = appContext.appDataStore.data
        .catch { e ->
            if (e is IOException) {
                AppLogger.w(TAG, "读取设置失败，使用默认设置", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs -> mapPreferences(prefs) }

    private val _settings = MutableStateFlow(
        AppSettings(
            themeMode = readCachedThemeModeSync(),
            fontScale = readCachedFontScaleSync(),
        ),
    )
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _settingsLoaded = MutableStateFlow(false)

    /**
     * DataStore 首次读取完成后置为 true；保证置位时 [settings] 已是持久化值，
     * 拍照页据此在冷启动首帧前禁用快门，避免首张照片使用默认水印配置。
     */
    val settingsLoaded: StateFlow<Boolean> = _settingsLoaded.asStateFlow()

    init {
        scope.launch {
            settingsFlow.collect { loaded ->
                _settings.value = loaded
                _settingsLoaded.value = true
            }
        }
    }

    fun readCachedFontScaleSync(): FontScaleLevel {
        val raw = bootPrefs.getString(KEY_FONT_BOOT, FontScaleLevel.FOLLOW_SYSTEM.name)
        return runCatching { FontScaleLevel.valueOf(raw ?: FontScaleLevel.FOLLOW_SYSTEM.name) }
            .getOrDefault(FontScaleLevel.FOLLOW_SYSTEM)
    }

    fun readCachedThemeModeSync(): ThemeMode {
        val raw = bootPrefs.getString(KEY_THEME_BOOT, ThemeMode.SYSTEM.name)
        return runCatching { ThemeMode.valueOf(raw ?: ThemeMode.SYSTEM.name) }
            .getOrDefault(ThemeMode.SYSTEM)
    }

    fun cacheThemeModeSync(mode: ThemeMode) {
        bootPrefs.edit().putString(KEY_THEME_BOOT, mode.name).apply()
    }

    fun cacheFontScaleSync(level: FontScaleLevel) {
        // 使用 commit 保证紧随其后的 Activity.recreate() 在 attachBaseContext 中立即读到最新字体档位
        bootPrefs.edit().putString(KEY_FONT_BOOT, level.name).commit()
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        cacheThemeModeSync(mode)
        appContext.appDataStore.edit { it[SettingsKeys.THEME_MODE] = mode.name }
    }

    suspend fun setFontScale(level: FontScaleLevel) {
        cacheFontScaleSync(level)
        appContext.appDataStore.edit { it[SettingsKeys.FONT_SCALE] = level.name }
    }

    suspend fun setShowGridLines(enabled: Boolean) {
        appContext.appDataStore.edit { it[SettingsKeys.SHOW_GRID_LINES] = enabled }
    }

    suspend fun setShowDate(enabled: Boolean) {
        appContext.appDataStore.edit { it[SettingsKeys.SHOW_DATE] = enabled }
    }

    suspend fun setShowWeekday(enabled: Boolean) {
        appContext.appDataStore.edit { it[SettingsKeys.SHOW_WEEKDAY] = enabled }
    }

    suspend fun setUse24HourFormat(enabled: Boolean) {
        appContext.appDataStore.edit { it[SettingsKeys.USE_24_HOUR] = enabled }
    }

    suspend fun setWatermarkPosition(position: WatermarkPosition) {
        appContext.appDataStore.edit { it[SettingsKeys.WATERMARK_POSITION] = position.name }
    }

    suspend fun setImageQuality(quality: ImageQualityLevel) {
        appContext.appDataStore.edit { it[SettingsKeys.IMAGE_QUALITY] = quality.name }
    }

    suspend fun setAspectRatio(ratio: CaptureAspectRatio) {
        appContext.appDataStore.edit { it[SettingsKeys.ASPECT_RATIO] = ratio.name }
    }

    suspend fun setWatermarkTemplate(templateId: String) {
        appContext.appDataStore.edit { it[SettingsKeys.WATERMARK_TEMPLATE] = templateId }
    }

    private fun mapPreferences(prefs: Preferences): AppSettings {
        val theme = prefs[SettingsKeys.THEME_MODE]?.let {
            runCatching { ThemeMode.valueOf(it) }.getOrNull()
        } ?: ThemeMode.SYSTEM

        val font = prefs[SettingsKeys.FONT_SCALE]?.let {
            runCatching { FontScaleLevel.valueOf(it) }.getOrNull()
        } ?: FontScaleLevel.FOLLOW_SYSTEM

        val pos = prefs[SettingsKeys.WATERMARK_POSITION]?.let {
            runCatching { WatermarkPosition.valueOf(it) }.getOrNull()
        } ?: WatermarkPosition.BOTTOM_LEFT

        val quality = prefs[SettingsKeys.IMAGE_QUALITY]?.let {
            runCatching { ImageQualityLevel.valueOf(it) }.getOrNull()
        } ?: ImageQualityLevel.HIGH

        return AppSettings(
            themeMode = theme,
            fontScale = font,
            showGridLines = prefs[SettingsKeys.SHOW_GRID_LINES] ?: false,
            showDate = prefs[SettingsKeys.SHOW_DATE] ?: true,
            showWeekday = prefs[SettingsKeys.SHOW_WEEKDAY] ?: true,
            use24HourFormat = prefs[SettingsKeys.USE_24_HOUR] ?: true,
            watermarkPosition = pos,
            imageQuality = quality,
            aspectRatio = CaptureAspectRatio.fromName(prefs[SettingsKeys.ASPECT_RATIO]),
            watermarkTemplateId = prefs[SettingsKeys.WATERMARK_TEMPLATE]?.takeIf { it.isNotBlank() }
                ?: WatermarkTemplateRegistry.DEFAULT_ID,
        )
    }

    companion object {
        private const val TAG = "SettingsRepo"
        private const val BOOT_PREF = "wc_font_boot"
        private const val KEY_FONT_BOOT = "font_scale"
        private const val KEY_THEME_BOOT = "theme_mode"

        fun readFontScaleForBaseContext(context: Context): FontScaleLevel {
            val prefs = context.getSharedPreferences(BOOT_PREF, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_FONT_BOOT, FontScaleLevel.FOLLOW_SYSTEM.name)
            return runCatching { FontScaleLevel.valueOf(raw ?: FontScaleLevel.FOLLOW_SYSTEM.name) }
                .getOrDefault(FontScaleLevel.FOLLOW_SYSTEM)
        }

        fun applyThemeMode(mode: ThemeMode) {
            val nightMode = when (mode) {
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            }
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }
}
