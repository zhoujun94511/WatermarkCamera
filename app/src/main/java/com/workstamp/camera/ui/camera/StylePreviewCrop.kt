package com.workstamp.camera.ui.camera

import com.workstamp.camera.watermark.BoxF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 样式面板缩略图的截取与留边（纯 JVM）：截取区域完整包含水印及边距；
 * 再按卡片宽高比计算留边后的画布尺寸，水印居中，按比例缩放显示时文字不会被裁掉。
 */
internal object StylePreviewCrop {

    data class Rect(val left: Int, val top: Int, val width: Int, val height: Int) {
        val right: Int get() = left + width
        val bottom: Int get() = top + height
    }

    fun compute(bounds: BoxF, canvasW: Int, canvasH: Int, margin: Float): Rect {
        val l = (bounds.left - margin).coerceAtLeast(0f)
        val t = (bounds.top - margin).coerceAtLeast(0f)
        val r = (bounds.right + margin).coerceAtMost(canvasW.toFloat())
        val b = (bounds.bottom + margin).coerceAtMost(canvasH.toFloat())
        if (r <= l || b <= t) return Rect(0, 0, canvasW, canvasH)
        val left = floor(l).toInt().coerceIn(0, canvasW - 1)
        val top = floor(t).toInt().coerceIn(0, canvasH - 1)
        val right = ceil(r).toInt().coerceIn(left + 1, canvasW)
        val bottom = ceil(b).toInt().coerceIn(top + 1, canvasH)
        return Rect(left, top, right - left, bottom - top)
    }

    /** 把 [cropW]×[cropH] 向 [targetAspect]（宽/高）补边后的尺寸，只增不减。 */
    fun paddedSize(cropW: Int, cropH: Int, targetAspect: Float): Pair<Int, Int> {
        if (targetAspect <= 0f || cropW <= 0 || cropH <= 0) return cropW to cropH
        return if (cropW.toFloat() / cropH > targetAspect) {
            cropW to maxOf(cropH, (cropW / targetAspect).roundToInt())
        } else {
            maxOf(cropW, (cropH * targetAspect).roundToInt()) to cropH
        }
    }
}
