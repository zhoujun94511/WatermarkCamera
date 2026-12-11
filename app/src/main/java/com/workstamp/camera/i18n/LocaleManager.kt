package com.workstamp.camera.i18n

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import com.workstamp.camera.utils.AppLogger
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 应用语言统一入口：
 * - 选择与持久化交给 AppCompat 按应用语言（Android 13+ 由系统保存，旧版本由 AppLocalesMetadataHolderService 自动保存），
 *   切换后 AppCompat 自动重建所有页面；
 * - 每个页面创建时调用 [sync]，按页面实际资源语言刷新 [ContentLanguage.current]，
 *   语言变化时通知监听者（如清空旧语言的地址缓存）。
 */
object LocaleManager {

    private const val TAG = "LocaleManager"

    private val listeners = CopyOnWriteArrayList<(ContentLanguage) -> Unit>()

    fun current(): AppLanguage {
        val locales = AppCompatDelegate.getApplicationLocales()
        return if (locales.isEmpty) AppLanguage.SYSTEM else AppLanguage.fromLanguage(locales[0]?.language)
    }

    fun apply(language: AppLanguage) {
        if (language == current()) return
        AppLogger.i(TAG, "切换应用语言：${current().name} → ${language.name}")
        val locales = if (language == AppLanguage.SYSTEM) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.tag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    fun sync(context: Context) {
        val locale = ConfigurationCompat.getLocales(context.resources.configuration)[0]
        val resolved = ContentLanguage.from(locale)
        val previous = ContentLanguage.current
        if (resolved == previous) return
        ContentLanguage.current = resolved
        AppLogger.i(TAG, "内容语言：${previous.name} → ${resolved.name}（${locale?.toLanguageTag()}）")
        listeners.forEach { it(resolved) }
    }

    fun addListener(listener: (ContentLanguage) -> Unit) {
        listeners += listener
    }
}
