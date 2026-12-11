package com.workstamp.camera.watermark

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import com.workstamp.camera.model.WatermarkPosition
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 平台无关的浮点矩形框（确保纯 JVM 单元测试与 Android 真机渲染几何完全一致）。
 */
data class BoxF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun width(): Float = right - left
    fun height(): Float = bottom - top
    fun centerX(): Float = (left + right) / 2f
    fun centerY(): Float = (top + bottom) / 2f
    fun toRectF(): RectF = RectF(left, top, right, bottom)
}

/**
 * 文本度量抽象：默认使用 Android Paint + StaticLayout，
 * 同时允许纯 JVM 单元测试传入确定性度量器验证边界与换行几何。
 */
interface WatermarkTextMeasurer {
    fun measureSingleLineWidth(text: String, textSizePx: Float, bold: Boolean): Float
    fun measureLineHeight(textSizePx: Float, bold: Boolean): Float
    fun measureMultiLine(
        text: String,
        textSizePx: Float,
        maxWidthPx: Int,
        lineSpacingExtraPx: Float,
        basisPx: Float = 0f,
    ): MultiLineMetrics

    data class MultiLineMetrics(
        val widthPx: Float,
        val heightPx: Float,
        val lineCount: Int,
        val staticLayout: StaticLayout? = null,
    )
}

/**
 * Android 平台真实文本度量器（预览与成片共用）。
 */
class AndroidWatermarkTextMeasurer(
    private val style: WatermarkStyle = WatermarkStyle(),
) : WatermarkTextMeasurer {

    override fun measureSingleLineWidth(text: String, textSizePx: Float, bold: Boolean): Float {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        return paint.measureText(text)
    }

    override fun measureLineHeight(textSizePx: Float, bold: Boolean): Float {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val fm = paint.fontMetrics
        return fm.descent - fm.ascent
    }

    override fun measureMultiLine(
        text: String,
        textSizePx: Float,
        maxWidthPx: Int,
        lineSpacingExtraPx: Float,
        basisPx: Float,
    ): WatermarkTextMeasurer.MultiLineMetrics {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            color = this@AndroidWatermarkTextMeasurer.style.infoTextColor
            typeface = Typeface.DEFAULT
            if (basisPx > 0f) {
                val shadowRadius = basisPx * this@AndroidWatermarkTextMeasurer.style.textShadowRadiusRatio
                val shadowDy = basisPx * this@AndroidWatermarkTextMeasurer.style.textShadowDyRatio
                setShadowLayer(shadowRadius, 0f, shadowDy, this@AndroidWatermarkTextMeasurer.style.textShadowColor)
            }
        }
        val sl = WatermarkTextLayout.buildMultiLineLayout(text, paint, maxWidthPx, lineSpacingExtraPx)
        return WatermarkTextMeasurer.MultiLineMetrics(
            widthPx = WatermarkTextLayout.actualMaxLineWidth(sl),
            heightPx = sl.height.toFloat(),
            lineCount = sl.lineCount,
            staticLayout = sl,
        )
    }
}

/**
 * 已完成坐标与尺寸计算的水印布局结果。
 * 预览 View 与成片离屏 Canvas 直接按此布局绘制，保证 100% 几何一致。
 */
data class WatermarkLayout(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val basisPx: Float,
    val config: WatermarkConfig,
    val style: WatermarkStyle,
    val badgeTextSizePx: Float,
    val timeTextSizePx: Float,
    val infoTextSizePx: Float,
    val capsuleCornerRadiusPx: Float,
    val decorationLineRect: BoxF,
    val badgeRect: BoxF,
    val timeRect: BoxF,
    val dateTopPx: Float?,
    val dateLeftPx: Float,
    val dateHeightPx: Float,
    val locationLeftPx: Float,
    val locationTopPx: Float,
    val locationMaxWidthPx: Int,
    val locationMetrics: WatermarkTextMeasurer.MultiLineMetrics,
    val totalBounds: BoxF,
) {
    companion object {
        /**
         * 统一水印布局计算入口（先算布局、再执行绘制）。
         */
        fun create(
            canvasWidth: Int,
            canvasHeight: Int,
            config: WatermarkConfig,
            style: WatermarkStyle = WatermarkStyle(),
            measurer: WatermarkTextMeasurer = AndroidWatermarkTextMeasurer(style),
        ): WatermarkLayout {
            val w = canvasWidth.coerceAtLeast(1)
            val h = canvasHeight.coerceAtLeast(1)
            val basis = min(w, h).toFloat()
            val scale = config.fontScale.coerceIn(0.85f, 1.5f)

            val hMargin = basis * style.horizontalMarginRatio
            val vMargin = basis * style.verticalMarginRatio
            val lineW = max(2f, basis * style.decorationLineWidthRatio)
            val lineGap = basis * style.decorationLineGapRatio
            val corner = basis * style.capsuleCornerRadiusRatio

            val contentLeft = hMargin + lineW + lineGap
            val maxAvailableContentW = (w - contentLeft - hMargin).coerceAtLeast(1f)

            // 先按目标字体倍率计算胶囊字号；若特大字体导致第一行胶囊超宽，自动等比收敛以防越界裁切
            var effectiveScale = scale
            var badgeSize = basis * style.badgeTextSizeRatio * effectiveScale
            var timeSize = basis * style.timeTextSizeRatio * effectiveScale
            var badgePadH = basis * style.badgeHorizontalPaddingRatio * effectiveScale
            var timePadH = basis * style.timeHorizontalPaddingRatio * effectiveScale

            var badgeTextW = measurer.measureSingleLineWidth(config.badgeText, badgeSize, bold = true)
            var timeTextW = measurer.measureSingleLineWidth(config.timeText, timeSize, bold = true)
            var badgeW = badgeTextW + badgePadH * 2f
            var timeW = timeTextW + timePadH * 2f
            if (badgeW + timeW > maxAvailableContentW) {
                val shrink = maxAvailableContentW / (badgeW + timeW)
                effectiveScale *= shrink
                badgeSize *= shrink
                timeSize *= shrink
                badgePadH *= shrink
                timePadH *= shrink
                badgeTextW *= shrink
                timeTextW *= shrink
                badgeW = badgeTextW + badgePadH * 2f
                timeW = timeTextW + timePadH * 2f
            }

            val capsulePadV = basis * style.capsuleVerticalPaddingRatio * effectiveScale
            val capsuleTextH = max(
                measurer.measureLineHeight(badgeSize, bold = true),
                measurer.measureLineHeight(timeSize, bold = true),
            )
            val capsuleH = capsuleTextH + capsulePadV * 2f

            var infoSize = basis * style.infoTextSizeRatio * effectiveScale
            val rowGap1 = basis * style.rowGapAfterCapsuleRatio
            val rowGap2 = basis * style.rowGapBetweenInfoRatio
            val lineSpacing = basis * style.locationLineSpacingRatio

            val hasDate = config.dateWeekdayText.isNotBlank()
            if (hasDate) {
                val dateW = measurer.measureSingleLineWidth(config.dateWeekdayText, infoSize, bold = false)
                if (dateW > maxAvailableContentW && dateW > 0f) {
                    infoSize *= (maxAvailableContentW / dateW)
                }
            }
            val dateH = if (hasDate) measurer.measureLineHeight(infoSize, bold = false) else 0f

            // 地点宽度：在画布宽度首选占比与最大可用宽之间取小，保证大字体也能合理换行且绝不越界
            val preferredLocW = w * style.preferredLocationWidthFraction * max(1f, effectiveScale * 0.92f)
            val locationMaxW = ceil(min(preferredLocW, maxAvailableContentW)).toInt().coerceAtLeast(1)
            val locationMetrics = measurer.measureMultiLine(
                text = config.formattedLocationLine,
                textSizePx = infoSize,
                maxWidthPx = locationMaxW,
                lineSpacingExtraPx = lineSpacing,
                basisPx = basis,
            )

            // 计算整体高度
            var totalH = capsuleH
            if (hasDate) {
                totalH += rowGap1 + dateH + rowGap2
            } else {
                totalH += rowGap1
            }
            totalH += locationMetrics.heightPx

            // 根据用户选择的锚点位置（默认左下角，可选左上角）确定顶部起点，并安全钳位防极端高度崩溃
            val rawTop = when (config.position) {
                WatermarkPosition.BOTTOM_LEFT -> h - vMargin - totalH
                WatermarkPosition.TOP_LEFT -> vMargin
            }
            val minTop = vMargin * 0.5f
            val maxTop = (h - totalH - minTop).coerceAtLeast(0f)
            val top = if (maxTop >= minTop) {
                rawTop.coerceIn(minTop, maxTop)
            } else {
                0f
            }

            val badgeRect = BoxF(contentLeft, top, contentLeft + badgeW, top + capsuleH)
            val timeRect = BoxF(badgeRect.right, top, badgeRect.right + timeW, top + capsuleH)

            val dateTop = if (hasDate) top + capsuleH + rowGap1 else null
            val locationTop = if (hasDate) {
                (dateTop ?: top) + dateH + rowGap2
            } else {
                top + capsuleH + rowGap1
            }

            val lineBottom = (locationTop + locationMetrics.heightPx).coerceAtMost(h.toFloat())
            val decorationLineRect = BoxF(hMargin, top, hMargin + lineW, lineBottom)

            val maxRight = max(
                timeRect.right,
                contentLeft + locationMetrics.widthPx,
            ).coerceAtMost(w.toFloat())
            val totalBounds = BoxF(hMargin, top, maxRight, lineBottom)

            return WatermarkLayout(
                canvasWidth = w,
                canvasHeight = h,
                basisPx = basis,
                config = config,
                style = style,
                badgeTextSizePx = badgeSize,
                timeTextSizePx = timeSize,
                infoTextSizePx = infoSize,
                capsuleCornerRadiusPx = corner,
                decorationLineRect = decorationLineRect,
                badgeRect = badgeRect,
                timeRect = timeRect,
                dateTopPx = dateTop,
                dateLeftPx = contentLeft,
                dateHeightPx = dateH,
                locationLeftPx = contentLeft,
                locationTopPx = locationTop,
                locationMaxWidthPx = locationMaxW,
                locationMetrics = locationMetrics,
                totalBounds = totalBounds,
            )
        }
    }
}
