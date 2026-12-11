package com.workstamp.camera.watermark

import androidx.exifinterface.media.ExifInterface
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.utils.BitmapUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.min

class WatermarkLayoutTest {

    /**
     * 确定性纯 JVM 文本度量器（按字符宽约等于字号、ASCII 宽约 0.58×字号计算），
     * 用于验证几何布局、换行、四档字体倍率与防越界钳位。
     */
    private val jvmMeasurer = object : WatermarkTextMeasurer {
        override fun measureSingleLineWidth(text: String, textSizePx: Float, bold: Boolean): Float {
            val weightFactor = if (bold) 1.05f else 1.0f
            return text.sumOf { ch ->
                (if (ch.code < 128) 0.58 else 1.0) * textSizePx * weightFactor
            }.toFloat()
        }

        override fun measureLineHeight(textSizePx: Float, bold: Boolean): Float = textSizePx * 1.18f

        override fun measureMultiLine(
            text: String,
            textSizePx: Float,
            maxWidthPx: Int,
            lineSpacingExtraPx: Float,
            basisPx: Float,
        ): WatermarkTextMeasurer.MultiLineMetrics {
            val singleLineW = measureSingleLineWidth(text, textSizePx, bold = false)
            val lines = ceil((singleLineW / maxWidthPx.coerceAtLeast(1)).toDouble()).toInt().coerceAtLeast(1)
            val lineH = measureLineHeight(textSizePx, bold = false)
            val totalH = lines * lineH + (lines - 1) * lineSpacingExtraPx
            val actualW = min(singleLineW, maxWidthPx.toFloat())
            return WatermarkTextMeasurer.MultiLineMetrics(
                widthPx = actualW,
                heightPx = totalH,
                lineCount = lines,
            )
        }
    }

    @Test
    fun threeResolutions_preserveProportionalScalingAndStayInBounds() {
        val resolutions = listOf(
            1080 to 1440,
            3000 to 4000,
            4000 to 3000, // 横屏高分辨率
        )
        val config = WatermarkConfig(
            timeText = "08:23",
            dateWeekdayText = "2026/12/09 星期三",
            locationText = "示例市 · 示例小区",
            fontScale = FontScaleLevel.STANDARD.factor,
            position = WatermarkPosition.BOTTOM_LEFT,
        )

        val ratios = mutableListOf<Float>()
        for ((w, h) in resolutions) {
            val layout = WatermarkLayout.create(w, h, config, measurer = jvmMeasurer)
            // 严格不越界
            assertTrue("left>=0 for ${w}x$h", layout.totalBounds.left >= 0f)
            assertTrue("top>=0 for ${w}x$h", layout.totalBounds.top >= 0f)
            assertTrue("right<=w for ${w}x$h", layout.totalBounds.right <= w.toFloat() + 0.5f)
            assertTrue("bottom<=h for ${w}x$h", layout.totalBounds.bottom <= h.toFloat() + 0.5f)
            // 时间字体大于日期地点字体
            assertTrue(layout.timeTextSizePx > layout.infoTextSizePx)
            // 左下角定位：整体位于画布下半部
            assertTrue(layout.totalBounds.top > h * 0.5f)
            // 记录字号相对短边的比例，跨分辨率应完全一致
            ratios += layout.timeTextSizePx / min(w, h).toFloat()
        }
        assertEquals(ratios[0], ratios[1], 0.001f)
        assertEquals(ratios[1], ratios[2], 0.001f)
    }

    @Test
    fun longAddress_wrapsToMultipleLinesAndStretchesDecorationLine() {
        val shortCfg = WatermarkConfig(
            timeText = "08:23",
            dateWeekdayText = "2026/12/09 星期三",
            locationText = "北京市 · 东城区",
        )
        val longCfg = WatermarkConfig(
            timeText = "08:23",
            dateWeekdayText = "2026/12/09 星期三",
            locationText = "示例省示例市示例区示例路示例小区物业服务中心东门巡逻值班岗亭",
        )

        val shortLayout = WatermarkLayout.create(1080, 1440, shortCfg, measurer = jvmMeasurer)
        val longLayout = WatermarkLayout.create(1080, 1440, longCfg, measurer = jvmMeasurer)

        assertTrue("Expected multi-line wrap", longLayout.locationMetrics.lineCount >= 2)
        assertTrue(longLayout.decorationLineRect.height() > shortLayout.decorationLineRect.height())
        assertTrue(longLayout.totalBounds.right <= 1080f)
    }

    @Test
    fun fourFontScaleLevels_scaleMonotonicallyWithoutClipping() {
        val factors = listOf(
            FontScaleLevel.FOLLOW_SYSTEM.resolveFactor(0.9f),
            FontScaleLevel.STANDARD.factor,
            FontScaleLevel.LARGE.factor,
            FontScaleLevel.EXTRA_LARGE.factor,
        )
        val sizes = factors.map { scale ->
            val cfg = WatermarkConfig(
                timeText = "08:23",
                dateWeekdayText = "2026/12/09 星期三",
                locationText = "示例市 · 示例小区",
                fontScale = scale,
            )
            val layout = WatermarkLayout.create(1080, 1440, cfg, measurer = jvmMeasurer)
            assertTrue("Font $scale clipped right", layout.totalBounds.right <= 1080f + 0.5f)
            assertTrue("Font $scale clipped bottom", layout.totalBounds.bottom <= 1440f + 0.5f)
            layout.timeTextSizePx
        }
        assertTrue(sizes[0] < sizes[1] && sizes[1] < sizes[2] && sizes[2] < sizes[3])
    }

    @Test
    fun topLeftPositionAndHiddenDate_adjustLayoutCorrectly() {
        val topLeftCfg = WatermarkConfig(
            timeText = "08:23",
            dateWeekdayText = "",
            locationText = "示例市 · 示例小区",
            position = WatermarkPosition.TOP_LEFT,
        )
        val layout = WatermarkLayout.create(1080, 1440, topLeftCfg, measurer = jvmMeasurer)
        assertTrue(layout.totalBounds.top < 1440f * 0.2f)
        assertNull(layout.dateTopPx)
    }

    @Test
    fun exifOrientationToTransform_mapsAllStandardRotations() {
        assertEquals(0, BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_NORMAL).rotationDegrees)
        assertEquals(90, BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_ROTATE_90).rotationDegrees)
        assertEquals(180, BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_ROTATE_180).rotationDegrees)
        assertEquals(270, BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_ROTATE_270).rotationDegrees)
        assertTrue(BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_FLIP_HORIZONTAL).flipHorizontal)

        val transpose = BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_TRANSPOSE)
        assertEquals(270, transpose.rotationDegrees)
        assertTrue(transpose.flipHorizontal)

        val transverse = BitmapUtils.orientationToTransform(ExifInterface.ORIENTATION_TRANSVERSE)
        assertEquals(90, transverse.rotationDegrees)
        assertTrue(transverse.flipHorizontal)
    }

    @Test
    fun extremeSmallCanvasAndUltraLongAddress_doesNotCrashCoerceIn() {
        val cfg = WatermarkConfig(
            timeText = "08:23",
            dateWeekdayText = "2026/12/10 星期四",
            locationText = "示例省示例市示例区示例路示例小区物业服务中心东门巡逻值班岗亭超长超长超长测试文本用于触发极端换行高度超过画布高度边界保护",
            fontScale = FontScaleLevel.EXTRA_LARGE.factor,
            position = WatermarkPosition.BOTTOM_LEFT,
        )
        val layout = WatermarkLayout.create(400, 180, cfg, measurer = jvmMeasurer)
        assertTrue(layout.totalBounds.top >= 0f)
        assertTrue(layout.totalBounds.left >= 0f)
        assertTrue(layout.totalBounds.right <= 400f + 0.5f)
        assertTrue(layout.totalBounds.bottom <= 180f + 0.5f)
    }
}
