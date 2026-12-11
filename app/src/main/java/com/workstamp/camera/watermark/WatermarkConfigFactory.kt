package com.workstamp.camera.watermark

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.i18n.WatermarkTextCatalog
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.utils.DateTimeUtils

/**
 * 按设置与时刻组装水印配置；取景实时水印与快门冻结成片共用，保证预览与成片完全一致。
 */
object WatermarkConfigFactory {

    fun create(
        nowMs: Long,
        settings: AppSettings,
        locationText: String,
        systemFontScale: Float,
        lang: ContentLanguage = ContentLanguage.current,
    ): WatermarkConfig = WatermarkConfig(
        badgeText = WatermarkTextCatalog.of(lang).fieldBadge,
        timeText = DateTimeUtils.formatTime(nowMs, settings.use24HourFormat, lang),
        dateWeekdayText = DateTimeUtils.formatDateAndWeekday(
            timestampMs = nowMs,
            showDate = settings.showDate,
            showWeekday = settings.showWeekday,
            lang = lang,
        ),
        locationText = locationText,
        fontScale = settings.fontScale.resolveFactor(systemFontScale),
        position = settings.watermarkPosition,
        template = WatermarkTemplateRegistry.resolve(settings.watermarkTemplateId, lang),
        lang = lang,
    )
}
