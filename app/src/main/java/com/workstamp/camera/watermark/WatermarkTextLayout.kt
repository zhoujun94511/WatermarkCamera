package com.workstamp.camera.watermark

import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.ceil

/**
 * 水印多行文本排版工具：封装 StaticLayout，保证地点超长时自动换行且不截断。
 */
object WatermarkTextLayout {

    fun buildMultiLineLayout(
        text: String,
        paint: TextPaint,
        maxWidthPx: Int,
        lineSpacingExtraPx: Float = 0f,
    ): StaticLayout {
        val safeWidth = maxWidthPx.coerceAtLeast(1)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(lineSpacingExtraPx, 1.0f)
            .build()
    }

    /**
     * 计算多行 StaticLayout 实际占用的最大行宽，用于紧凑外框与边界校验。
     */
    fun actualMaxLineWidth(layout: StaticLayout): Float {
        var maxW = 0f
        for (i in 0 until layout.lineCount) {
            val w = layout.getLineWidth(i)
            if (w > maxW) maxW = w
        }
        return ceil(maxW)
    }
}
