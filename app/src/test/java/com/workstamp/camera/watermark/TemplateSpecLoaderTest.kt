package com.workstamp.camera.watermark

import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.TemplateSpecLoader
import com.workstamp.camera.watermark.templates.WorkCardPainter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateSpecLoaderTest {

    private val loader = TemplateSpecLoader(WatermarkLayouts::find)

    private fun card(body: String = "") = """
        {
          "schemaVersion": 1,
          "id": "patrol_card",
          "label": "巡检记录",
          "layout": "card",
          "order": 35
          $body
        }
    """.trimIndent()

    @Test
    fun validSpec_parsesFieldsColorsAndMetrics() {
        val json = card(
            """,
            "title": "巡检记录",
            "fields": [ { "key": "location", "label": "位置" }, { "key": "time" } ],
            "colors": { "header": "#F5B70A", "background": "#80112233" },
            "metrics": { "widthRatio": 0.8 }
            """,
        )
        val result = loader.parse("patrol.json", json)
        val spec = requireNotNull(result.spec) { result.issues.toString() }
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals("patrol_card", spec.id)
        assertEquals("card", spec.layout)
        assertEquals(35, spec.order)
        assertEquals(listOf(FieldKey.LOCATION, FieldKey.TIME), spec.fields.map { it.key })
        assertEquals("位置", spec.label(FieldKey.LOCATION))
        assertEquals("时间", spec.label(FieldKey.TIME))
        assertEquals(0xFFF5B70A.toInt(), spec.color("header"))
        assertEquals(0x80112233.toInt(), spec.color("background"))
        assertEquals(0.8f, spec.metric("widthRatio"), 1e-6f)
        // 未配置的参数补齐为版式默认值
        assertEquals(WorkCardPainter.metricDefs.getValue("padding").default, spec.metric("padding"), 1e-6f)
        assertEquals(WorkCardPainter.colorDefaults.getValue("title"), spec.color("title"))
    }

    @Test
    fun omittedOptionalKeys_useLayoutDefaults() {
        val spec = loader.parse("a.json", card()).spec!!
        assertEquals("巡检记录", spec.title)
        assertEquals(WorkCardPainter.defaultFields, spec.fields)
        assertEquals(WorkCardPainter.colorDefaults, spec.colors)
    }

    @Test
    fun fatalProblems_skipWholeFile() {
        val cases = mapOf(
            "broken json" to "{ \"schemaVersion\": 1,",
            "array root" to "[]",
            "future schema" to card().replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            "bad id" to card().replace("patrol_card", "Patrol Card"),
            "blank label" to card().replace("巡检记录", " "),
            "unknown layout" to card().replace("\"card\"", "\"hologram\""),
            "no usable field" to card(""", "fields": [ { "key": "badge" }, { "key": "weather" } ]"""),
        )
        for ((name, json) in cases) {
            val result = loader.parse(name, json)
            assertNull(name, result.spec)
            assertTrue(name, result.issues.any { it.fatal })
        }
    }

    @Test
    fun duplicateKeys_skipWholeFileEvenWhenNested() {
        val top = card().replace("\"order\": 35", "\"order\": 35, \"order\": 36")
        val nested = card(""", "metrics": { "padding": 0.02, "padding": 0.09 }""")
        for ((name, json) in mapOf("top" to top, "nested" to nested)) {
            val result = loader.parse(name, json)
            assertNull(name, result.spec)
            assertTrue(name, result.issues.single { it.fatal }.message.contains("重复键"))
        }
    }

    @Test
    fun overlongOrControlCharText_isRejected() {
        val longLabel = card().replace("巡检记录", "超长的样式名称七")
        assertNull(loader.parse("long-label", longLabel).spec)
        val controlTitle = card(""", "title": "巡检\u0007记录"""")
        assertNull(loader.parse("control-title", controlTitle).spec)
        val longTitle = card(""", "title": "一二三四五六七八九十一二三"""")
        assertNull(loader.parse("long-title", longTitle).spec)

        val longFieldLabel = card(""", "fields": [ { "key": "time", "label": "拍摄时间点位" } ]""")
        val result = loader.parse("long-field", longFieldLabel)
        assertEquals("时间", result.spec!!.label(FieldKey.TIME))
        assertTrue(result.issues.any { !it.fatal && it.message.contains("长度") })
    }

    @Test
    fun missingRequiredField_skipsFile() {
        val json = """
            { "schemaVersion": 1, "id": "x", "label": "X", "layout": "strip",
              "fields": [ { "key": "location" } ] }
        """.trimIndent()
        val result = loader.parse("x.json", json)
        assertNull(result.spec)
        assertTrue(result.issues.single { it.fatal }.message.contains("time"))
    }

    @Test
    fun badValues_fallBackOrClampWithWarnings() {
        val json = card(
            """,
            "colors": { "header": "yellow", "background": 123, "unknownColor": "#FFFFFF" },
            "metrics": { "widthRatio": 9.0, "padding": "wide", "radius": -1, "nonsense": 0.1 },
            "fields": [ { "key": "time" }, { "key": "time" }, { "key": "badge" } ],
            "extra": true
            """,
        )
        val result = loader.parse("bad.json", json)
        val spec = result.spec!!
        assertTrue(result.issues.none { it.fatal })
        val defaults = WorkCardPainter.metricDefs
        assertEquals(WorkCardPainter.colorDefaults.getValue("header"), spec.color("header"))
        assertEquals(WorkCardPainter.colorDefaults.getValue("background"), spec.color("background"))
        assertEquals(defaults.getValue("widthRatio").max, spec.metric("widthRatio"), 1e-6f)
        assertEquals(defaults.getValue("padding").default, spec.metric("padding"), 1e-6f)
        assertEquals(defaults.getValue("radius").min, spec.metric("radius"), 1e-6f)
        assertEquals(listOf(FieldKey.TIME), spec.fields.map { it.key })
        assertTrue(spec.colors.keys.none { it == "unknownColor" })
        assertTrue(spec.metrics.keys.none { it == "nonsense" })
        // header, background, unknownColor, widthRatio, padding, radius, nonsense, 重复 time, badge, extra
        assertEquals(result.issues.joinToString { it.message }, 10, result.issues.size)
    }

    @Test
    fun loadAll_rejectsDuplicateIdsSortsByOrderAndKeepsFallback() {
        val a = card().replace("\"order\": 35", "\"order\": 50")
        val dup = card().replace("巡检记录", "重复")
        val b = """{ "schemaVersion": 1, "id": "first", "label": "First", "layout": "minimal", "order": 5 }"""
        val result = loader.loadAll(listOf("a.json" to a, "b.json" to b, "c.json" to dup), WatermarkTemplateRegistry.BUILTIN_CLASSIC)
        assertEquals(listOf("first", "patrol_card"), result.specs.map { it.id })
        assertTrue(result.issues.any { it.fatal && it.source == "c.json" })

        val empty = loader.loadAll(listOf("x.json" to "nope"), WatermarkTemplateRegistry.BUILTIN_CLASSIC)
        assertEquals(listOf(WatermarkTemplateRegistry.DEFAULT_ID), empty.specs.map { it.id })
    }

    @Test
    fun parseColor_acceptsRgbAndArgbOnly() {
        assertEquals(0xFF112233.toInt(), TemplateSpecLoader.parseColor("#112233"))
        assertEquals(0x80112233.toInt(), TemplateSpecLoader.parseColor("#80112233"))
        assertNull(TemplateSpecLoader.parseColor("#123"))
        assertNull(TemplateSpecLoader.parseColor("#GG1122"))
    }
}
