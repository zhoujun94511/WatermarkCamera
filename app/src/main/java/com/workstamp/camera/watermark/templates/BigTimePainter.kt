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
 * 简约时间：超大粗体时间，右侧竖线分隔的日期与星期两行，下方地点。
 */
object BigTimePainter : ElementTemplatePainter() {

    override val id = "bigtime"

    override val ownMetrics = mapOf(
        "timeSize" to metric(0.150f, 0.04f, 0.30f),
        "infoSize" to metric(0.040f, 0.015f, 0.10f),
        "gap" to metric(0.028f, 0f, 0.10f),
        "barWidth" to metric(0.006f, 0f, 0.03f),
        "barHeightFraction" to metric(0.62f, 0.2f, 1f),
        "columnGap" to metric(0.006f, 0f, 0.05f),
        "locationGap" to metric(0.018f, 0f, 0.10f),
        "locationWidthFraction" to metric(0.80f, 0.3f, 1f),
    )

    override val ownColors = mapOf(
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
        val available = kit.w - kit.hMargin * 2f
        val textColor = kit.color("text")

        var timeSize = kit.px("timeSize") * kit.scale
        var infoSize = kit.px("infoSize") * kit.scale
        val gap = kit.px("gap")
        val barW = max(2f, kit.px("barWidth"))
        val parts = kit.dateParts()

        fun rowWidth(): Float {
            val timeW = kit.textWidth(config.timeText, timeSize, bold = true)
            if (parts.isEmpty()) return timeW
            val colW = parts.maxOf { kit.textWidth(it, infoSize, bold = false) }
            return timeW + gap + barW + gap + colW
        }
        val rowW = rowWidth()
        if (rowW > available) {
            val shrink = available / rowW
            timeSize *= shrink
            infoSize *= shrink
        }

        val timeH = kit.lineHeight(timeSize, bold = true)
        val locationGap = kit.px("locationGap")
        val locationMaxW = min(available, kit.w * kit.spec.metric("locationWidthFraction"))
        val location = kit.value(FieldKey.LOCATION)
        val locationProbe = location?.let { kit.wrapped(it, 0f, 0f, infoSize, locationMaxW, textColor, true) }
        val totalH = timeH + (locationProbe?.let { locationGap + it.heightPx } ?: 0f)
        val top = kit.anchoredTop(totalH)
        val left = kit.hMargin

        val elements = mutableListOf<WatermarkElement>()
        val time = kit.singleLine(config.timeText, left, top, timeSize, bold = true, color = textColor, shadow = true)
        elements += time

        if (parts.isNotEmpty()) {
            val lineH = kit.lineHeight(infoSize, bold = false)
            val colGap = kit.px("columnGap")
            val colH = parts.size * lineH + (parts.size - 1) * colGap
            val barLeft = time.bounds.right + gap
            val barH = min(timeH * kit.spec.metric("barHeightFraction"), max(colH, timeH * 0.4f))
            val barTop = top + (timeH - barH) / 2f
            elements += WatermarkElement.Block(
                bounds = BoxF(barLeft, barTop, barLeft + barW, barTop + barH),
                color = kit.color("accent"),
                radii = List(4) { barW / 2f },
            )
            val colLeft = barLeft + barW + gap
            var colTop = top + (timeH - colH) / 2f
            for (part in parts) {
                elements += kit.singleLine(part, colLeft, colTop, infoSize, bold = false, color = textColor, shadow = true)
                colTop += lineH + colGap
            }
        }

        if (locationProbe != null) {
            elements += locationProbe.copy(left = left, top = top + timeH + locationGap)
        }
        return TemplateLayout(width, height, elements)
    }
}
