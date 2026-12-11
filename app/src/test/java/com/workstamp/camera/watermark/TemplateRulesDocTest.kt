package com.workstamp.camera.watermark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/WATERMARK_TEMPLATES.md 与代码中的版式声明逐项比对：每个比例参数的默认值与范围、每个颜色的默认值都必须一致。
 */
class TemplateRulesDocTest {

    private val doc: String = File("../docs/WATERMARK_TEMPLATES.md").readText(Charsets.UTF_8)

    /** `### 版式 \`card\`` 或 `### 公共参数...` 到下一个 `###` 之间的内容。 */
    private fun section(headingPrefix: String): String {
        val start = doc.indexOf(headingPrefix)
        assertTrue("文档缺少章节 $headingPrefix", start >= 0)
        val end = doc.indexOf("\n### ", start + headingPrefix.length).let { if (it < 0) doc.indexOf("\n## ", start + 1) else it }
        return doc.substring(start, if (end < 0) doc.length else end)
    }

    private fun row(section: String, key: String): List<String>? =
        section.lineSequence().firstOrNull { it.startsWith("| `$key` |") }
            ?.split("|")?.map { it.trim() }?.filter { it.isNotEmpty() }

    private fun hex(color: Int) = "`#%08X`".format(color)

    @Test
    fun everyLayoutMetricAndColorIsDocumentedWithMatchingValues() {
        val common = section("### 公共参数")
        for (layout in WatermarkLayouts.all) {
            val own = section("### 版式 `${layout.id}`")
            val isElement = layout is ElementTemplatePainter
            for ((key, def) in layout.metricDefs) {
                val inCommon = isElement && key in ElementTemplatePainter.COMMON_METRICS
                val cells = row(if (inCommon) common else own, key)
                assertNotNull("文档缺少 ${layout.id}.metrics.$key", cells)
                val (dflt, min, max) = cells!!.drop(1).take(3).map { it.toFloat() }
                assertEquals("${layout.id}.$key 默认值", def.default, dflt, 1e-6f)
                assertEquals("${layout.id}.$key 最小值", def.min, min, 1e-6f)
                assertEquals("${layout.id}.$key 最大值", def.max, max, 1e-6f)
            }
            for ((key, color) in layout.colorDefaults) {
                val inCommon = isElement && key in ElementTemplatePainter.COMMON_COLORS
                val cells = row(if (inCommon) common else own, key)
                assertNotNull("文档缺少 ${layout.id}.colors.$key", cells)
                assertEquals("${layout.id}.colors.$key 默认值", hex(color), cells!![1])
            }
        }
    }

    @Test
    fun documentedLayoutsMatchRegisteredLayouts() {
        val documented = Regex("### 版式 `([a-z0-9_]+)`").findAll(doc).map { it.groupValues[1] }.toSet()
        assertEquals(WatermarkLayouts.all.map { it.id }.toSet(), documented)
    }
}
