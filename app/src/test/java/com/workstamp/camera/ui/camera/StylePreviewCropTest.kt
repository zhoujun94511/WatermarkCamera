package com.workstamp.camera.ui.camera

import com.workstamp.camera.watermark.BoxF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 样式缩略图截取：必须完整包含水印且不越出画布；留边后达到卡片比例且只增不减。 */
class StylePreviewCropTest {

    private val w = 720
    private val h = 960

    private fun assertContains(crop: StylePreviewCrop.Rect, b: BoxF) {
        assertTrue("$crop 未包含 $b", crop.left <= b.left && crop.top <= b.top && crop.right >= b.right && crop.bottom >= b.bottom)
        assertTrue("$crop 越出画布", crop.left >= 0 && crop.top >= 0 && crop.right <= w && crop.bottom <= h)
    }

    @Test
    fun wideWatermark_isNotCutOnTheRight() {
        // 大字时间 / 极简：旧算法按卡片比例从左缘截取，会截掉右侧
        val b = BoxF(30f, 760f, 600f, 900f)
        val crop = StylePreviewCrop.compute(b, w, h, margin = 20f)
        assertContains(crop, b)
        assertEquals(10, crop.left)
        assertEquals(620, crop.right)
    }

    @Test
    fun fullWidthStrip_atBottomEdge_keepsWholeStrip() {
        val b = BoxF(0f, 820f, 720f, 960f)
        val crop = StylePreviewCrop.compute(b, w, h, margin = 20f)
        assertContains(crop, b)
        assertEquals(StylePreviewCrop.Rect(0, 800, 720, 160), crop)
    }

    @Test
    fun topLeftWatermark_clampedToCanvasOrigin() {
        val b = BoxF(5f, 5f, 400f, 150f)
        val crop = StylePreviewCrop.compute(b, w, h, margin = 30f)
        assertContains(crop, b)
        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
    }

    @Test
    fun fractionalBounds_roundOutward() {
        val b = BoxF(10.6f, 20.4f, 99.2f, 50.1f)
        val crop = StylePreviewCrop.compute(b, w, h, margin = 0f)
        assertEquals(StylePreviewCrop.Rect(10, 20, 90, 31), crop)
    }

    @Test
    fun degenerateBounds_fallBackToWholeCanvas() {
        val crop = StylePreviewCrop.compute(BoxF(800f, 1000f, 800f, 1000f), w, h, margin = 0f)
        assertEquals(StylePreviewCrop.Rect(0, 0, w, h), crop)
    }

    @Test
    fun paddedSize_reachesTargetAspectWithoutShrinking() {
        assertEquals("过宽时补高", 720 to 313, StylePreviewCrop.paddedSize(720, 160, 2.3f))
        assertEquals("过高时补宽", 460 to 200, StylePreviewCrop.paddedSize(300, 200, 2.3f))
        assertEquals(230 to 100, StylePreviewCrop.paddedSize(230, 100, 2.3f))
        assertEquals("无目标比例原样返回", 50 to 40, StylePreviewCrop.paddedSize(50, 40, 0f))
    }
}
