package com.workstamp.camera.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

/**
 * 全应用唯一 Jetpack DataStore 实例（避免多实例冲突）。
 */
val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "watermark_camera_settings")

/**
 * DataStore 键值定义。
 */
object SettingsKeys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val FONT_SCALE = stringPreferencesKey("font_scale")
    val SHOW_GRID_LINES = booleanPreferencesKey("show_grid_lines")
    val SHOW_DATE = booleanPreferencesKey("show_date")
    val SHOW_WEEKDAY = booleanPreferencesKey("show_weekday")
    val USE_24_HOUR = booleanPreferencesKey("use_24_hour")
    val WATERMARK_POSITION = stringPreferencesKey("watermark_position")
    val IMAGE_QUALITY = stringPreferencesKey("image_quality")
    val ASPECT_RATIO = stringPreferencesKey("aspect_ratio")
    val WATERMARK_TEMPLATE = stringPreferencesKey("watermark_template")
}
