package com.workstamp.camera.i18n

import androidx.annotation.StringRes
import com.workstamp.camera.R

/**
 * 设置页可选的应用语言。[tag] 为空表示跟随系统。
 */
enum class AppLanguage(val tag: String, @StringRes val labelRes: Int) {
    SYSTEM("", R.string.settings_language_system),
    ZH_CN("zh-CN", R.string.settings_language_zh),
    EN("en", R.string.settings_language_en),
    ;

    companion object {
        fun fromLanguage(language: String?): AppLanguage = when (language?.lowercase()) {
            null, "" -> SYSTEM
            "zh" -> ZH_CN
            "en" -> EN
            else -> SYSTEM
        }
    }
}
