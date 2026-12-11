package com.workstamp.camera.watermark.templates

import com.workstamp.camera.model.WatermarkPosition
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

/**
 * 底部信息条：整宽半透明深色条（位置选左上时贴顶），左侧大号时间，右侧按字段顺序排列日期星期与地点。
 */
object InfoStripPainter : ElementTemplatePainter() {

    override val id = "strip"

    override val ownMetrics = mapOf(
        "paddingV" to metric(0.028f, 0f, 0.10f),
        "gap" to metric(0.030f, 0f, 0.10f),
        "separatorWidth" to metric(0.005f, 0f, 0.03f),
        "timeSize" to metric(0.085f, 0.03f, 0.20f),
        "infoSize" to metric(0.034f, 0.015f, 0.10f),
        "timeMaxFraction" to metric(0.65f, 0.3f, 0.85f),
        "infoGap" to metric(0.010f, 0f, 0.05f),
    )

    override val ownColors = mapOf(
        "background" to 0x99000000.toInt(),
        "text" to TemplateKit.WHITE,
        "accent" to TemplateKit.ACCENT,
    )

    override val supportedFields = setOf(FieldKey.TIME, FieldKey.DATE, FieldKey.LOCATION)
    override val requiredFields = setOf(FieldKey.TIME)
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
        val textColor = kit.color("text")
        val padV = kit.px("paddingV")
        val gap = kit.px("gap")
        val sepW = max(2f, kit.px("separatorWidth"))
        var timeSize = kit.px("timeSize") * kit.scale
        val infoSize = kit.px("infoSize") * kit.scale

        val contentW = kit.w - kit.hMargin * 2f
        // 右侧文字至少保留内容区 (1 - timeMaxFraction) 的宽度，时间过宽时等比缩小
        val maxTimeW = contentW * kit.spec.metric("timeMaxFraction") - gap * 2f - sepW
        val rawTimeW = kit.textWidth(config.timeText, timeSize, bold = true)
        if (rawTimeW > maxTimeW && rawTimeW > 0f) timeSize *= maxTimeW / rawTimeW

        val timeH = kit.lineHeight(timeSize, bold = true)
        val infoH = kit.lineHeight(infoSize, bold = false)
        val infoGap = kit.px("infoGap")
        val infoLines = kit.spec.fields.filter { it.key != FieldKey.TIME }.mapNotNull { kit.value(it.key) }
        val colH = if (infoLines.isEmpty()) 0f else infoLines.size * infoH + (infoLines.size - 1) * infoGap
        val stripH = max(timeH, colH) + padV * 2f
        val stripTop = when (config.position) {
            WatermarkPosition.BOTTOM_LEFT -> kit.h - stripH
            WatermarkPosition.TOP_LEFT -> 0f
        }.coerceAtLeast(0f)

        val elements = mutableListOf<WatermarkElement>()
        elements += WatermarkElement.Block(BoxF(0f, stripTop, kit.w, stripTop + stripH), kit.color("background"))

        val contentTop = stripTop + padV
        val innerH = stripH - padV * 2f
        val time = kit.singleLine(
            config.timeText, kit.hMargin, contentTop + (innerH - timeH) / 2f, timeSize,
            bold = true, color = textColor, shadow = false,
        )
        elements += time
        if (infoLines.isEmpty()) return TemplateLayout(width, height, elements)

        val sepLeft = time.bounds.right + gap
        elements += WatermarkElement.Block(
            bounds = BoxF(sepLeft, contentTop + innerH * 0.1f, sepLeft + sepW, contentTop + innerH * 0.9f),
            color = kit.color("accent"),
            radii = List(4) { sepW / 2f },
        )

        val colLeft = sepLeft + sepW + gap
        val colMaxW = (kit.w - kit.hMargin - colLeft).coerceAtLeast(1f)
        var lineTop = contentTop + (innerH - colH) / 2f
        for (line in infoLines) {
            val text = kit.ellipsize(line, infoSize, bold = false, maxWidthPx = colMaxW)
            elements += kit.singleLine(text, colLeft, lineTop, infoSize, bold = false, color = textColor, shadow = false)
            lineTop += infoH + infoGap
        }
        return TemplateLayout(width, height, elements)
    }
}
