package com.workstamp.camera.watermark.spec

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.i18n.WatermarkTextCatalog

/** 水印可展示的数据字段；JSON 中以 [key] 引用。 */
enum class FieldKey(val key: String) {
    TIME("time"),
    DATE("date"),
    LOCATION("location"),
    BADGE("badge"),
    ;

    /** 字段默认标签（JSON 未配置时使用），词表见 [WatermarkTextCatalog]。 */
    fun defaultLabel(lang: ContentLanguage): String {
        val t = WatermarkTextCatalog.of(lang)
        return when (this) {
            TIME -> t.fieldTime
            DATE -> t.fieldDate
            LOCATION -> t.fieldLocation
            BADGE -> t.fieldBadge
        }
    }

    /** 样式 JSON 的基准语言（简体中文）下的默认标签。 */
    val defaultLabel: String
        get() = defaultLabel(ContentLanguage.ZH)

    companion object {
        fun fromKey(raw: String?): FieldKey? = entries.firstOrNull { it.key == raw }
    }
}

/** 样式中的一个字段及其展示标签（例如卡片行首的「时间」、经典样式的「打卡」角标文字）。 */
data class FieldSpec(val key: FieldKey, val label: String)

/** 样式在某个非基准语言下的文案（JSON `i18n.<lang>` 块），缺省项回退到基准文案或该语言的默认标签。 */
data class LocalizedText(
    val label: String? = null,
    val title: String? = null,
    val fields: Map<FieldKey, String> = emptyMap(),
)

/** 版式声明的比例参数：默认值即该版式的出厂效果，JSON 取值会被夹紧到 [min]..[max]。 */
data class MetricDef(val default: Float, val min: Float, val max: Float)

/**
 * 一个水印样式的完整配置。[metrics] 与 [colors] 已由版式默认值补齐，
 * 请通过 [WatermarkLayoutType.buildSpec] 或 [TemplateSpecLoader] 构造。
 * [label] / [title] / [fields] 为基准语言（简体中文）文案，其他语言见 [translations] 与 [localized]。
 */
data class WatermarkTemplateSpec(
    val id: String,
    val label: String,
    val layout: String,
    val order: Int,
    val title: String,
    val fields: List<FieldSpec>,
    val colors: Map<String, Int>,
    val metrics: Map<String, Float>,
    val translations: Map<ContentLanguage, LocalizedText> = emptyMap(),
) {
    fun metric(key: String): Float = metrics[key] ?: error("样式 $id 缺少比例参数 $key")

    fun color(key: String): Int = colors[key] ?: error("样式 $id 缺少颜色 $key")

    fun has(key: FieldKey): Boolean = fields.any { it.key == key }

    fun label(key: FieldKey): String = fields.firstOrNull { it.key == key }?.label ?: key.defaultLabel

    /**
     * 返回 [lang] 下的样式副本，绘制器无需关心语言：
     * 1. 优先使用 JSON `i18n` 中的译文；
     * 2. 未翻译且仍是基准默认标签的字段，换成该语言的默认标签（如「时间」→ Time）；
     * 3. 其余（自定义标签、样式名）保留基准文案。
     */
    fun localized(lang: ContentLanguage): WatermarkTemplateSpec {
        if (lang == ContentLanguage.ZH) return this
        val t = translations[lang]
        val localizedFields = fields.map { field ->
            val translated = t?.fields?.get(field.key)
                ?: field.label.takeIf { it != field.key.defaultLabel }
                ?: field.key.defaultLabel(lang)
            field.copy(label = translated)
        }
        val localizedLabel = t?.label ?: label
        return copy(
            label = localizedLabel,
            title = t?.title ?: t?.label?.takeIf { title == label } ?: title,
            fields = localizedFields,
        )
    }
}

/**
 * 版式：负责「怎么排」，由代码实现；样式 JSON 通过 `layout` 字段引用版式 [id]。
 */
interface WatermarkLayoutType {
    val id: String
    val metricDefs: Map<String, MetricDef>
    val colorDefaults: Map<String, Int>
    val supportedFields: Set<FieldKey>
    val requiredFields: Set<FieldKey>
    val defaultFields: List<FieldSpec>

    fun buildSpec(
        id: String,
        label: String,
        order: Int = DEFAULT_ORDER,
        title: String = label,
        fields: List<FieldSpec> = defaultFields,
        colors: Map<String, Int> = emptyMap(),
        metrics: Map<String, Float> = emptyMap(),
        translations: Map<ContentLanguage, LocalizedText> = emptyMap(),
    ): WatermarkTemplateSpec = WatermarkTemplateSpec(
        id = id,
        label = label,
        layout = this.id,
        order = order,
        title = title,
        fields = fields,
        colors = colorDefaults + colors.filterKeys { it in colorDefaults },
        metrics = metricDefs.mapValues { it.value.default } +
            metrics.filterKeys { it in metricDefs }.mapValues { (k, v) -> v.coerceIn(metricDefs.getValue(k).min, metricDefs.getValue(k).max) },
        translations = translations,
    )

    /** 传入的样式不属于本版式时（例如单测直接调用）使用版式出厂配置。 */
    fun specFor(spec: WatermarkTemplateSpec): WatermarkTemplateSpec =
        if (spec.layout == id) spec else buildSpec(id = id, label = id)

    companion object {
        const val DEFAULT_ORDER = 1000
    }
}

fun metric(default: Float, min: Float, max: Float) = MetricDef(default, min, max)
