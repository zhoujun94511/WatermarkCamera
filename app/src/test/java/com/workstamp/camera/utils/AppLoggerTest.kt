package com.workstamp.camera.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

class AppLoggerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() {
        AppLogger.configure(level = AppLogger.Level.ERROR)
    }

    private fun sinkIn(maxBytes: Long = LogFileSink.DEFAULT_MAX_BYTES, maxFiles: Int = 3): LogFileSink {
        val dir = tmp.newFolder()
        return LogFileSink(dirProvider = { dir }, maxBytes = maxBytes, maxFiles = maxFiles, zoneId = ZoneOffset.UTC)
    }

    @Test
    fun parse_acceptsNamesAndLettersCaseInsensitively() {
        assertEquals(AppLogger.Level.DEBUG, AppLogger.Level.parse("debug"))
        assertEquals(AppLogger.Level.WARN, AppLogger.Level.parse(" W "))
        assertEquals(AppLogger.Level.NONE, AppLogger.Level.parse("NONE"))
        assertNull(AppLogger.Level.parse("loud"))
        assertNull(AppLogger.Level.parse(null))
    }

    @Test
    fun productionLevel_onlyErrorReachesFile() {
        val sink = sinkIn()
        AppLogger.configure(level = AppLogger.Level.ERROR, fileLevel = AppLogger.Level.ERROR, sink = sink)

        AppLogger.d("T", "debug-line")
        AppLogger.i("T", "info-line")
        AppLogger.w("T", "warn-line")
        AppLogger.e("T", "error-line", IllegalStateException("boom"))
        AppLogger.flush(2_000)

        val text = sink.logFiles().single().readText()
        assertFalse(text.contains("debug-line") || text.contains("info-line") || text.contains("warn-line"))
        assertTrue(text.contains("E/WC/T ["))
        assertTrue(text.contains("error-line"))
        assertTrue(text.contains("IllegalStateException: boom"))
    }

    @Test
    fun lazyMessage_notBuiltWhenLevelDisabled() {
        AppLogger.configure(level = AppLogger.Level.INFO)
        var built = false
        AppLogger.d("T") { built = true; "x" }
        assertFalse(built)

        AppLogger.configure(level = AppLogger.Level.VERBOSE)
        AppLogger.d("T") { built = true; "x" }
        assertTrue(built)
    }

    @Test
    fun setLevel_rejectedWhenRuntimeSwitchDisabled() {
        AppLogger.configure(level = AppLogger.Level.ERROR, allowRuntimeSwitch = false)
        assertFalse(AppLogger.setLevel(AppLogger.Level.VERBOSE))
        assertEquals(AppLogger.Level.ERROR, AppLogger.level)

        AppLogger.configure(level = AppLogger.Level.DEBUG, allowRuntimeSwitch = true)
        assertTrue(AppLogger.setLevel(AppLogger.Level.WARN))
        assertFalse(AppLogger.isLoggable(AppLogger.Level.INFO))
        assertTrue(AppLogger.isLoggable(AppLogger.Level.ERROR))
    }

    @Test
    fun noneLevel_silencesEverything() {
        AppLogger.configure(level = AppLogger.Level.NONE)
        assertFalse(AppLogger.isLoggable(AppLogger.Level.ERROR))
    }

    @Test
    fun chunkForLogcat_keepsEveryCharacterWithinLimit() {
        val longLine = "x".repeat(25)
        val text = (1..10).joinToString("\n") { "line$it" } + "\n" + longLine
        val chunks = AppLogger.chunkForLogcat(text, limit = 20)
        assertTrue(chunks.all { it.length <= 20 })
        assertEquals(text.replace("\n", ""), chunks.joinToString("").replace("\n", ""))
    }

    @Test
    fun fileSink_rotatesAndKeepsBoundedHistory() {
        val sink = sinkIn(maxBytes = 200, maxFiles = 3)
        repeat(40) { sink.appendRaw("entry-$it-" + "y".repeat(20)) }
        sink.flushBlocking(2_000)

        val files = sink.logFiles()
        assertEquals(3, files.size)
        assertTrue(files.all { it.length() <= 200 })
        assertTrue(files.first().readText().contains("entry-39-"))
    }

    @Test
    fun fileSink_namesFilesByCreationTime() {
        val dir = tmp.newFolder()
        File(dir, "app.log").writeText("legacy")
        // 2026-12-10 12:02:15.123 UTC，时钟停住以覆盖同毫秒连续轮转
        val sink = LogFileSink(
            dirProvider = { dir },
            maxBytes = 50,
            maxFiles = 5,
            zoneId = ZoneOffset.UTC,
            clock = { 1_796_904_135_123L },
        )
        repeat(3) { sink.appendRaw("z".repeat(40)) }
        sink.flushBlocking(2_000)

        val names = sink.logFiles().map { it.name }
        assertEquals(
            listOf("app_20261210_120215_125.log", "app_20261210_120215_124.log", "app_20261210_120215_123.log"),
            names,
        )
        assertFalse(File(dir, "app.log").exists())
    }
}
