package com.workstamp.camera.i18n

import java.util.Locale

/**
 * 水印文字与逆地理地址使用的内容语言（纯 JVM，不依赖 Android）。
 * 界面文案由 Android 资源按应用语言自动选择；这里只负责资源体系之外、需要在代码中判断语言的文本。
 * 中文系统 / 应用选择简体中文时为 [ZH]，其余语言一律为 [EN]。
 */
enum class ContentLanguage(val tag: String, val locale: Locale) {
    ZH("zh-CN", Locale.SIMPLIFIED_CHINESE),
    EN("en", Locale.ENGLISH),
    ;

    companion object {
        /**
         * 当前生效的内容语言，由 [LocaleManager.sync] 在每个页面创建时按实际资源语言刷新；
         * 未同步前（如 JVM 单测）保持简体中文。
         */
        @Volatile
        var current: ContentLanguage = ZH
            internal set

        fun from(locale: Locale?): ContentLanguage = if (locale?.language == "zh") ZH else EN

        /** 按样式 JSON `i18n` 块的语言键查找，未知返回 null。 */
        fun fromTag(tag: String?): ContentLanguage? = entries.firstOrNull { it.tag.equals(tag?.trim(), ignoreCase = true) }
            ?: entries.firstOrNull { it.locale.language.equals(tag?.trim(), ignoreCase = true) }
    }
}
