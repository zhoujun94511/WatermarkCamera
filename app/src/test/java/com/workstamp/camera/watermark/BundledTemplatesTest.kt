package com.workstamp.camera.watermark

import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.watermark.spec.WatermarkTemplateSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 内置样式 JSON 的上线关卡：assets/watermark_templates 下每个文件都必须零告警通过校验，
 * 并在各画面比例、字号、位置组合下保持水印在画布内、文字互不重叠。新增 JSON 会被自动纳入。
 */
class BundledTemplatesTest {

    private val dir = File("src/main/assets/${WatermarkTemplateRegistry.ASSET_DIR}")

    private val loaded by lazy {
        val sources = dir.listFiles { f -> f.extension == "json" }.orEmpty().map { it.name to it.readText(Charsets.UTF_8) }
        WatermarkTemplateRegistry.loader.loadAll(sources, WatermarkTemplateRegistry.BUILTIN_CLASSIC)
    }

    private val specs: List<WatermarkTemplateSpec> get() = loaded.specs

    /** 1:1、3:4、9:16、9:20（全屏）四种竖持成片尺寸，外加横持 4:3。 */
    private val canvases = listOf(3000 to 3000, 3000 to 4000, 2160 to 3840, 1080 to 2400, 4000 to 3000)

    private val longLocation = "示例省示例市示例区示例街道示例社区示例路一百二十八号示例大厦东门南侧示例停车场入口"

    private fun configs(spec: WatermarkTemplateSpec): List<WatermarkConfig> = buildList {
        for (font in FontScaleLevel.entries.map { it.factor } + 1.5f) {
            for (position in WatermarkPosition.entries) {
                for (location in listOf("示例市 · 示例路", longLocation)) {
                    for (date in listOf("2026/12/09 星期三", "")) {
                        add(
                            WatermarkConfig(
                                timeText = "08:23",
                                dateWeekdayText = date,
                                locationText = location,
                                fontScale = font,
                                position = position,
                                template = spec,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun bounds(spec: WatermarkTemplateSpec, w: Int, h: Int, config: WatermarkConfig): Pair<BoxF, List<BoxF>> {
        val painter = WatermarkLayouts.find(spec.layout)
        return if (painter is ElementTemplatePainter) {
            val layout = painter.layout(w, h, config, FakeTextMeasurer)
            layout.bounds to layout.textBounds
        } else {
            val layout = WatermarkLayout.create(
                w, h, ClassicPainter.configFor(config), ClassicPainter.styleFor(spec), FakeTextMeasurer,
            )
            layout.totalBounds to emptyList()
        }
    }

    @Test
    fun everyBundledFile_passesValidationWithoutWarnings() {
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("assets 目录下没有样式配置：${dir.absolutePath}", files.isNotEmpty())
        assertTrue(loaded.issues.joinToString("\n") { "${it.source}: ${it.message}" }, loaded.issues.isEmpty())
        assertEquals(files.size, specs.size)
        files.forEach { f -> assertTrue("文件名应与 id 一致：${f.name}", specs.any { "${it.id}.json" == f.name }) }
    }

    @Test
    fun bundledFiles_areSmallUtf8WithoutBomAndDirectoryHoldsOnlyJson() {
        val all = dir.listFiles().orEmpty()
        val strays = all.filter { !it.isFile || it.extension != "json" }.map { it.name }
        assertTrue("样式目录只允许 .json 文件：$strays", strays.isEmpty())
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        for (f in all) {
            val bytes = f.readBytes()
            assertTrue("${f.name} 超过 ${MAX_FILE_BYTES / 1024}KB", bytes.size <= MAX_FILE_BYTES)
            val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            assertFalse("${f.name} 不能带 UTF-8 BOM", bom)
            assertTrue("${f.name} 不是合法 UTF-8", runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)) }.isSuccess)
        }
    }

    @Test
    fun labelsAndOrdersAreUnique() {
        val dupLabels = specs.groupBy { it.label }.filterValues { it.size > 1 }.keys
        val dupOrders = specs.groupBy { it.order }.filterValues { it.size > 1 }.keys
        assertTrue("label 重复：$dupLabels", dupLabels.isEmpty())
        assertTrue("order 重复：$dupOrders", dupOrders.isEmpty())
    }

    @Test
    fun textColorsAreOpaqueEnoughToRead() {
        for (spec in specs) {
            for ((key, color) in spec.colors.filterKeys { TEXT_COLOR_KEY.matches(it) }) {
                val alpha = (color ushr 24) and 0xFF
                assertTrue("${spec.id}.$key 不透明度 0x${alpha.toString(16)} 低于 0xCC", alpha >= MIN_TEXT_ALPHA)
            }
        }
    }

    @Test
    fun legacyStyles_matchCodeDefaultsExactly() {
        val legacy = listOf("classic", "big_time", "work_card", "info_strip", "minimal")
        assertEquals(legacy, specs.map { it.id }.filter { it in legacy })
        for (spec in specs.filter { it.id in legacy }) {
            val layout = WatermarkLayouts.find(spec.layout)!!
            val baseline = layout.buildSpec(spec.id, spec.label, spec.order, spec.title, layout.defaultFields)
            assertEquals("${spec.id} metrics", baseline.metrics, spec.metrics)
            assertEquals("${spec.id} colors", baseline.colors, spec.colors)
            assertEquals("${spec.id} fields", baseline.fields, spec.fields)
        }
    }

    @Test
    fun legacyEnumNames_resolveToBundledIds() {
        val pairs = mapOf(
            "CLASSIC" to "classic",
            "BIG_TIME" to "big_time",
            "WORK_CARD" to "work_card",
            "INFO_STRIP" to "info_strip",
            "MINIMAL" to "minimal",
            "REMOVED_STYLE" to "classic",
            null to "classic",
        )
        for ((stored, expected) in pairs) {
            assertEquals("$stored", expected, WatermarkTemplateRegistry.resolveIn(specs, stored).id)
        }
    }

    @Test
    fun everyStyle_staysInsideCanvasForAllRatiosFontsAndPositions() {
        for (spec in specs) {
            for ((w, h) in canvases) {
                for (config in configs(spec)) {
                    val (b, _) = bounds(spec, w, h, config)
                    val tag = "${spec.id} ${w}x$h font=${config.fontScale} ${config.position} date=${config.dateWeekdayText.isNotEmpty()}"
                    assertTrue("left $tag", b.left >= 0f)
                    assertTrue("top $tag", b.top >= 0f)
                    assertTrue("right $tag: ${b.right}", b.right <= w + 0.5f)
                    assertTrue("bottom $tag: ${b.bottom}", b.bottom <= h + 0.5f)
                }
            }
        }
    }

    @Test
    fun everyStyle_textBlocksNeverOverlap() {
        for (spec in specs) {
            for ((w, h) in canvases) {
                for (config in configs(spec)) {
                    val boxes = bounds(spec, w, h, config).second
                    for (i in boxes.indices) {
                        for (j in i + 1 until boxes.size) {
                            assertFalse("${spec.id} ${w}x$h overlap $i/$j: ${boxes[i]} vs ${boxes[j]}", intersects(boxes[i], boxes[j]))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun everyStyle_followsPositionSetting() {
        for (spec in specs) {
            val base = WatermarkConfig(timeText = "08:23", dateWeekdayText = "2026/12/09 星期三", locationText = "示例市 · 示例路", template = spec)
            val bottom = bounds(spec, 3000, 4000, base).first
            val top = bounds(spec, 3000, 4000, base.copy(position = WatermarkPosition.TOP_LEFT)).first
            assertTrue("${spec.id} bottom-left sits in lower half", bottom.top > 2000f)
            assertTrue("${spec.id} top-left sits in upper half", top.bottom < 2000f)
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 16 * 1024
        const val MIN_TEXT_ALPHA = 0xCC

        /** 文字颜色键：以 text / title / label 结尾（如 text、timeText、title、label）。 */
        val TEXT_COLOR_KEY = Regex("(?i).*(text|title|label)$")
    }

    private fun intersects(a: BoxF, b: BoxF): Boolean {
        val eps = 0.5f
        return a.left < b.right - eps && b.left < a.right - eps && a.top < b.bottom - eps && b.top < a.bottom - eps
    }
}
