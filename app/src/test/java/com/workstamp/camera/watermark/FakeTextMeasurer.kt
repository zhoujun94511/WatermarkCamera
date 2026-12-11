package com.workstamp.camera.watermark

import kotlin.math.ceil
import kotlin.math.min

/** JVM 单测用文本度量：ASCII 按 0.58 字宽、其余按 1 字宽估算，行高 1.18 倍字号。 */
object FakeTextMeasurer : WatermarkTextMeasurer {
    override fun measureSingleLineWidth(text: String, textSizePx: Float, bold: Boolean): Float {
        val weight = if (bold) 1.05f else 1.0f
        return text.sumOf { ch -> (if (ch.code < 128) 0.58 else 1.0) * textSizePx * weight }.toFloat()
    }

    override fun measureLineHeight(textSizePx: Float, bold: Boolean): Float = textSizePx * 1.18f

    override fun measureMultiLine(
        text: String,
        textSizePx: Float,
        maxWidthPx: Int,
        lineSpacingExtraPx: Float,
        basisPx: Float,
    ): WatermarkTextMeasurer.MultiLineMetrics {
        val singleW = measureSingleLineWidth(text, textSizePx, bold = false)
        val lines = ceil((singleW / maxWidthPx.coerceAtLeast(1)).toDouble()).toInt().coerceAtLeast(1)
        val lineH = measureLineHeight(textSizePx, bold = false)
        return WatermarkTextMeasurer.MultiLineMetrics(
            widthPx = min(singleW, maxWidthPx.toFloat()),
            heightPx = lines * lineH + (lines - 1) * lineSpacingExtraPx,
            lineCount = lines,
        )
    }
}
