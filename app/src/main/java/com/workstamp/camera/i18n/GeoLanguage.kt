package com.workstamp.camera.i18n

import java.util.Locale

/**
 * 各逆地理 / IP 定位服务的语言参数，统一按 [ContentLanguage] 取值。
 * 中文时优先简体中文（无中文地名的海外地区由服务返回当地语言或英文）；英文时只请求英文。
 */
object GeoLanguage {

    fun nominatimQuery(lang: ContentLanguage = ContentLanguage.current): String = when (lang) {
        ContentLanguage.ZH -> "zh-CN,zh,en"
        ContentLanguage.EN -> "en"
    }

    fun nominatimHeader(lang: ContentLanguage = ContentLanguage.current): String = when (lang) {
        ContentLanguage.ZH -> "zh-CN,zh;q=0.9,en;q=0.8"
        ContentLanguage.EN -> "en"
    }

    fun baidu(lang: ContentLanguage = ContentLanguage.current): String = when (lang) {
        ContentLanguage.ZH -> "zh-CN"
        ContentLanguage.EN -> "en"
    }

    fun ipWhoIs(lang: ContentLanguage = ContentLanguage.current): String = when (lang) {
        ContentLanguage.ZH -> "zh-CN"
        ContentLanguage.EN -> "en"
    }

    fun geocoderLocale(lang: ContentLanguage = ContentLanguage.current): Locale = lang.locale
}
