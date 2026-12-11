package com.workstamp.camera.watermark

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.FieldSpec
import com.workstamp.camera.watermark.spec.MetricDef
import com.workstamp.camera.watermark.spec.WatermarkLayoutType
import com.workstamp.camera.watermark.spec.WatermarkTemplateSpec
import com.workstamp.camera.watermark.spec.metric
import com.workstamp.camera.watermark.templates.BigTimePainter
import com.workstamp.camera.watermark.templates.InfoStripPainter
import com.workstamp.camera.watermark.templates.MinimalPainter
import com.workstamp.camera.watermark.templates.WorkCardPainter
import kotlin.math.max
import kotlin.math.min

/**
 * 水印模板绘制器：成片合成与样式面板缩略图共用，返回水印实际占用区域。
 */
interface WatermarkPainter {
    fun render(canvas: Canvas, width: Int, height: Int, config: WatermarkConfig): BoxF
}

/** 绘制器同时也是版式定义：样式 JSON 的 `layout` 取这里的 [WatermarkLayoutType.id]。 */
interface WatermarkLayoutPainter : WatermarkPainter, WatermarkLayoutType

object WatermarkLayouts {
    val all: List<WatermarkLayoutPainter> = listOf(ClassicPainter, BigTimePainter, WorkCardPainter, InfoStripPainter, MinimalPainter)

    private val byId: Map<String, WatermarkLayoutPainter> = all.associateBy { it.id }

    fun find(id: String?): WatermarkLayoutPainter? = byId[id]

    fun painterFor(spec: WatermarkTemplateSpec): WatermarkPainter = byId[spec.layout] ?: ClassicPainter
}

/** 经典打卡样式沿用原有布局与绘制实现，参数由样式配置映射为 [WatermarkStyle]。 */
object ClassicPainter : WatermarkLayoutPainter {

    private val base = WatermarkStyle()

    override val id = "classic"

    override val metricDefs: Map<String, MetricDef> = mapOf(
        "horizontalMargin" to metric(base.horizontalMarginRatio, 0f, 0.15f),
        "verticalMargin" to metric(base.verticalMarginRatio, 0f, 0.15f),
        "decorationLineWidth" to metric(base.decorationLineWidthRatio, 0f, 0.03f),
        "decorationLineGap" to metric(base.decorationLineGapRatio, 0f, 0.1f),
        "capsuleCornerRadius" to metric(base.capsuleCornerRadiusRatio, 0f, 0.06f),
        "badgeTextSize" to metric(base.badgeTextSizeRatio, 0.015f, 0.12f),
        "timeTextSize" to metric(base.timeTextSizeRatio, 0.015f, 0.12f),
        "badgeHorizontalPadding" to metric(base.badgeHorizontalPaddingRatio, 0f, 0.08f),
        "timeHorizontalPadding" to metric(base.timeHorizontalPaddingRatio, 0f, 0.08f),
        "capsuleVerticalPadding" to metric(base.capsuleVerticalPaddingRatio, 0f, 0.06f),
        "infoTextSize" to metric(base.infoTextSizeRatio, 0.015f, 0.1f),
        "rowGapAfterCapsule" to metric(base.rowGapAfterCapsuleRatio, 0f, 0.08f),
        "rowGapBetweenInfo" to metric(base.rowGapBetweenInfoRatio, 0f, 0.08f),
        "locationLineSpacing" to metric(base.locationLineSpacingRatio, 0f, 0.04f),
        "locationWidthFraction" to metric(base.preferredLocationWidthFraction, 0.3f, 1f),
        "textShadowRadius" to metric(base.textShadowRadiusRatio, 0f, 0.02f),
        "textShadowDy" to metric(base.textShadowDyRatio, 0f, 0.02f),
    )

    override val colorDefaults: Map<String, Int> = mapOf(
        "accentLine" to base.accentLineColor,
        "badgeBackground" to base.badgeBgColor,
        "badgeText" to base.badgeTextColor,
        "timeBackground" to base.timeBgColor,
        "timeText" to base.timeTextColor,
        "infoText" to base.infoTextColor,
        "textShadow" to base.textShadowColor,
    )

    override val supportedFields = setOf(FieldKey.BADGE, FieldKey.TIME, FieldKey.DATE, FieldKey.LOCATION)
    override val requiredFields = setOf(FieldKey.BADGE, FieldKey.TIME, FieldKey.LOCATION)
    override val defaultFields = listOf(
        FieldSpec(FieldKey.BADGE, FieldKey.BADGE.defaultLabel),
        FieldSpec(FieldKey.TIME, FieldKey.TIME.defaultLabel),
        FieldSpec(FieldKey.DATE, FieldKey.DATE.defaultLabel),
        FieldSpec(FieldKey.LOCATION, FieldKey.LOCATION.defaultLabel),
    )

    fun styleFor(spec: WatermarkTemplateSpec): WatermarkStyle {
        val s = specFor(spec)
        return WatermarkStyle(
            accentLineColor = s.color("accentLine"),
            badgeBgColor = s.color("badgeBackground"),
            badgeTextColor = s.color("badgeText"),
            timeBgColor = s.color("timeBackground"),
            timeTextColor = s.color("timeText"),
            infoTextColor = s.color("infoText"),
            textShadowColor = s.color("textShadow"),
            horizontalMarginRatio = s.metric("horizontalMargin"),
            verticalMarginRatio = s.metric("verticalMargin"),
            decorationLineWidthRatio = s.metric("decorationLineWidth"),
            decorationLineGapRatio = s.metric("decorationLineGap"),
            capsuleCornerRadiusRatio = s.metric("capsuleCornerRadius"),
            badgeTextSizeRatio = s.metric("badgeTextSize"),
            timeTextSizeRatio = s.metric("timeTextSize"),
            badgeHorizontalPaddingRatio = s.metric("badgeHorizontalPadding"),
            timeHorizontalPaddingRatio = s.metric("timeHorizontalPadding"),
            capsuleVerticalPaddingRatio = s.metric("capsuleVerticalPadding"),
            infoTextSizeRatio = s.metric("infoTextSize"),
            rowGapAfterCapsuleRatio = s.metric("rowGapAfterCapsule"),
            rowGapBetweenInfoRatio = s.metric("rowGapBetweenInfo"),
            locationLineSpacingRatio = s.metric("locationLineSpacing"),
            preferredLocationWidthFraction = s.metric("locationWidthFraction"),
            textShadowRadiusRatio = s.metric("textShadowRadius"),
            textShadowDyRatio = s.metric("textShadowDy"),
        )
    }

    /** 按样式字段改写经典布局的输入：角标文字取 badge 标签，未配置 date 时不画日期行。 */
    fun configFor(config: WatermarkConfig): WatermarkConfig {
        val s = specFor(config.template)
        return config.copy(
            badgeText = s.label(FieldKey.BADGE),
            dateWeekdayText = if (s.has(FieldKey.DATE)) config.dateWeekdayText else "",
        )
    }

    override fun render(canvas: Canvas, width: Int, height: Int, config: WatermarkConfig): BoxF {
        val layout = WatermarkRenderer.createWatermarkLayout(width, height, configFor(config), styleFor(config.template))
        WatermarkRenderer.draw(canvas, layout)
        return layout.totalBounds
    }
}

/** 模板布局的基本绘制元素。 */
sealed interface WatermarkElement {
    val bounds: BoxF

    /** 圆角矩形色块，[radii] 依次为左上、右上、右下、左下圆角半径。 */
    data class Block(
        override val bounds: BoxF,
        val color: Int,
        val radii: List<Float> = listOf(0f, 0f, 0f, 0f),
    ) : WatermarkElement

    /** 文本；[wrapWidthPx] 非空时按该宽度自动换行，否则单行绘制。 */
    data class Text(
        val text: String,
        val left: Float,
        val top: Float,
        val sizePx: Float,
        val bold: Boolean,
        val color: Int,
        val widthPx: Float,
        val heightPx: Float,
        val shadowRadiusPx: Float = 0f,
        val shadowDyPx: Float = 0f,
        val wrapWidthPx: Int? = null,
        val lineSpacingPx: Float = 0f,
        val shadowColor: Int = ElementTemplatePainter.SHADOW_COLOR,
    ) : WatermarkElement {
        override val bounds: BoxF get() = BoxF(left, top, left + widthPx, top + heightPx)
    }
}

data class TemplateLayout(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val elements: List<WatermarkElement>,
) {
    val bounds: BoxF
        get() = elements.map { it.bounds }.reduce { a, b ->
            BoxF(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))
        }

    val textBounds: List<BoxF> get() = elements.filterIsInstance<WatermarkElement.Text>().map { it.bounds }
}

/**
 * 元素式模板：布局计算只依赖 [WatermarkTextMeasurer]，可在纯 JVM 单测中校验几何。
 * 子类只需声明自身参数，公共边距、阴影与行距参数由 [COMMON_METRICS] / [COMMON_COLORS] 补充。
 */
abstract class ElementTemplatePainter : WatermarkLayoutPainter {

    protected abstract val ownMetrics: Map<String, MetricDef>
    protected abstract val ownColors: Map<String, Int>

    override val metricDefs: Map<String, MetricDef> by lazy { COMMON_METRICS + ownMetrics }
    override val colorDefaults: Map<String, Int> by lazy { COMMON_COLORS + ownColors }

    abstract fun layout(width: Int, height: Int, config: WatermarkConfig, measurer: WatermarkTextMeasurer): TemplateLayout

    override fun render(canvas: Canvas, width: Int, height: Int, config: WatermarkConfig): BoxF {
        val layout = layout(width, height, config, AndroidWatermarkTextMeasurer())
        layout.elements.forEach { draw(canvas, it) }
        return layout.bounds
    }

    protected fun kit(width: Int, height: Int, config: WatermarkConfig, measurer: WatermarkTextMeasurer) =
        TemplateKit(width, height, config, measurer, specFor(config.template))

    private fun draw(canvas: Canvas, element: WatermarkElement) {
        when (element) {
            is WatermarkElement.Block -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = element.color }
                val r = element.radii
                val path = Path().apply {
                    addRoundRect(
                        element.bounds.toRectF(),
                        floatArrayOf(r[0], r[0], r[1], r[1], r[2], r[2], r[3], r[3]),
                        Path.Direction.CW,
                    )
                }
                canvas.drawPath(path, paint)
            }
            is WatermarkElement.Text -> {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = element.color
                    textSize = element.sizePx
                    typeface = if (element.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    if (element.shadowRadiusPx > 0f) {
                        setShadowLayer(element.shadowRadiusPx, 0f, element.shadowDyPx, element.shadowColor)
                    }
                }
                val wrap = element.wrapWidthPx
                if (wrap != null) {
                    val sl = WatermarkTextLayout.buildMultiLineLayout(element.text, paint, wrap, element.lineSpacingPx)
                    canvas.save()
                    canvas.translate(element.left, element.top)
                    sl.draw(canvas)
                    canvas.restore()
                } else {
                    canvas.drawText(element.text, element.left, element.top - paint.fontMetrics.ascent, paint)
                }
            }
        }
    }

    companion object {
        const val SHADOW_COLOR: Int = 0xB3000000.toInt()

        val COMMON_METRICS: Map<String, MetricDef> = mapOf(
            "horizontalMargin" to metric(0.050f, 0f, 0.15f),
            "verticalMargin" to metric(0.048f, 0f, 0.15f),
            "shadowRadius" to metric(0.005f, 0f, 0.02f),
            "shadowDy" to metric(0.002f, 0f, 0.02f),
            "lineSpacing" to metric(0.008f, 0f, 0.04f),
        )

        val COMMON_COLORS: Map<String, Int> = mapOf("shadow" to SHADOW_COLOR)
    }
}

/**
 * 元素式模板的公共尺寸与文本工具（尺寸均以画布短边 basis 为基准）。
 */
class TemplateKit(
    val width: Int,
    val height: Int,
    val config: WatermarkConfig,
    val measurer: WatermarkTextMeasurer,
    val spec: WatermarkTemplateSpec,
) {
    val w: Float = width.coerceAtLeast(1).toFloat()
    val h: Float = height.coerceAtLeast(1).toFloat()
    val basis: Float = min(w, h)
    val scale: Float = config.fontScale.coerceIn(0.85f, 1.5f)
    val hMargin: Float = basis * spec.metric("horizontalMargin")
    val vMargin: Float = basis * spec.metric("verticalMargin")
    val shadowRadius: Float = basis * spec.metric("shadowRadius")
    val shadowDy: Float = basis * spec.metric("shadowDy")
    val lineSpacing: Float = basis * spec.metric("lineSpacing")
    val shadowColor: Int = spec.color("shadow")

    /** 比例参数换算为像素：`basis * metric`。 */
    fun px(key: String): Float = basis * spec.metric(key)

    fun color(key: String): Int = spec.color(key)

    fun lineHeight(sizePx: Float, bold: Boolean): Float = measurer.measureLineHeight(sizePx, bold)

    fun textWidth(text: String, sizePx: Float, bold: Boolean): Float =
        measurer.measureSingleLineWidth(text, sizePx, bold)

    fun singleLine(
        text: String,
        left: Float,
        top: Float,
        sizePx: Float,
        bold: Boolean,
        color: Int,
        shadow: Boolean,
    ) = WatermarkElement.Text(
        text = text,
        left = left,
        top = top,
        sizePx = sizePx,
        bold = bold,
        color = color,
        widthPx = textWidth(text, sizePx, bold),
        heightPx = lineHeight(sizePx, bold),
        shadowRadiusPx = if (shadow) shadowRadius else 0f,
        shadowDyPx = if (shadow) shadowDy else 0f,
        shadowColor = shadowColor,
    )

    fun wrapped(
        text: String,
        left: Float,
        top: Float,
        sizePx: Float,
        maxWidthPx: Float,
        color: Int,
        shadow: Boolean,
    ): WatermarkElement.Text {
        val wrapW = maxWidthPx.toInt().coerceAtLeast(1)
        val metrics = measurer.measureMultiLine(text, sizePx, wrapW, lineSpacing)
        return WatermarkElement.Text(
            text = text,
            left = left,
            top = top,
            sizePx = sizePx,
            bold = false,
            color = color,
            widthPx = metrics.widthPx,
            heightPx = metrics.heightPx,
            shadowRadiusPx = if (shadow) shadowRadius else 0f,
            shadowDyPx = if (shadow) shadowDy else 0f,
            wrapWidthPx = wrapW,
            lineSpacingPx = lineSpacing,
            shadowColor = shadowColor,
        )
    }

    /** 单行超宽时逐字截断并补省略号。 */
    fun ellipsize(text: String, sizePx: Float, bold: Boolean, maxWidthPx: Float): String {
        if (textWidth(text, sizePx, bold) <= maxWidthPx) return text
        var end = text.length
        while (end > 0 && textWidth(text.substring(0, end) + ELLIPSIS, sizePx, bold) > maxWidthPx) end--
        return if (end == 0) "" else text.substring(0, end).trimEnd() + ELLIPSIS
    }

    /** 按锚点位置确定水印顶部，并钳位到画布内（与经典样式规则一致）。 */
    fun anchoredTop(totalHeight: Float): Float {
        val raw = when (config.position) {
            WatermarkPosition.BOTTOM_LEFT -> h - vMargin - totalHeight
            WatermarkPosition.TOP_LEFT -> vMargin
        }
        val minTop = vMargin * 0.5f
        val maxTop = (h - totalHeight - minTop).coerceAtLeast(0f)
        return if (maxTop >= minTop) raw.coerceIn(minTop, maxTop) else 0f
    }

    /** 日期与星期拆成两段（如「2026/12/09」「星期三」），任一可能为空；样式未配置 date 字段时为空。 */
    fun dateParts(): List<String> =
        if (!spec.has(FieldKey.DATE)) emptyList()
        else config.dateWeekdayText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

    /** 样式配置了该字段且有内容时返回展示值，否则为 null。 */
    fun value(key: FieldKey): String? {
        if (!spec.has(key)) return null
        return when (key) {
            FieldKey.TIME -> config.timeText
            FieldKey.DATE -> config.dateWeekdayText.trim()
            FieldKey.LOCATION -> config.plainLocationText
            FieldKey.BADGE -> spec.label(FieldKey.BADGE)
        }.takeIf { it.isNotBlank() }
    }

    companion object {
        const val ELLIPSIS = "…"
        const val WHITE: Int = 0xFFFFFFFF.toInt()
        const val MUTED: Int = 0xFFC5C6D1.toInt()
        const val ACCENT: Int = 0xFF403DF0.toInt()
        const val BADGE: Int = 0xFF3D3BE7.toInt()
    }
}
