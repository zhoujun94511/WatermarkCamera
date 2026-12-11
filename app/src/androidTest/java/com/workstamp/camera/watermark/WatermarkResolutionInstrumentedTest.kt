package com.workstamp.camera.watermark

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.WatermarkPosition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * 真实 Android 设备三组不同分辨率水印合成集成测试：
 * 1. 1080×1440（竖屏基准分辨率）
 * 2. 3000×4000（12MP 高清竖屏 + 长地址自动换行）
 * 3. 4000×3000（12MP 高清横屏 + 特大字体 1.4x + 左上角模式）
 */
class WatermarkResolutionInstrumentedTest {

    private val processor = WatermarkBitmapProcessor()

    @Test
    fun renderWatermarks_acrossThreeResolutions_preserveResolutionAndBounds(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "wm_test_samples").apply { mkdirs() }

        val cases = listOf(
            Triple(
                "1080x1440_standard",
                1080 to 1440,
                WatermarkConfig(
                    timeText = "08:23",
                    dateWeekdayText = "2026/12/09 星期三",
                    locationText = "示例市 · 示例小区",
                    fontScale = FontScaleLevel.STANDARD.factor,
                    position = WatermarkPosition.BOTTOM_LEFT,
                ),
            ),
            Triple(
                "3000x4000_highres_multiline",
                3000 to 4000,
                WatermarkConfig(
                    timeText = "08:23",
                    dateWeekdayText = "2026/12/09 星期三",
                    locationText = "示例省示例市示例区示例路示例小区物业服务中心东门巡逻值班岗亭",
                    fontScale = FontScaleLevel.LARGE.factor,
                    position = WatermarkPosition.BOTTOM_LEFT,
                ),
            ),
            Triple(
                "4000x3000_landscape_xl_topleft",
                4000 to 3000,
                WatermarkConfig(
                    timeText = "14:05",
                    dateWeekdayText = "2026/12/10 星期四",
                    locationText = "示例市 · 示例小区",
                    fontScale = FontScaleLevel.EXTRA_LARGE.factor,
                    position = WatermarkPosition.TOP_LEFT,
                ),
            ),
        )

        for ((name, size, config) in cases) {
            val (w, h) = size
            val src = File(dir, "${name}_src.jpg")
            val out = File(dir, "${name}_out.jpg")
            createSolidTestJpeg(src, w, h)

            val result = processor.process(
                sourceFile = src,
                outputFile = out,
                config = config,
                jpegQuality = 95,
            )

            // 严格保留原始分辨率，绝不降采样
            assertEquals("Width mismatch for $name", w, result.width)
            assertEquals("Height mismatch for $name", h, result.height)
            assertTrue("Output file empty for $name", out.exists() && out.length() > 10_000L)

            // 回读输出 JPEG 尺寸核验
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(out.absolutePath, bounds)
            assertEquals(w, bounds.outWidth)
            assertEquals(h, bounds.outHeight)

            // 水印边界严格在画布内部
            assertTrue(result.bounds.left >= 0f)
            assertTrue(result.bounds.top >= 0f)
            assertTrue(result.bounds.right <= w.toFloat() + 1f)
            assertTrue(result.bounds.bottom <= h.toFloat() + 1f)

            src.delete()
            out.delete()
        }
    }

    @Test
    fun renderWatermark_rotatesExif90UprightBeforeDrawing(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "wm_test_exif").apply { mkdirs() }
        val src = File(dir, "rot90_src.jpg")
        val out = File(dir, "rot90_out.jpg")

        // 原始像素 1440×1080 + EXIF ROTATE_90 -> 归正后应为 1080×1440 竖图
        createSolidTestJpeg(src, 1440, 1080)
        ExifInterface(src.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val result = processor.process(
            sourceFile = src,
            outputFile = out,
            config = WatermarkConfig(
                timeText = "08:23",
                dateWeekdayText = "2026/12/09 星期三",
                locationText = "示例市 · 示例小区",
            ),
        )

        assertEquals(1080, result.width)
        assertEquals(1440, result.height)
        src.delete()
        out.delete()
    }

    private fun createSolidTestJpeg(file: File, width: Int, height: Int) {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.rgb(92, 106, 120))
            FileOutputStream(file).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
        } finally {
            bmp.recycle()
        }
    }
}
