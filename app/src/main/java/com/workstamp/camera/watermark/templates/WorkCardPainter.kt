package com.workstamp.camera.watermark.templates

import com.workstamp.camera.watermark.BoxF
import com.workstamp.camera.watermark.ElementTemplatePainter
import com.workstamp.camera.watermark.TemplateKit
import com.workstamp.camera.watermark.TemplateLayout
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkElement
import com.workstamp.camera.watermark.WatermarkTextMeasurer
import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.FieldSpec
import com.workstamp.camera.watermark.spec.metric
import kotlin.math.max
import kotlin.math.min

/**
 * 工作记录卡片：品牌色标题栏 + 半透明深色卡片，按「标签 值」分行列出样式配置的字段。
 */
object WorkCardPainter : ElementTemplatePainter() {

    override val id = "card"

    override val ownMetrics = mapOf(
        "widthRatio" to metric(0.70f, 0.3f, 1.2f),
        "padding" to metric(0.030f, 0f, 0.10f),
        "radius" to metric(0.022f, 0f, 0.10f),
        "titleSize" to metric(0.044f, 0.015f, 0.12f),
        "titlePaddingV" to metric(0.016f, 0f, 0.08f),
        "rowSize" to metric(0.036f, 0.015f, 0.10f),
        "rowGap" to metric(0.014f, 0f, 0.08f),
        "labelGap" to metric(0.024f, 0f, 0.10f),
    )

    override val ownColors = mapOf(
        "header" to TemplateKit.BADGE,
        "background" to 0xB3191B23.toInt(),
        "title" to TemplateKit.WHITE,
        "label" to TemplateKit.MUTED,
        "text" to TemplateKit.WHITE,
    )

    override val supportedFields = setOf(FieldKey.TIME, FieldKey.DATE, FieldKey.LOCATION)
    override val requiredFields = emptySet<FieldKey>()
    override val defaultFields = listOf(
        FieldSpec(FieldKey.TIME, FieldKey.TIME.defaultLabel),
        FieldSpec(FieldKey.DATE, FieldKey.DATE.defaultLabel),
        FieldSpec(FieldKey.LOCATION, FieldKey.LOCATION.defaultLabel),
    )

    override fun layout(
        width: Int,
        height: Int,
        config: WatermarkConfig,
        measurer: WatermarkTextMeasurer,
    ): TemplateLayout {
        val kit = kit(width, height, config, measurer)
        val cardW = min(kit.w - kit.hMargin * 2f, kit.basis * kit.spec.metric("widthRatio") * max(1f, kit.scale))
        val pad = kit.px("padding")
        val radius = kit.px("radius")
        val titleSize = kit.px("titleSize") * kit.scale
        val labelSize = kit.px("rowSize") * kit.scale
        val titlePadV = kit.px("titlePaddingV")
        val rowGap = kit.px("rowGap")
        val labelGap = kit.px("labelGap")

        val rows = kit.spec.fields.mapNotNull { field -> kit.value(field.key)?.let { field.label to it } }
        val labelColW = rows.maxOfOrNull { kit.textWidth(it.first, labelSize, bold = false) } ?: 0f
        val valueMaxW = (cardW - pad * 2f - labelColW - labelGap).coerceAtLeast(1f)
        val values = rows.map { kit.wrapped(it.second, 0f, 0f, labelSize, valueMaxW, kit.color("text"), false) }
        val labelH = kit.lineHeight(labelSize, bold = false)
        val bodyH = values.sumOf { max(it.heightPx, labelH).toDouble() }.toFloat() + rowGap * (rows.size - 1).coerceAtLeast(0)

        val titleH = kit.lineHeight(titleSize, bold = true) + titlePadV * 2f
        val cardH = titleH + pad + bodyH + pad
        val top = kit.anchoredTop(cardH)
        val left = kit.hMargin

        val elements = mutableListOf<WatermarkElement>()
        elements += WatermarkElement.Block(
            bounds = BoxF(left, top, left + cardW, top + titleH),
            color = kit.color("header"),
            radii = listOf(radius, radius, 0f, 0f),
        )
        elements += WatermarkElement.Block(
            bounds = BoxF(left, top + titleH, left + cardW, top + cardH),
            color = kit.color("background"),
            radii = listOf(0f, 0f, radius, radius),
        )
        val title = kit.ellipsize(kit.spec.title, titleSize, bold = true, maxWidthPx = cardW - pad * 2f)
        elements += kit.singleLine(title, left + pad, top + titlePadV, titleSize, bold = true, color = kit.color("title"), shadow = false)

        var rowTop = top + titleH + pad
        val valueLeft = left + pad + labelColW + labelGap
        rows.forEachIndexed { i, (label, _) ->
            elements += kit.singleLine(label, left + pad, rowTop, labelSize, bold = false, color = kit.color("label"), shadow = false)
            elements += values[i].copy(left = valueLeft, top = rowTop)
            rowTop += max(values[i].heightPx, labelH) + rowGap
        }
        return TemplateLayout(width, height, elements)
    }
}
