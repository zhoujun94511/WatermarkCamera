package com.workstamp.camera.watermark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream

/**
 * 核心水印渲染器：预览自定义 View 与最终成片离屏 Canvas 共用同一套绘制方法。
 * 职责清晰拆分：
 * - createWatermarkLayout()
 * - drawDecorationLine()
 * - drawCheckInLabel()
 * - drawTimeLabel()
 * - drawDateText()
 * - drawLocationText()
 * - exportWatermarkedImage()
 */
object WatermarkRenderer {

    fun createWatermarkLayout(
        canvasWidth: Int,
        canvasHeight: Int,
        config: WatermarkConfig,
        style: WatermarkStyle = WatermarkStyle(),
    ): WatermarkLayout = WatermarkLayout.create(
        canvasWidth = canvasWidth,
        canvasHeight = canvasHeight,
        config = config,
        style = style,
        measurer = AndroidWatermarkTextMeasurer(style),
    )

    fun draw(canvas: Canvas, layout: WatermarkLayout) {
        drawDecorationLine(canvas, layout)
        drawCheckInLabel(canvas, layout)
        drawTimeLabel(canvas, layout)
        drawDateText(canvas, layout)
        drawLocationText(canvas, layout)
    }

    /**
     * 1. 绘制左侧蓝紫色竖向装饰线。
     */
    fun drawDecorationLine(canvas: Canvas, layout: WatermarkLayout) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.accentLineColor
            style = Paint.Style.FILL
        }
        val radius = layout.decorationLineRect.width() / 2f
        canvas.drawRoundRect(layout.decorationLineRect.toRectF(), radius, radius, paint)
    }

    /**
     * 2. 绘制蓝紫色「打卡」标签（左圆角、右直角与时间白块无缝衔接）。
     */
    fun drawCheckInLabel(canvas: Canvas, layout: WatermarkLayout) {
        val r = layout.capsuleCornerRadiusPx
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.badgeBgColor
            style = Paint.Style.FILL
        }
        val path = Path().apply {
            addRoundRect(
                layout.badgeRect.toRectF(),
                floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r),
                Path.Direction.CW,
            )
        }
        canvas.drawPath(path, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.badgeTextColor
            textSize = layout.badgeTextSizePx
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val baseline = verticalCenterBaseline(layout.badgeRect, textPaint)
        canvas.drawText(layout.config.badgeText, layout.badgeRect.centerX(), baseline, textPaint)
    }

    /**
     * 3. 绘制纯白色时间区域与大号黑色时间文字（左直角、右圆角）。
     */
    fun drawTimeLabel(canvas: Canvas, layout: WatermarkLayout) {
        val r = layout.capsuleCornerRadiusPx
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.timeBgColor
            style = Paint.Style.FILL
        }
        val path = Path().apply {
            addRoundRect(
                layout.timeRect.toRectF(),
                floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f),
                Path.Direction.CW,
            )
        }
        canvas.drawPath(path, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.timeTextColor
            textSize = layout.timeTextSizePx
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val baseline = verticalCenterBaseline(layout.timeRect, textPaint)
        canvas.drawText(layout.config.timeText, layout.timeRect.centerX(), baseline, textPaint)
    }

    /**
     * 4. 绘制第二行日期与星期（带轻度深色阴影确保亮背景下清晰可读）。
     */
    fun drawDateText(canvas: Canvas, layout: WatermarkLayout) {
        val top = layout.dateTopPx ?: return
        val text = layout.config.dateWeekdayText
        if (text.isBlank()) return

        val paint = createInfoTextPaint(layout)
        val fm = paint.fontMetrics
        val baseline = top - fm.ascent
        canvas.drawText(text, layout.dateLeftPx, baseline, paint)
    }

    /**
     * 5. 绘制第三行及后续地点文字（优先复用布局阶段已构建的 StaticLayout，避免重复分配）。
     */
    fun drawLocationText(canvas: Canvas, layout: WatermarkLayout) {
        val staticLayout = layout.locationMetrics.staticLayout ?: run {
            val paint = createInfoTextPaint(layout)
            val lineSpacing = layout.basisPx * layout.style.locationLineSpacingRatio
            WatermarkTextLayout.buildMultiLineLayout(
                text = layout.config.formattedLocationLine,
                paint = paint,
                maxWidthPx = layout.locationMaxWidthPx,
                lineSpacingExtraPx = lineSpacing,
            )
        }
        canvas.save()
        canvas.translate(layout.locationLeftPx, layout.locationTopPx)
        staticLayout.draw(canvas)
        canvas.restore()
    }

    /**
     * 在已归正的可变位图上按 [WatermarkConfig.template] 绘制水印并输出为 JPEG 文件，返回水印占用区域。
     */
    fun exportWatermarkedImage(
        mutableBitmap: Bitmap,
        config: WatermarkConfig,
        outputFile: File,
        jpegQuality: Int = 95,
    ): BoxF {
        val canvas = Canvas(mutableBitmap)
        val bounds = WatermarkLayouts.painterFor(config.template)
            .render(canvas, mutableBitmap.width, mutableBitmap.height, config)
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            val ok = mutableBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(70, 100), fos)
            if (!ok) {
                throw IllegalStateException("JPEG 压缩输出失败")
            }
            fos.flush()
        }
        return bounds
    }

    private fun createInfoTextPaint(layout: WatermarkLayout): TextPaint {
        val shadowRadius = layout.basisPx * layout.style.textShadowRadiusRatio
        val shadowDy = layout.basisPx * layout.style.textShadowDyRatio
        return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layout.style.infoTextColor
            textSize = layout.infoTextSizePx
            typeface = Typeface.DEFAULT
            setShadowLayer(shadowRadius, 0f, shadowDy, layout.style.textShadowColor)
        }
    }

    private fun verticalCenterBaseline(rect: BoxF, paint: Paint): Float {
        val fm = paint.fontMetrics
        return rect.centerY() - (fm.ascent + fm.descent) / 2f
    }
}
