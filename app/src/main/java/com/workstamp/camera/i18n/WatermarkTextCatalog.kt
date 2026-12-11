package com.workstamp.camera.i18n

import java.util.Locale

/**
 * 水印绘制使用的多语言词表（纯 JVM，供水印引擎与单测共用）。
 * 新增语言时在 [ContentLanguage] 加枚举并在这里补齐一套 [Texts]，键集合由单测保证一致。
 */
object WatermarkTextCatalog {

    data class Texts(
        val fieldTime: String,
        val fieldDate: String,
        val fieldLocation: String,
        val fieldBadge: String,
        /** 水印地点行前缀，如「地点：」。 */
        val locationPrefix: String,
        val locationUnavailable: String,
        /** 以星期日为下标 0 的星期名。 */
        val weekdays: List<String>,
        val time12hPattern: String,
        val timeLocale: Locale,
    )

    private val ZH = Texts(
        fieldTime = "时间",
        fieldDate = "日期",
        fieldLocation = "地点",
        fieldBadge = "打卡",
        locationPrefix = "地点：",
        locationUnavailable = "位置暂不可用",
        weekdays = listOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"),
        time12hPattern = "a hh:mm",
        timeLocale = Locale.SIMPLIFIED_CHINESE,
    )

    private val EN = Texts(
        fieldTime = "Time",
        fieldDate = "Date",
        fieldLocation = "Location",
        fieldBadge = "Check-in",
        locationPrefix = "Location: ",
        locationUnavailable = "Location unavailable",
        weekdays = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"),
        time12hPattern = "hh:mm a",
        timeLocale = Locale.US,
    )

    fun of(lang: ContentLanguage): Texts = when (lang) {
        ContentLanguage.ZH -> ZH
        ContentLanguage.EN -> EN
    }

    /** 所有语言的地点前缀（含半角冒号变体），用于去除已带前缀的地点文本。 */
    val allLocationPrefixes: List<String> by lazy {
        ContentLanguage.entries.flatMap { lang ->
            val p = of(lang).locationPrefix
            listOf(p, p.replace('：', ':'), p.trimEnd())
        }.distinct().sortedByDescending { it.length }
    }
}
