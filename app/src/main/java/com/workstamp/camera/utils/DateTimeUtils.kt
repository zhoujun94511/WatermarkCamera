package com.workstamp.camera.utils

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.i18n.WatermarkTextCatalog
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 时间与日期格式化工具，星期与 12 小时制标记随 [ContentLanguage] 切换（词表见 [WatermarkTextCatalog]）。
 * 使用线程安全且可复用的 java.time 格式器，避免相册分组/水印绘制时每次调用都新建 SimpleDateFormat；
 * 时区在每次调用时读取系统默认值，用户切换时区后立即生效。
 */
object DateTimeUtils {

    private val TIME_24H: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val TIME_12H: Map<ContentLanguage, DateTimeFormatter> = ContentLanguage.entries.associateWith { lang ->
        val texts = WatermarkTextCatalog.of(lang)
        DateTimeFormatter.ofPattern(texts.time12hPattern, texts.timeLocale)
    }
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
    private val EXIF_DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val FILE_NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val FILE_NAME_MILLIS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    private fun zoned(timestampMs: Long): ZonedDateTime =
        Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault())

    fun formatTime(
        timestampMs: Long,
        use24Hour: Boolean = true,
        lang: ContentLanguage = ContentLanguage.current,
    ): String {
        return (if (use24Hour) TIME_24H else TIME_12H.getValue(lang)).format(zoned(timestampMs))
    }

    fun formatDate(timestampMs: Long): String = DATE.format(zoned(timestampMs))

    fun formatWeekday(timestampMs: Long, lang: ContentLanguage = ContentLanguage.current): String =
        weekday(zoned(timestampMs), lang)

    fun formatDateAndWeekday(
        timestampMs: Long,
        showDate: Boolean = true,
        showWeekday: Boolean = true,
        lang: ContentLanguage = ContentLanguage.current,
    ): String {
        if (!showDate && !showWeekday) return ""
        val dt = zoned(timestampMs)
        return when {
            showDate && showWeekday -> "${DATE.format(dt)} ${weekday(dt, lang)}"
            showDate -> DATE.format(dt)
            else -> weekday(dt, lang)
        }
    }

    // DayOfWeek: 1=周一 … 7=周日；对 7 取模映射到以星期日为 0 的词表
    private fun weekday(dt: ZonedDateTime, lang: ContentLanguage): String =
        WatermarkTextCatalog.of(lang).weekdays[dt.dayOfWeek.value % 7]

    fun formatExifDateTime(timestampMs: Long): String = EXIF_DATE_TIME.format(zoned(timestampMs))

    fun formatPhotoFileName(timestampMs: Long, includeMillis: Boolean = false): String {
        val formatter = if (includeMillis) FILE_NAME_MILLIS else FILE_NAME
        return "${formatter.format(zoned(timestampMs))}.jpg"
    }
}
