package com.workstamp.camera

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 隐私与素材门禁：
 * - 源码、测试与文档里只能出现虚构的「示例…」住址，不允许混入真实住址；
 * - 文本与注释中不得出现外部素材目录或来源说明。
 * city_geo.json 是内置的行政区划数据，不在扫描范围内；本文件自身也跳过。
 */
class PrivacyFixtureTest {

    @Test
    fun noRealResidentialAddressInSourcesTestsOrDocs() {
        val hits = scanLines { line ->
            RESIDENTIAL.findAll(line)
                .filterNot { it.groupValues[1].endsWith(FICTIONAL_PREFIX) }
                .map { "疑似真实住址「${it.value}」" }
                .toList()
        }
        assertTrue("请改用「示例…」虚构地址：\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun noExternalMaterialTracesInSourcesTestsOrDocs() {
        val hits = scanLines { line ->
            ORIGINALITY_PATTERNS.mapNotNull { pattern ->
                pattern.find(line)?.let { "出现外部素材痕迹「${it.value}」" }
            }
        }
        assertTrue("请删除以下外部素材痕迹：\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    private fun scanLines(check: (String) -> List<String>): List<String> {
        val files = SCAN_ROOTS.map(::File).filter { it.exists() }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in TEXT_EXTENSIONS }.toList() }
            .filterNot { it.name == SELF_FILE_NAME }
        assertTrue("没有扫描到任何文件，请检查工作目录", files.isNotEmpty())
        return files.flatMap { file ->
            file.readLines(Charsets.UTF_8).withIndex().flatMap { (index, line) ->
                check(line).map { "${file.path}:${index + 1} $it" }
            }
        }
    }

    private companion object {
        const val SELF_FILE_NAME = "PrivacyFixtureTest.kt"
        val SCAN_ROOTS = listOf(
            "src/main/java",
            "src/main/res",
            "src/main/AndroidManifest.xml",
            "src/test",
            "src/androidTest",
            "build.gradle.kts",
            "../docs",
            "../scripts",
            "../README.md",
            "../README_en.md",
        )
        val TEXT_EXTENSIONS = setOf("kt", "kts", "java", "xml", "md", "ps1", "txt", "json")
        const val FICTIONAL_PREFIX = "示例"
        val RESIDENTIAL = Regex("([\\u4e00-\\u9fff]{2,})(花园|小区|号院|家园|公寓|新村)")
        val ORIGINALITY_PATTERNS = listOf(
            Regex("_reference", RegexOption.IGNORE_CASE),
            Regex("\\breference\\b", RegexOption.IGNORE_CASE),
            Regex("参考"),
            Regex("engCamera", RegexOption.IGNORE_CASE),
            Regex("stitch_ui", RegexOption.IGNORE_CASE),
            Regex("全民水印"),
        )
    }
}
