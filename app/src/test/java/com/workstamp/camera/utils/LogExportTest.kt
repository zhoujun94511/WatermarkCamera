package com.workstamp.camera.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringWriter
import java.nio.file.Files

class LogExportTest {

    @Test
    fun tripleTapWithinWindowTriggersOnce() {
        val detector = MultiTapDetector(requiredTaps = 3, windowMs = 1_000L)
        assertFalse(detector.onTap(0L))
        assertFalse(detector.onTap(300L))
        assertTrue(detector.onTap(600L))
        // 触发后清零，第四下重新计数
        assertFalse(detector.onTap(700L))
    }

    @Test
    fun slowTapsRestartCounting() {
        val detector = MultiTapDetector(requiredTaps = 3, windowMs = 1_000L)
        assertFalse(detector.onTap(0L))
        assertFalse(detector.onTap(500L))
        assertFalse(detector.onTap(1_500L))
        assertFalse(detector.onTap(2_000L))
        assertTrue(detector.onTap(2_400L))
    }

    @Test
    fun reportContainsSectionsAndLogsInGivenOrder() {
        val dir = Files.createTempDirectory("logexport").toFile()
        try {
            val older = File(dir, "app.1.log").apply { writeText("old line\n") }
            val newer = File(dir, "app.log").apply { writeText("new line\n") }
            val out = StringWriter()
            LogExporter.writeReport(
                out,
                listOf("应用信息" to listOf("版本" to "1.0.0 (1)", "构建类型" to "release")),
                listOf(older, newer),
            )
            val text = out.toString()
            assertTrue(text.contains("## 应用信息"))
            assertTrue(text.contains("版本     : 1.0.0 (1)"))
            assertTrue(text.contains("构建类型 : release"))
            assertTrue(text.contains("## 运行日志（共2个文件，按时间从旧到新）"))
            assertTrue(text.indexOf("old line") < text.indexOf("new line"))
            assertEquals(1, Regex("----- app.log（").findAll(text).count())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reportWithoutLogFilesSaysSo() {
        val out = StringWriter()
        LogExporter.writeReport(out, emptyList(), emptyList())
        assertTrue(out.toString().contains("（暂无日志文件）"))
    }
}
