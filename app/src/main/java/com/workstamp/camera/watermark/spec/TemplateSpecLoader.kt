package com.workstamp.camera.watermark.spec

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.workstamp.camera.i18n.ContentLanguage
import java.io.StringReader

/**
 * 水印样式 JSON 解析与校验（纯 JVM，不依赖 Android）。
 *
 * - 整份文件跳过：JSON 无法解析、schemaVersion 不支持、id/label 缺失或非法、layout 未知、
 *   缺少版式必需字段、无可展示字段、id 重复。
 * - 单项回退并告警：颜色或比例取值非法回退为版式默认值，比例越界夹紧，未知键忽略，
 *   `i18n` 译文非法时忽略该项（显示时回退基准文案或该语言的默认标签）。
 */
class TemplateSpecLoader(
    private val layouts: (String) -> WatermarkLayoutType?,
) {

    data class Issue(val source: String, val message: String, val fatal: Boolean)

    data class FileResult(val spec: WatermarkTemplateSpec?, val issues: List<Issue>)

    data class LoadResult(val specs: List<WatermarkTemplateSpec>, val issues: List<Issue>)

    fun parse(source: String, json: String): FileResult {
        val issues = mutableListOf<Issue>()
        fun warn(msg: String) { issues += Issue(source, msg, fatal = false) }
        fun fail(msg: String): FileResult = FileResult(null, issues + Issue(source, msg, fatal = true))

        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            return fail("JSON 解析失败：${e.message}")
        }
        if (root == null || !root.isJsonObject) return fail("根节点必须是 JSON 对象")
        findDuplicateKey(json)?.let { return fail("JSON 存在重复键 $it（解析时会静默覆盖，必须删除其一）") }
        val obj = root.asJsonObject

        (obj.keySet() - TOP_LEVEL_KEYS).forEach { warn("忽略未知字段 $it") }

        val version = obj.intOrNull("schemaVersion")
        if (version != SCHEMA_VERSION) return fail("不支持的 schemaVersion=${obj.get("schemaVersion")}，当前仅支持 $SCHEMA_VERSION")

        val id = obj.stringOrNull("id")?.trim()
        if (id == null || !ID_PATTERN.matches(id)) return fail("id 缺失或非法（仅允许小写字母、数字、下划线，1~40 位）：$id")

        val label = obj.stringOrNull("label")?.trim()
        if (label.isNullOrEmpty()) return fail("label 不能为空")
        textProblem(label, MAX_LABEL_LENGTH)?.let { return fail("label $it") }

        val layoutId = obj.stringOrNull("layout")?.trim()
        val layout = layoutId?.let(layouts) ?: return fail("未知版式 layout=$layoutId")

        val order = when {
            !obj.has("order") -> WatermarkLayoutType.DEFAULT_ORDER
            else -> obj.intOrNull("order") ?: WatermarkLayoutType.DEFAULT_ORDER.also { warn("order 必须是整数，已按 $it 处理") }
        }

        val title = when {
            !obj.has("title") -> label
            else -> obj.stringOrNull("title")?.trim()?.takeIf { it.isNotEmpty() } ?: label.also { warn("title 非法，已使用 label") }
        }
        textProblem(title, MAX_TITLE_LENGTH)?.let { return fail("title $it") }

        val fields = parseFields(obj.get("fields"), layout, ::warn)
        val missing = layout.requiredFields.filter { req -> fields.none { it.key == req } }
        if (missing.isNotEmpty()) return fail("版式 ${layout.id} 缺少必需字段：${missing.joinToString { it.key }}")
        if (fields.isEmpty()) return fail("fields 中没有可展示的字段")

        val colors = parseColors(obj.get("colors"), layout, ::warn)
        val metrics = parseMetrics(obj.get("metrics"), layout, ::warn)
        val translations = parseTranslations(obj.get("i18n"), fields, ::warn)

        val spec = layout.buildSpec(
            id = id,
            label = label,
            order = order,
            title = title,
            fields = fields,
            colors = colors,
            metrics = metrics,
            translations = translations,
        )
        return FileResult(spec, issues)
    }

    /** 解析全部来源，跳过非法文件与重复 id，按 order、id 排序；全部失败时保留 [fallback]。 */
    fun loadAll(sources: List<Pair<String, String>>, fallback: WatermarkTemplateSpec): LoadResult {
        val issues = mutableListOf<Issue>()
        val specs = mutableListOf<WatermarkTemplateSpec>()
        for ((source, json) in sources.sortedBy { it.first }) {
            val result = parse(source, json)
            issues += result.issues
            val spec = result.spec ?: continue
            if (specs.any { it.id.equals(spec.id, ignoreCase = true) }) {
                issues += Issue(source, "id=${spec.id} 与已加载样式重复，已跳过", fatal = true)
                continue
            }
            specs += spec
        }
        if (specs.isEmpty()) {
            issues += Issue("builtin", "没有可用的样式配置，已回退内置 ${fallback.id}", fatal = true)
            specs += fallback
        }
        return LoadResult(specs.sortedWith(compareBy({ it.order }, { it.id })), issues)
    }

    private fun parseFields(el: JsonElement?, layout: WatermarkLayoutType, warn: (String) -> Unit): List<FieldSpec> {
        if (el == null || el.isJsonNull) return layout.defaultFields
        if (!el.isJsonArray) {
            warn("fields 必须是数组，已使用版式默认字段")
            return layout.defaultFields
        }
        val out = mutableListOf<FieldSpec>()
        for ((i, item) in el.asJsonArray.withIndex()) {
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject
            val key = FieldKey.fromKey(entry?.stringOrNull("key"))
            when {
                entry == null || key == null -> warn("fields[$i] 字段 key 未知，已忽略")
                key !in layout.supportedFields -> warn("版式 ${layout.id} 不支持字段 ${key.key}，已忽略")
                out.any { it.key == key } -> warn("字段 ${key.key} 重复，已忽略")
                else -> {
                    val raw = entry.stringOrNull("label")?.trim()?.takeIf { it.isNotEmpty() }
                    val problem = raw?.let { textProblem(it, MAX_FIELD_LABEL_LENGTH) }
                    if (problem != null) warn("字段 ${key.key} 的 label $problem，已使用默认「${key.defaultLabel}」")
                    out += FieldSpec(key, raw?.takeIf { problem == null } ?: key.defaultLabel)
                }
            }
        }
        return out
    }

    /**
     * 解析 `i18n` 块：`{ "en": { "label": "...", "title": "...", "fields": { "time": "Time" } } }`。
     * 基准语言（简体中文）写在顶层，不允许出现在 i18n 中；非法译文逐项告警并回退。
     */
    private fun parseTranslations(
        el: JsonElement?,
        fields: List<FieldSpec>,
        warn: (String) -> Unit,
    ): Map<ContentLanguage, LocalizedText> {
        val obj = el.objectOrWarn("i18n", warn) ?: return emptyMap()
        val out = mutableMapOf<ContentLanguage, LocalizedText>()
        for ((tag, value) in obj.entrySet()) {
            val lang = ContentLanguage.fromTag(tag)
            if (lang == null || lang == BASE_LANGUAGE) {
                warn("i18n 语言 $tag 不支持（基准语言写在顶层，可选：${TRANSLATABLE_LANGUAGES.joinToString { it.tag }}），已忽略")
                continue
            }
            val entry = value.objectOrWarn("i18n.$tag", warn) ?: continue
            (entry.keySet() - I18N_KEYS).forEach { warn("i18n.$tag 忽略未知字段 $it") }
            val limits = lengthLimits(lang)

            fun text(key: String, max: Int): String? {
                if (!entry.has(key)) return null
                val raw = entry.stringOrNull(key)?.trim()?.takeIf { it.isNotEmpty() }
                if (raw == null) {
                    warn("i18n.$tag.$key 必须是非空字符串，已忽略")
                    return null
                }
                textProblem(raw, max)?.let {
                    warn("i18n.$tag.$key $it，已忽略")
                    return null
                }
                return raw
            }

            val fieldLabels = mutableMapOf<FieldKey, String>()
            entry.get("fields").objectOrWarn("i18n.$tag.fields", warn)?.entrySet()?.forEach { (k, v) ->
                val key = FieldKey.fromKey(k)
                val raw = (v as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }
                when {
                    key == null -> warn("i18n.$tag.fields 字段 key $k 未知，已忽略")
                    fields.none { it.key == key } -> warn("i18n.$tag.fields.$k 不在本样式 fields 中，已忽略")
                    raw == null -> warn("i18n.$tag.fields.$k 必须是非空字符串，已忽略")
                    else -> {
                        val problem = textProblem(raw, limits.fieldLabel)
                        if (problem != null) warn("i18n.$tag.fields.$k $problem，已忽略") else fieldLabels[key] = raw
                    }
                }
            }
            out[lang] = LocalizedText(
                label = text("label", limits.label),
                title = text("title", limits.title),
                fields = fieldLabels,
            )
        }
        return out
    }

    private fun parseColors(el: JsonElement?, layout: WatermarkLayoutType, warn: (String) -> Unit): Map<String, Int> {
        val obj = el.objectOrWarn("colors", warn) ?: return emptyMap()
        val out = mutableMapOf<String, Int>()
        for ((key, value) in obj.entrySet()) {
            if (key !in layout.colorDefaults) {
                warn("版式 ${layout.id} 没有颜色 $key，已忽略")
                continue
            }
            val color = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString?.let(::parseColor)
            if (color == null) warn("颜色 $key=$value 非法（应为 #RRGGBB 或 #AARRGGBB），已使用默认值") else out[key] = color
        }
        return out
    }

    private fun parseMetrics(el: JsonElement?, layout: WatermarkLayoutType, warn: (String) -> Unit): Map<String, Float> {
        val obj = el.objectOrWarn("metrics", warn) ?: return emptyMap()
        val out = mutableMapOf<String, Float>()
        for ((key, value) in obj.entrySet()) {
            val def = layout.metricDefs[key]
            if (def == null) {
                warn("版式 ${layout.id} 没有比例参数 $key，已忽略")
                continue
            }
            val num = (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asFloat
            when {
                num == null || num.isNaN() || num.isInfinite() -> warn("比例参数 $key=$value 不是有效数字，已使用默认值 ${def.default}")
                num < def.min || num > def.max -> {
                    val clamped = num.coerceIn(def.min, def.max)
                    warn("比例参数 $key=$num 超出范围 [${def.min}, ${def.max}]，已夹紧为 $clamped")
                    out[key] = clamped
                }
                else -> out[key] = num
            }
        }
        return out
    }

    /** 文案超长或含控制字符时返回问题描述（按 Unicode 码点计数）。 */
    private fun textProblem(text: String, maxLength: Int): String? {
        val length = text.codePointCount(0, text.length)
        return when {
            text.any { Character.isISOControl(it) } -> "含有控制字符"
            length > maxLength -> "长度 $length 超过上限 $maxLength"
            else -> null
        }
    }

    /** Gson 树形解析遇到重复键会静默保留最后一个值，这里用流式读取找出第一个重复键（含路径）。 */
    private fun findDuplicateKey(json: String): String? {
        val reader = JsonReader(StringReader(json))
        fun walk(path: String): String? {
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val seen = HashSet<String>()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        val child = if (path.isEmpty()) name else "$path.$name"
                        if (!seen.add(name)) return child
                        walk(child)?.let { return it }
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    var i = 0
                    while (reader.hasNext()) walk("$path[${i++}]")?.let { return it }
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
            return null
        }
        return runCatching { walk("") }.getOrNull()
    }

    private fun JsonElement?.objectOrWarn(name: String, warn: (String) -> Unit): JsonObject? {
        if (this == null || isJsonNull) return null
        if (!isJsonObject) {
            warn("$name 必须是对象，已使用默认值")
            return null
        }
        return asJsonObject
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString

    private fun JsonObject.intOrNull(key: String): Int? {
        val p = get(key) as? JsonPrimitive ?: return null
        if (!p.isNumber) return null
        val d = p.asDouble
        return if (d == Math.floor(d) && d in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) d.toInt() else null
    }

    companion object {
        const val SCHEMA_VERSION = 1

        /** 样式面板卡片两列排布，名称超过 6 个字会被截断。 */
        const val MAX_LABEL_LENGTH = 6
        const val MAX_TITLE_LENGTH = 12
        const val MAX_FIELD_LABEL_LENGTH = 4
        /** 英文等拉丁文字按字母计数，单字宽度约为汉字一半，上限相应放宽。 */
        const val MAX_LABEL_LENGTH_LATIN = 14
        const val MAX_TITLE_LENGTH_LATIN = 24
        const val MAX_FIELD_LABEL_LENGTH_LATIN = 10

        /** 样式 JSON 顶层文案的语言。 */
        val BASE_LANGUAGE = ContentLanguage.ZH
        val TRANSLATABLE_LANGUAGES = ContentLanguage.entries - BASE_LANGUAGE

        data class LengthLimits(val label: Int, val title: Int, val fieldLabel: Int)

        fun lengthLimits(lang: ContentLanguage): LengthLimits = when (lang) {
            ContentLanguage.ZH -> LengthLimits(MAX_LABEL_LENGTH, MAX_TITLE_LENGTH, MAX_FIELD_LABEL_LENGTH)
            ContentLanguage.EN -> LengthLimits(MAX_LABEL_LENGTH_LATIN, MAX_TITLE_LENGTH_LATIN, MAX_FIELD_LABEL_LENGTH_LATIN)
        }

        private val ID_PATTERN = Regex("[a-z0-9_]{1,40}")
        private val TOP_LEVEL_KEYS = setOf("schemaVersion", "id", "label", "layout", "order", "title", "fields", "colors", "metrics", "i18n")
        private val I18N_KEYS = setOf("label", "title", "fields")

        /** 解析 `#RRGGBB` / `#AARRGGBB`，非法返回 null。 */
        fun parseColor(raw: String): Int? {
            val hex = raw.trim().removePrefix("#")
            if (hex.length != 6 && hex.length != 8) return null
            val value = hex.toLongOrNull(16) ?: return null
            return if (hex.length == 6) (0xFF000000L or value).toInt() else value.toInt()
        }
    }
}
