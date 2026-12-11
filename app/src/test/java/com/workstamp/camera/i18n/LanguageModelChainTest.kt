package com.workstamp.camera.i18n

import com.workstamp.camera.R
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.CaptureAspectRatio
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.ImageQualityLevel
import com.workstamp.camera.model.ThemeMode
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 白盒链路 E：设置项与语言模型。
 * 应用语言（设置页三档）→ 页面资源语言 → 内容语言 → 地址服务语言参数 / 水印词表，以及设置默认值与容错回退。
 */
class LanguageModelChainTest {

    @After
    fun tearDown() {
        ContentLanguage.current = ContentLanguage.ZH
    }

    @Test
    fun appLanguage_fromLanguage_mapsTagsAndFallsBackToSystem() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguage(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguage(""))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromLanguage("zh"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromLanguage("ZH"))
        assertEquals(AppLanguage.EN, AppLanguage.fromLanguage("en"))
        assertEquals("未支持的语言回到跟随系统", AppLanguage.SYSTEM, AppLanguage.fromLanguage("fr"))
        assertEquals("", AppLanguage.SYSTEM.tag)
        assertEquals(
            listOf(R.string.settings_language_system, R.string.settings_language_zh, R.string.settings_language_en),
            AppLanguage.entries.map { it.labelRes },
        )
    }

    @Test
    fun contentLanguage_fromLocale_onlyChineseIsZh() {
        assertEquals(ContentLanguage.ZH, ContentLanguage.from(Locale.SIMPLIFIED_CHINESE))
        assertEquals("繁体按中文词表", ContentLanguage.ZH, ContentLanguage.from(Locale.TRADITIONAL_CHINESE))
        assertEquals(ContentLanguage.EN, ContentLanguage.from(Locale.US))
        assertEquals("其他语言一律英文", ContentLanguage.EN, ContentLanguage.from(Locale.JAPAN))
        assertEquals(ContentLanguage.EN, ContentLanguage.from(null))
    }

    @Test
    fun contentLanguage_fromTag_acceptsTagOrLanguage() {
        assertEquals(ContentLanguage.ZH, ContentLanguage.fromTag("zh-CN"))
        assertEquals(ContentLanguage.ZH, ContentLanguage.fromTag(" zh-cn "))
        assertEquals(ContentLanguage.ZH, ContentLanguage.fromTag("zh"))
        assertEquals(ContentLanguage.EN, ContentLanguage.fromTag("EN"))
        assertNull(ContentLanguage.fromTag("fr"))
        assertNull(ContentLanguage.fromTag(null))
    }

    @Test
    fun geoLanguage_followsCurrentContentLanguage() {
        ContentLanguage.current = ContentLanguage.ZH
        assertEquals("zh-CN,zh,en", GeoLanguage.nominatimQuery())
        assertTrue(GeoLanguage.nominatimHeader().startsWith("zh-CN"))
        assertEquals("zh-CN", GeoLanguage.baidu())
        assertEquals("zh-CN", GeoLanguage.ipWhoIs())
        assertEquals(Locale.SIMPLIFIED_CHINESE, GeoLanguage.geocoderLocale())

        ContentLanguage.current = ContentLanguage.EN
        assertEquals("en", GeoLanguage.nominatimQuery())
        assertEquals("en", GeoLanguage.nominatimHeader())
        assertEquals("en", GeoLanguage.baidu())
        assertEquals("en", GeoLanguage.ipWhoIs())
        assertEquals(Locale.ENGLISH, GeoLanguage.geocoderLocale())
    }

    @Test
    fun watermarkCatalog_perLanguage() {
        val zh = WatermarkTextCatalog.of(ContentLanguage.ZH)
        val en = WatermarkTextCatalog.of(ContentLanguage.EN)
        assertEquals(7, zh.weekdays.size)
        assertEquals(7, en.weekdays.size)
        assertEquals("Location unavailable", en.locationUnavailable)
        assertTrue(WatermarkTextCatalog.allLocationPrefixes.containsAll(listOf(zh.locationPrefix, en.locationPrefix)))
    }

    @Test
    fun uiText_factoryAndEquality() {
        assertEquals(UiText.Res(R.string.camera_save_failed), UiText.of(R.string.camera_save_failed))
        assertEquals(UiText.Res(R.string.camera_save_failed, listOf(3, "x")), UiText.of(R.string.camera_save_failed, 3, "x"))
        assertEquals("hi", (UiText.Raw("hi") as UiText).let { (it as UiText.Raw).text })
    }

    @Test
    fun appSettings_defaults() {
        val s = AppSettings()
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(FontScaleLevel.FOLLOW_SYSTEM, s.fontScale)
        assertEquals(WatermarkPosition.BOTTOM_LEFT, s.watermarkPosition)
        assertEquals(ImageQualityLevel.HIGH, s.imageQuality)
        assertEquals(CaptureAspectRatio.RATIO_4_3, s.aspectRatio)
        assertEquals(WatermarkTemplateRegistry.DEFAULT_ID, s.watermarkTemplateId)
        assertTrue(s.showDate && s.showWeekday && s.use24HourFormat)
        assertEquals(false, s.showGridLines)
    }

    @Test
    fun fontScale_followSystemIsClamped_fixedLevelsIgnoreSystem() {
        assertEquals(0.85f, FontScaleLevel.FOLLOW_SYSTEM.resolveFactor(0.5f))
        assertEquals(1.5f, FontScaleLevel.FOLLOW_SYSTEM.resolveFactor(2.0f))
        assertEquals(1.15f, FontScaleLevel.FOLLOW_SYSTEM.resolveFactor(1.15f))
        assertEquals(1.0f, FontScaleLevel.STANDARD.resolveFactor(2.0f))
        assertEquals(1.2f, FontScaleLevel.LARGE.resolveFactor(0.5f))
        assertEquals(1.4f, FontScaleLevel.EXTRA_LARGE.resolveFactor(1.0f))
    }

    @Test
    fun aspectRatio_fromNameFallbackAndLocalizableFull() {
        assertEquals(CaptureAspectRatio.RATIO_16_9, CaptureAspectRatio.fromName("RATIO_16_9"))
        assertEquals(CaptureAspectRatio.RATIO_4_3, CaptureAspectRatio.fromName("bogus"))
        assertEquals(CaptureAspectRatio.RATIO_4_3, CaptureAspectRatio.fromName(null))
        assertEquals("只有全屏需要按语言显示", listOf(CaptureAspectRatio.FULL), CaptureAspectRatio.entries.filter { it.labelRes != null })
        assertNull(CaptureAspectRatio.FULL.portraitWidth)
        assertEquals(listOf(95, 85), ImageQualityLevel.entries.map { it.jpegQuality })
    }
}
