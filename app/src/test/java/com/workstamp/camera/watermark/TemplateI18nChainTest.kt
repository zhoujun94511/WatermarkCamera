package com.workstamp.camera.watermark

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.watermark.spec.FieldKey
import com.workstamp.camera.watermark.spec.TemplateSpecLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白盒链路 D：样式 JSON `i18n` 块 → Loader 校验 → Spec.localized → Registry 解析回退。
 * 每个非法译文分支都必须只告警、不让整份样式失效，显示时回退到基准文案或该语言的默认标签。
 */
class TemplateI18nChainTest {

    private val loader = TemplateSpecLoader(WatermarkLayouts::find)

    private fun card(i18n: String, extra: String = "") = """
        {
          "schemaVersion": 1,
          "id": "patrol_card",
          "label": "巡检记录",
          "layout": "card",
          "fields": [ { "key": "location", "label": "位置" }, { "key": "time" } ]
          $extra,
          "i18n": $i18n
        }
    """.trimIndent()

    private fun parse(json: String) = loader.parse("t.json", json).also {
        assertNotNull("i18n 问题不得使样式失效：${it.issues}", it.spec)
        assertTrue(it.issues.toString(), it.issues.none { issue -> issue.fatal })
    }

    private fun warnings(json: String) = parse(json).issues.map { it.message }

    @Test
    fun validTranslation_appliesLabelTitleAndFields() {
        val spec = parse(card("""{ "en": { "label": "Patrol", "title": "Patrol Log", "fields": { "location": "Site" } } }""")).spec!!
        val en = spec.localized(ContentLanguage.EN)
        assertEquals("Patrol", en.label)
        assertEquals("Patrol Log", en.title)
        assertEquals("Site", en.label(FieldKey.LOCATION))
        assertEquals("未翻译的默认标签换成英文默认", "Time", en.label(FieldKey.TIME))
        assertSame("中文直接返回原对象", spec, spec.localized(ContentLanguage.ZH))
    }

    @Test
    fun titleFollowsTranslatedLabelOnlyWhenTitleEqualsLabel() {
        val same = parse(card("""{ "en": { "label": "Patrol" } }""")).spec!!.localized(ContentLanguage.EN)
        assertEquals("title 与 label 相同时随 label 翻译", "Patrol", same.title)

        val custom = parse(card("""{ "en": { "label": "Patrol" } }""", extra = """, "title": "巡检日报"""")).spec!!
            .localized(ContentLanguage.EN)
        assertEquals("独立标题未翻译时保留原文", "巡检日报", custom.title)
    }

    @Test
    fun customFieldLabelWithoutTranslation_isKept() {
        val en = parse(card("""{ "en": {} }""")).spec!!.localized(ContentLanguage.EN)
        assertEquals("自定义标签「位置」无译文时保留", "位置", en.label(FieldKey.LOCATION))
        assertEquals("巡检记录", en.label)
    }

    @Test
    fun unsupportedOrBaseLanguage_isIgnoredWithWarning() {
        val w = warnings(card("""{ "fr": { "label": "Patrouille" }, "zh-CN": { "label": "巡检" } }"""))
        assertEquals(w.toString(), 2, w.count { it.contains("不支持") })
    }

    @Test
    fun nonObjectBlocks_warnAndFallback() {
        assertTrue(warnings(card("\"en\"")).any { it.startsWith("i18n 必须是对象") })
        assertTrue(warnings(card("""{ "en": 3 }""")).any { it.startsWith("i18n.en 必须是对象") })
        assertTrue(warnings(card("""{ "en": { "fields": [] } }""")).any { it.startsWith("i18n.en.fields 必须是对象") })
    }

    @Test
    fun invalidTextEntries_eachWarnedAndDropped() {
        val json = card(
            """{ "en": {
                 "label": "",
                 "title": "This Title Is Definitely Too Long",
                 "extra": 1,
                 "fields": { "time": "Timestamp Value", "badge": "Check", "bogus": "X", "location": 5 }
               } }""",
        )
        val result = parse(json)
        val w = result.issues.map { it.message }
        assertTrue(w.toString(), w.any { it.startsWith("i18n.en.label 必须是非空字符串") })
        assertTrue(w.toString(), w.any { it.startsWith("i18n.en.title") && it.endsWith("已忽略") })
        assertTrue(w.toString(), w.any { it == "i18n.en 忽略未知字段 extra" })
        assertTrue(w.toString(), w.any { it.startsWith("i18n.en.fields.time") })
        assertTrue(w.toString(), w.any { it == "i18n.en.fields.badge 不在本样式 fields 中，已忽略" })
        assertTrue(w.toString(), w.any { it == "i18n.en.fields 字段 key bogus 未知，已忽略" })
        assertTrue(w.toString(), w.any { it == "i18n.en.fields.location 必须是非空字符串，已忽略" })

        val en = result.spec!!.localized(ContentLanguage.EN)
        assertEquals("巡检记录", en.label)
        assertEquals("Time", en.label(FieldKey.TIME))
        assertEquals("位置", en.label(FieldKey.LOCATION))
    }

    @Test
    fun latinLimitsAllowLongerEnglishThanChinese() {
        val limits = TemplateSpecLoader.lengthLimits(ContentLanguage.EN)
        val zh = TemplateSpecLoader.lengthLimits(ContentLanguage.ZH)
        assertTrue(limits.label > zh.label && limits.title > zh.title && limits.fieldLabel > zh.fieldLabel)
        val ok = parse(card("""{ "en": { "label": "Patrol Record" } }""")).spec!!
        assertEquals("13 个字母未超英文上限 14", "Patrol Record", ok.localized(ContentLanguage.EN).label)
    }

    @Test
    fun registryResolveIn_fallbackOrder() {
        val classic = WatermarkTemplateRegistry.BUILTIN_CLASSIC
        val other = WatermarkLayouts.find("card")!!.buildSpec(id = "big_time", label = "大字时间", order = 5)
        val list = listOf(other, classic)
        assertSame("忽略大小写兼容旧枚举名", other, WatermarkTemplateRegistry.resolveIn(list, " BIG_TIME "))
        assertSame("未知 id 回退经典", classic, WatermarkTemplateRegistry.resolveIn(list, "nope"))
        assertSame("null 回退经典", classic, WatermarkTemplateRegistry.resolveIn(list, null))
        assertSame("无经典时回退首个", other, WatermarkTemplateRegistry.resolveIn(listOf(other), "nope"))
        assertSame("空列表回退内置", classic, WatermarkTemplateRegistry.resolveIn(emptyList(), "x"))
    }

    @Test
    fun registryWithoutContext_usesBuiltinClassicLocalized() {
        val en = WatermarkTemplateRegistry.resolve("anything", ContentLanguage.EN)
        assertEquals("Classic", en.label)
        assertEquals("经典打卡", WatermarkTemplateRegistry.resolve(null, ContentLanguage.ZH).label)
        assertEquals(listOf("Classic"), WatermarkTemplateRegistry.localizedTemplates(ContentLanguage.EN).map { it.label })
    }
}
