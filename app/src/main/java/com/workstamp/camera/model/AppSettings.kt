package com.workstamp.camera.model

import androidx.annotation.StringRes
import com.workstamp.camera.R
import com.workstamp.camera.watermark.WatermarkTemplateRegistry

/**
 * 外观主题模式（跟随系统 / 浅色 / 深色）。
 */
enum class ThemeMode(@StringRes val labelRes: Int) {
    SYSTEM(R.string.settings_theme_system),
    LIGHT(R.string.settings_theme_light),
    DARK(R.string.settings_theme_dark),
}

/**
 * 全局四档字体缩放模式（默认跟随系统）。
 */
enum class FontScaleLevel(@StringRes val labelRes: Int, val factor: Float) {
    FOLLOW_SYSTEM(R.string.settings_font_system_short, 1.0f),
    STANDARD(R.string.settings_font_standard_short, 1.0f),
    LARGE(R.string.settings_font_large_short, 1.2f),
    EXTRA_LARGE(R.string.settings_font_xl_short, 1.4f);

    fun resolveFactor(systemFontScale: Float): Float =
        if (this == FOLLOW_SYSTEM) systemFontScale.coerceIn(0.85f, 1.5f) else factor
}

/**
 * 水印默认锚点位置。
 * 默认左下角，同时允许用户切换为左上角。
 */
enum class WatermarkPosition(@StringRes val labelRes: Int) {
    BOTTOM_LEFT(R.string.settings_pos_bottom_left),
    TOP_LEFT(R.string.settings_pos_top_left),
}

/**
 * JPEG 输出质量档位（均保留相机最高原始分辨率，不降采样）。
 */
enum class ImageQualityLevel(@StringRes val labelRes: Int, @StringRes val badgeRes: Int, val jpegQuality: Int) {
    HIGH(R.string.settings_quality_high, R.string.settings_quality_high_badge, 95),
    STANDARD(R.string.settings_quality_standard, R.string.settings_quality_standard_badge, 85),
}

/**
 * 拍照画面比例。[portraitWidth]:[portraitHeight] 为竖持时取景框宽高比，全屏为 null（取景框铺满屏幕）。
 * [wideSensor] 为 true 时传感器使用 16:9 出图模式，裁切损失的像素更少。
 * [label] 为与语言无关的比例文字；全屏需按语言显示，见 [labelRes]。
 */
enum class CaptureAspectRatio(
    val label: String,
    val portraitWidth: Int?,
    val portraitHeight: Int?,
    val wideSensor: Boolean,
    @StringRes val labelRes: Int? = null,
) {
    RATIO_1_1("1:1", 1, 1, false),
    RATIO_4_3("4:3", 3, 4, false),
    RATIO_16_9("16:9", 9, 16, true),
    FULL("FULL", null, null, true, R.string.camera_ratio_full);

    companion object {
        fun fromName(raw: String?): CaptureAspectRatio =
            entries.firstOrNull { it.name == raw } ?: RATIO_4_3
    }
}

/**
 * 应用核心设置模型。
 */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val fontScale: FontScaleLevel = FontScaleLevel.FOLLOW_SYSTEM,
    val showGridLines: Boolean = false,
    val showDate: Boolean = true,
    val showWeekday: Boolean = true,
    val use24HourFormat: Boolean = true,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_LEFT,
    val imageQuality: ImageQualityLevel = ImageQualityLevel.HIGH,
    val aspectRatio: CaptureAspectRatio = CaptureAspectRatio.RATIO_4_3,
    /** 水印样式 id（见 assets/watermark_templates），旧版本保存的枚举名由注册表兼容解析。 */
    val watermarkTemplateId: String = WatermarkTemplateRegistry.DEFAULT_ID,
)
