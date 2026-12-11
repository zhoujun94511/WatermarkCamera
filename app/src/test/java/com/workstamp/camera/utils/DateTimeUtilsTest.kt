package com.workstamp.camera.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class DateTimeUtilsTest {

    @Test
    fun formatDateAndWeekday_matchesExpectedChineseFormat() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 9, 8, 23, 5)
            set(Calendar.MILLISECOND, 123)
        }
        val ts = cal.timeInMillis

        assertEquals("08:23", DateTimeUtils.formatTime(ts, use24Hour = true))
        assertEquals("2026/12/09", DateTimeUtils.formatDate(ts))
        assertEquals("星期三", DateTimeUtils.formatWeekday(ts))
        assertEquals("2026/12/09 星期三", DateTimeUtils.formatDateAndWeekday(ts, true, true))
        assertEquals("2026/12/09", DateTimeUtils.formatDateAndWeekday(ts, true, false))
        assertEquals("星期三", DateTimeUtils.formatDateAndWeekday(ts, false, true))
        assertEquals("2026:12:09 08:23:05", DateTimeUtils.formatExifDateTime(ts))
        assertEquals("20261209_082305.jpg", DateTimeUtils.formatPhotoFileName(ts, false))
        assertEquals("20261209_082305_123.jpg", DateTimeUtils.formatPhotoFileName(ts, true))
    }

    @Test
    fun formatTime_12HourContainsPeriodOrHour() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 9, 14, 5, 0)
        }
        val formatted = DateTimeUtils.formatTime(cal.timeInMillis, use24Hour = false)
        assertTrue(formatted.contains("02:05"))
    }

    @Test
    fun javaTimeFormatters_matchLegacySimpleDateFormatOutput() {
        val samples = listOf(
            0L,
            1_765_326_180_123L,
            1_709_222_400_999L, // 闰年 2/29 附近
            1_735_660_799_500L, // 跨年附近
            1_767_225_600_001L,
        )
        for (ts in samples) {
            val date = Date(ts)
            assertEquals(SimpleDateFormat("HH:mm", Locale.SIMPLIFIED_CHINESE).format(date), DateTimeUtils.formatTime(ts, true))
            assertEquals(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(date), DateTimeUtils.formatDate(ts))
            assertEquals(SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(date), DateTimeUtils.formatExifDateTime(ts))
            assertEquals("${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(date)}.jpg", DateTimeUtils.formatPhotoFileName(ts))
            assertEquals(
                "${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(date)}.jpg",
                DateTimeUtils.formatPhotoFileName(ts, includeMillis = true),
            )
            val cal = Calendar.getInstance().apply { timeInMillis = ts }
            val weekdays = arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")
            assertEquals(weekdays[cal.get(Calendar.DAY_OF_WEEK) - 1], DateTimeUtils.formatWeekday(ts))
            // 12 小时制仅比对时分部分，上午/下午标记由平台本地化数据决定
            assertTrue(DateTimeUtils.formatTime(ts, false).endsWith(SimpleDateFormat("hh:mm", Locale.US).format(date)))
        }
    }
}
