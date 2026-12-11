package com.workstamp.camera.i18n

import com.workstamp.camera.utils.DateTimeUtils
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import com.workstamp.camera.watermark.spec.FieldKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 多语言集中管理的一致性关卡：中英词表完整、界面资源键集合一致、内置样式均带英文译文。
 */
class LocaleCatalogTest {

    private val ts: Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 9, 14, 5, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun everyContentLanguage_hasCompleteNonBlankTexts() {
        ContentLanguage.entries.forEach { lang ->
            val t = WatermarkTextCatalog.of(lang)
            listOf(t.fieldTime, t.fieldDate, t.fieldLocation, t.fieldBadge, t.locationPrefix, t.locationUnavailable)
                .forEach { assertTrue("$lang 词表存在空文案", it.isNotBlank()) }
            assertEquals("$lang 星期名应为 7 个", 7, t.weekdays.size)
            FieldKey.entries.forEach { assertTrue(it.defaultLabel(lang).isNotBlank()) }
        }
    }

    @Test
    fun dateTime_followsContentLanguage() {
        assertEquals("星期三", DateTimeUtils.formatWeekday(ts, ContentLanguage.ZH))
        assertEquals("Wednesday", DateTimeUtils.formatWeekday(ts, ContentLanguage.EN))
        assertEquals("2026/12/09 Wednesday", DateTimeUtils.formatDateAndWeekday(ts, true, true, ContentLanguage.EN))
        assertEquals("02:05 PM", DateTimeUtils.formatTime(ts, use24Hour = false, lang = ContentLanguage.EN))
        assertEquals("14:05", DateTimeUtils.formatTime(ts, use24Hour = true, lang = ContentLanguage.EN))
    }

    @Test
    fun watermarkConfig_usesLanguagePrefixAndUnavailableText() {
        val en = WatermarkConfig(timeText = "08:23", dateWeekdayText = "", locationText = "地点：示例市", lang = ContentLanguage.EN)
        assertEquals("示例市", en.plainLocationText)
        assertEquals("Location: 示例市", en.formattedLocationLine)
        assertEquals("Location unavailable", en.copy(locationText = " ").plainLocationText)
        val zh = en.copy(lang = ContentLanguage.ZH, locationText = "Location: 示例市")
        assertEquals("地点：示例市", zh.formattedLocationLine)
    }

    @Test
    fun builtinClassic_localizesLabelsToEnglish() {
        val spec = WatermarkTemplateRegistry.BUILTIN_CLASSIC.localized(ContentLanguage.EN)
        assertEquals("Classic", spec.label)
        assertEquals("Check-in", spec.label(FieldKey.BADGE))
        assertEquals("Time", spec.label(FieldKey.TIME))
        assertEquals(WatermarkTemplateRegistry.BUILTIN_CLASSIC, WatermarkTemplateRegistry.BUILTIN_CLASSIC.localized(ContentLanguage.ZH))
    }

    @Test
    fun bundledTemplates_allProvideEnglishTranslation() {
        val dir = File("src/main/assets/${WatermarkTemplateRegistry.ASSET_DIR}")
        val sources = dir.listFiles { f -> f.extension == "json" }.orEmpty().map { it.name to it.readText(Charsets.UTF_8) }
        val specs = WatermarkTemplateRegistry.loader.loadAll(sources, WatermarkTemplateRegistry.BUILTIN_CLASSIC).specs
        assertTrue(specs.isNotEmpty())
        specs.forEach { spec ->
            val en = spec.translations[ContentLanguage.EN]
            assertTrue("${spec.id} 缺少 i18n.en.label", !en?.label.isNullOrBlank())
            val localized = spec.localized(ContentLanguage.EN)
            localized.fields.forEach { field ->
                assertTrue("${spec.id}.${field.key.key} 英文标签仍含中文：${field.label}", field.label.none { it in '\u4e00'..'\u9fff' })
            }
        }
        assertEquals("英文样式名不能重复", specs.size, specs.map { it.localized(ContentLanguage.EN).label }.distinct().size)
    }

    @Test
    fun stringResources_haveSameKeysInEveryLanguage() {
        val base = resourceKeys(File("src/main/res/values/strings.xml"))
        val zh = resourceKeys(File("src/main/res/values-zh/strings.xml"))
        assertTrue("values 下没有字符串资源", base.isNotEmpty())
        assertEquals("仅 values 有：${base - zh}；仅 values-zh 有：${zh - base}", base, zh)
    }

    private fun resourceKeys(file: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = doc.documentElement
        return buildSet {
            for (tag in listOf("string", "plurals", "string-array")) {
                val nodes = root.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as org.w3c.dom.Element
                    if (el.getAttribute("translatable") != "false") add("$tag/${el.getAttribute("name")}")
                }
            }
        }
    }
}
