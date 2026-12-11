package com.workstamp.camera.watermark.templates

import com.workstamp.camera.watermark.ElementTemplatePainter
import com.workstamp.camera.watermark.TemplateKit
import com.workstamp.camera.watermark.TemplateLayout
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkTextMeasurer
import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.FieldSpec
import com.workstamp.camera.watermark.spec.metric
import kotlin.math.min

/**
 * 极简角标：单行小字「日期 时间 · 地点」（顺序随字段配置），最多占画布宽度的 maxWidthFraction，超长自动换行。
 */
object MinimalPainter : ElementTemplatePainter() {

    private const val LOCATION_SEPARATOR = " · "

    override val id = "minimal"

    override val ownMetrics = mapOf(
        "textSize" to metric(0.034f, 0.015f, 0.10f),
        "maxWidthFraction" to metric(0.70f, 0.3f, 1f),
    )

    override val ownColors = mapOf("text" to TemplateKit.WHITE)

    override val supportedFields = setOf(FieldKey.TIME, FieldKey.DATE, FieldKey.LOCATION)
    override val requiredFields = emptySet<FieldKey>()
    override val defaultFields = listOf(
        FieldSpec(FieldKey.DATE, FieldKey.DATE.defaultLabel),
        FieldSpec(FieldKey.TIME, FieldKey.TIME.defaultLabel),
        FieldSpec(FieldKey.LOCATION, FieldKey.LOCATION.defaultLabel),
    )

    override fun layout(
        width: Int,
        height: Int,
        config: WatermarkConfig,
        measurer: WatermarkTextMeasurer,
    ): TemplateLayout {
        val kit = kit(width, height, config, measurer)
        val text = buildString {
            for (field in kit.spec.fields) {
                val value = kit.value(field.key) ?: continue
                if (isNotEmpty()) append(if (field.key == FieldKey.LOCATION) LOCATION_SEPARATOR else " ")
                append(value)
            }
        }.ifEmpty { config.timeText }
        val maxW = min(kit.w * kit.spec.metric("maxWidthFraction"), kit.w - kit.hMargin * 2f)
        val probe = kit.wrapped(text, 0f, 0f, kit.px("textSize") * kit.scale, maxW, kit.color("text"), shadow = true)
        val top = kit.anchoredTop(probe.heightPx)
        return TemplateLayout(width, height, listOf(probe.copy(left = kit.hMargin, top = top)))
    }
}
