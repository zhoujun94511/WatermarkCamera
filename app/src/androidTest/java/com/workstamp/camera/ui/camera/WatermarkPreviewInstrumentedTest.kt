package com.workstamp.camera.ui.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.watermark.WatermarkConfigFactory
import com.workstamp.camera.watermark.WatermarkLayouts
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真机：样式缩略图截取包含每个样式的完整水印；取景实时水印在四个持机方向下都能绘制，横持时水印位置随之旋转。
 */
class WatermarkPreviewInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun config(templateId: String, lang: ContentLanguage, position: WatermarkPosition = WatermarkPosition.BOTTOM_LEFT) =
        WatermarkConfigFactory.create(
            nowMs = 1_765_260_300_000L,
            settings = AppSettings(watermarkTemplateId = templateId, watermarkPosition = position),
            locationText = if (lang == ContentLanguage.EN) "Sample City · Sample Rd" else "示例市 · 示例路",
            systemFontScale = 1f,
            lang = lang,
        )

    @Test
    fun styleThumbnailCrop_containsWholeWatermark_forEveryTemplateAndLanguage() {
        WatermarkTemplateRegistry.install(context)
        val w = 720
        val h = 960
        for (template in WatermarkTemplateRegistry.templates) {
            for (lang in ContentLanguage.entries) {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val cfg = config(template.id, lang)
                    val b = WatermarkLayouts.painterFor(cfg.template).render(Canvas(bmp), w, h, cfg)
                    val crop = StylePreviewCrop.compute(b, w, h, margin = w * 0.03f)
                    val tag = "${template.id}/$lang bounds=$b crop=$crop"
                    assertTrue(tag, crop.left <= b.left && crop.top <= b.top + 0.5f)
                    assertTrue(tag, crop.right >= b.right - 0.5f && crop.bottom >= b.bottom - 0.5f)
                    assertTrue(tag, crop.right <= w && crop.bottom <= h)
                } finally {
                    bmp.recycle()
                }
            }
        }
    }

    @Test
    fun overlayDrawsInEveryOrientation_andMovesWithRotation() {
        WatermarkTemplateRegistry.install(context)
        val w = 600
        val h = 800
        val view = WatermarkOverlayView(context)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.setConfig(config(WatermarkTemplateRegistry.DEFAULT_ID, ContentLanguage.ZH))

        val inkCentroids = listOf(0, 90, 180, 270).associateWith { degrees ->
            view.setOrientationDegrees(degrees)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bmp))
                inkCentroid(bmp)
            } finally {
                bmp.recycle()
            }
        }
        inkCentroids.forEach { (deg, c) -> assertTrue("方向 $deg 未绘制水印", c != null) }
        val c0 = inkCentroids.getValue(0)!!
        val c90 = inkCentroids.getValue(90)!!
        val c180 = inkCentroids.getValue(180)!!
        val c270 = inkCentroids.getValue(270)!!
        // 竖持左下角水印在下半屏左侧；倒持在上半屏右侧；顺时针横持（左边是照片的上方）落在右半屏下方，逆时针横持落在左半屏上方
        assertTrue("0°=$c0", c0.second > h / 2f && c0.first < w / 2f)
        assertTrue("180°=$c180", c180.second < h / 2f && c180.first > w / 2f)
        assertTrue("90°=$c90", c90.first > w / 2f)
        assertTrue("270°=$c270", c270.first < w / 2f)
        assertFalse(c90 == c270)
    }

    /** 非透明像素的重心，用于判断水印落在哪个角。 */
    private fun inkCentroid(bmp: Bitmap): Pair<Float, Float>? {
        var sx = 0.0
        var sy = 0.0
        var n = 0
        for (y in 0 until bmp.height step 4) {
            for (x in 0 until bmp.width step 4) {
                if (Color.alpha(bmp.getPixel(x, y)) > 0) {
                    sx += x
                    sy += y
                    n++
                }
            }
        }
        return if (n == 0) null else (sx / n).toFloat() to (sy / n).toFloat()
    }
}
