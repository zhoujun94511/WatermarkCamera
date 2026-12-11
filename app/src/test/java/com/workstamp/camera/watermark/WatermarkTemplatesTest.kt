package com.workstamp.camera.watermark

import com.workstamp.camera.model.CaptureAspectRatio
import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.FieldSpec
import com.workstamp.camera.watermark.templates.BigTimePainter
import com.workstamp.camera.watermark.templates.InfoStripPainter
import com.workstamp.camera.watermark.templates.MinimalPainter
import com.workstamp.camera.watermark.templates.WorkCardPainter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WatermarkTemplatesTest {

    private val measurer = FakeTextMeasurer

    private val longLocation = "示例省示例市示例区示例街道示例社区示例路一百二十八号示例大厦东门南侧示例停车场入口"

    private fun texts(layout: TemplateLayout) = layout.elements.filterIsInstance<WatermarkElement.Text>().map { it.text }

    @Test
    fun infoStrip_spansFullWidthAndTruncatesLongLocation() {
        val config = WatermarkConfig(timeText = "08:23", dateWeekdayText = "2026/12/09 星期三", locationText = longLocation)
        val layout = InfoStripPainter.layout(1080, 2400, config, measurer)
        val strip = layout.elements.filterIsInstance<WatermarkElement.Block>().first()
        assertEquals(0f, strip.bounds.left, 0.01f)
        assertEquals(1080f, strip.bounds.right, 0.01f)
        assertEquals(2400f, strip.bounds.bottom, 0.01f)
        assertTrue(texts(layout).any { it.endsWith(TemplateKit.ELLIPSIS) })
    }

    @Test
    fun layouts_areRegisteredByJsonLayoutId() {
        assertSame(ClassicPainter, WatermarkLayouts.find("classic"))
        assertSame(BigTimePainter, WatermarkLayouts.find("bigtime"))
        assertSame(WorkCardPainter, WatermarkLayouts.find("card"))
        assertSame(InfoStripPainter, WatermarkLayouts.find("strip"))
        assertSame(MinimalPainter, WatermarkLayouts.find("minimal"))
        assertEquals(WatermarkLayouts.all.size, WatermarkLayouts.all.map { it.id }.toSet().size)
    }

    @Test
    fun workCard_rowsAndTitleFollowSpec() {
        val spec = WorkCardPainter.buildSpec(
            id = "patrol",
            label = "巡检记录",
            title = "设备巡检",
            fields = listOf(FieldSpec(FieldKey.LOCATION, "位置"), FieldSpec(FieldKey.TIME, "时间")),
            colors = mapOf("header" to 0xFFF5B70A.toInt()),
        )
        val config = WatermarkConfig(timeText = "08:23", dateWeekdayText = "2026/12/09 星期三", locationText = "示例市", template = spec)
        val layout = WorkCardPainter.layout(1080, 1440, config, measurer)
        assertEquals(listOf("设备巡检", "位置", "示例市", "时间", "08:23"), texts(layout))
        assertEquals(0xFFF5B70A.toInt(), layout.elements.filterIsInstance<WatermarkElement.Block>().first().color)
    }

    @Test
    fun metricsFromSpec_changeGeometry() {
        val base = WatermarkConfig(timeText = "08:23", dateWeekdayText = "", locationText = "示例市")
        val small = BigTimePainter.layout(3000, 4000, base, measurer)
        val big = BigTimePainter.layout(
            3000, 4000,
            base.copy(template = BigTimePainter.buildSpec("big", "大", metrics = mapOf("timeSize" to 0.25f))),
            measurer,
        )
        val timeOf = { l: TemplateLayout -> l.elements.filterIsInstance<WatermarkElement.Text>().first { it.text == "08:23" } }
        assertTrue(timeOf(big).sizePx > timeOf(small).sizePx * 1.5f)
    }

    @Test
    fun omittedFields_areNotRendered() {
        val noDate = InfoStripPainter.buildSpec("s", "S", fields = listOf(FieldSpec(FieldKey.TIME, "时间"), FieldSpec(FieldKey.LOCATION, "地点")))
        val config = WatermarkConfig(timeText = "08:23", dateWeekdayText = "2026/12/09 星期三", locationText = "示例市", template = noDate)
        assertEquals(listOf("08:23", "示例市"), texts(InfoStripPainter.layout(1080, 1440, config, measurer)))

        val minimal = MinimalPainter.buildSpec("m", "M", fields = listOf(FieldSpec(FieldKey.TIME, "时间"), FieldSpec(FieldKey.LOCATION, "地点")))
        assertEquals(listOf("08:23 · 示例市"), texts(MinimalPainter.layout(1080, 1440, config.copy(template = minimal), measurer)))

        val classic = ClassicPainter.buildSpec("c", "C", fields = listOf(FieldSpec(FieldKey.BADGE, "巡检"), FieldSpec(FieldKey.TIME, "时间"), FieldSpec(FieldKey.LOCATION, "地点")))
        val classicConfig = ClassicPainter.configFor(config.copy(template = classic))
        assertEquals("巡检", classicConfig.badgeText)
        assertEquals("", classicConfig.dateWeekdayText)
    }

    @Test
    fun painterFallsBackToLayoutDefaultsForForeignSpec() {
        val config = WatermarkConfig(timeText = "08:23", dateWeekdayText = "", locationText = "示例市")
        val layout = WorkCardPainter.layout(1080, 1440, config, measurer)
        assertEquals("card", WorkCardPainter.specFor(config.template).layout)
        assertTrue(texts(layout).contains("08:23"))
    }

    @Test
    fun plainLocation_dropsPrefixAndFallsBackWhenBlank() {
        val cfg = WatermarkConfig(timeText = "08:23", dateWeekdayText = "", locationText = "地点：示例市")
        assertEquals("示例市", cfg.plainLocationText)
        assertEquals("位置暂不可用", cfg.copy(locationText = " ").plainLocationText)
    }

    @Test
    fun persistedAspectRatio_fallsBackToDefaultWhenUnknown() {
        assertEquals(CaptureAspectRatio.FULL, CaptureAspectRatio.fromName("FULL"))
        assertEquals(CaptureAspectRatio.RATIO_4_3, CaptureAspectRatio.fromName("bogus"))
        assertEquals(CaptureAspectRatio.RATIO_4_3, CaptureAspectRatio.fromName(null))
    }

    @Test
    fun aspectRatios_useWideSensorOnlyFor16x9AndFull() {
        assertFalse(CaptureAspectRatio.RATIO_1_1.wideSensor)
        assertFalse(CaptureAspectRatio.RATIO_4_3.wideSensor)
        assertTrue(CaptureAspectRatio.RATIO_16_9.wideSensor)
        assertTrue(CaptureAspectRatio.FULL.wideSensor)
        assertEquals(null, CaptureAspectRatio.FULL.portraitWidth)
    }
}
