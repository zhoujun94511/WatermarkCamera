package com.workstamp.camera.watermark

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.WatermarkPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 取景实时水印与快门成片共用同一配置工厂：同一时刻、同一设置必须得到完全相同的配置。 */
class WatermarkConfigFactoryTest {

    private val nowMs = LocalDateTime.of(2026, 12, 9, 14, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun previewAndCaptureConfigsAreIdentical() {
        val settings = AppSettings(fontScale = FontScaleLevel.LARGE, watermarkPosition = WatermarkPosition.TOP_LEFT)
        val preview = WatermarkConfigFactory.create(nowMs, settings, "杭州市 · 示例路", 1.3f, ContentLanguage.ZH)
        val capture = WatermarkConfigFactory.create(nowMs, settings, "杭州市 · 示例路", 1.3f, ContentLanguage.ZH)
        assertEquals(preview, capture)
        assertEquals("14:05", preview.timeText)
        assertEquals("2026/12/09 星期三", preview.dateWeekdayText)
        assertEquals(1.2f, preview.fontScale)
        assertEquals(WatermarkPosition.TOP_LEFT, preview.position)
    }

    @Test
    fun settingsAreMapped_andLanguageAppliesEverywhere() {
        val settings = AppSettings(use24HourFormat = false, showDate = false, fontScale = FontScaleLevel.FOLLOW_SYSTEM)
        val en = WatermarkConfigFactory.create(nowMs, settings, "", 2.0f, ContentLanguage.EN)
        assertEquals("02:05 PM", en.timeText)
        assertEquals("Wednesday", en.dateWeekdayText)
        assertEquals("跟随系统倍率夹紧", 1.5f, en.fontScale)
        assertEquals("Check-in", en.badgeText)
        assertEquals("Classic", en.template.label)
        assertEquals(ContentLanguage.EN, en.lang)

        val zh = WatermarkConfigFactory.create(nowMs, settings, "", 2.0f, ContentLanguage.ZH)
        assertNotEquals(en.badgeText, zh.badgeText)
        assertEquals("经典打卡", zh.template.label)
    }

    @Test
    fun differentMinute_changesConfig_soOverlayRedraws() {
        val s = AppSettings()
        val a = WatermarkConfigFactory.create(nowMs, s, "x", 1f, ContentLanguage.ZH)
        val b = WatermarkConfigFactory.create(nowMs + 60_000, s, "x", 1f, ContentLanguage.ZH)
        val sameMinute = WatermarkConfigFactory.create(nowMs + 30_000, s, "x", 1f, ContentLanguage.ZH)
        assertNotEquals(a, b)
        assertEquals("同一分钟内配置不变，不触发重绘", a, sameMinute)
    }
}
