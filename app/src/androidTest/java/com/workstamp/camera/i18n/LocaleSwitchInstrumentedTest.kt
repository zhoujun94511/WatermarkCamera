package com.workstamp.camera.i18n

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate
import android.os.SystemClock
import android.view.View
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.workstamp.camera.R
import com.workstamp.camera.ui.settings.SettingsActivity
import com.workstamp.camera.watermark.WatermarkBitmapProcessor
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * 白盒链路 F（真机）：应用语言 → 资源 → 内容语言 → 水印成片。
 * 1. values / values-zh 中每条字符串、复数都能在对应语言下按占位符格式化，英文资源不混入中文；
 * 2. UiText 与 LocaleManager.sync 在真实资源配置下解析与通知；
 * 3. LocaleManager.apply 写入/恢复应用语言；
 * 4. 每个内置样式在英文下都能合成，且与中文成片不同（文案确实被替换）。
 */
class LocaleSwitchInstrumentedTest {

    private val target: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var savedAppLocales: LocaleListCompat
    private lateinit var savedContent: ContentLanguage

    @Before
    fun setUp() {
        savedAppLocales = onMain { AppCompatDelegate.getApplicationLocales() }
        savedContent = ContentLanguage.current
    }

    @After
    fun tearDown() {
        onMain { AppCompatDelegate.setApplicationLocales(savedAppLocales) }
        ContentLanguage.current = savedContent
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = runCatching(block) }
        return out!!.getOrThrow()
    }

    private fun localized(locale: Locale): Context =
        target.createConfigurationContext(Configuration(target.resources.configuration).apply { setLocale(locale) })

    private val en by lazy { localized(Locale.ENGLISH) }
    private val zh by lazy { localized(Locale.SIMPLIFIED_CHINESE) }

    private val stringIds: Map<String, Int> by lazy {
        R.string::class.java.fields.associate { it.name to it.getInt(null) }
    }
    private val pluralIds: Map<String, Int> by lazy {
        R.plurals::class.java.fields.associate { it.name to it.getInt(null) }
    }

    private val spec = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?([sdf])""")
    private val han = Regex("""\p{IsHan}""")

    /** 按占位符类型构造参数，验证资源能被 getString(id, args) 正常格式化。 */
    private fun argsFor(raw: String): Array<Any> {
        val types = sortedMapOf<Int, Char>()
        var next = 1
        spec.findAll(raw).forEach { m ->
            val pos = m.groupValues[1].removeSuffix("$").toIntOrNull() ?: next++
            types[pos] = m.groupValues[3][0]
        }
        return types.values.map { t ->
            when (t) {
                'd' -> 3
                'f' -> 1.5
                else -> "X"
            }
        }.toTypedArray()
    }

    @Test
    fun everyStringFormatsInBothLanguages_andEnglishHasNoChinese() {
        assertTrue("应用字符串数量异常：${stringIds.size}", stringIds.size > 50)
        // 语言自称（「简体中文」）保持本族语
        val nativeNames = setOf("settings_language_zh")
        val problems = mutableListOf<String>()
        for ((name, id) in stringIds) {
            for ((tag, ctx) in listOf("en" to en, "zh" to zh)) {
                val raw = ctx.resources.getString(id)
                val args = argsFor(raw)
                val formatted = runCatching { if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args) }
                val text = formatted.getOrNull()
                if (text == null) {
                    problems += "$tag/$name 格式化失败：${formatted.exceptionOrNull()?.message}"
                    continue
                }
                if (spec.containsMatchIn(text)) problems += "$tag/$name 残留占位符：$text"
                if (tag == "en" && name !in nativeNames && han.containsMatchIn(text)) problems += "en/$name 含中文：$text"
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun zhResourcesActuallyTranslated() {
        val same = stringIds.filter { (_, id) -> en.getString(id) == zh.getString(id) }.keys
        // 与语言无关的条目（品牌名、比例、纯符号等）允许相同，但不能是大多数
        assertTrue("中英文相同的条目过多：$same", same.size < stringIds.size / 5)
        assertNotEquals(en.getString(R.string.camera_save_failed), zh.getString(R.string.camera_save_failed))
        assertTrue(han.containsMatchIn(zh.getString(R.string.camera_save_failed)))
    }

    @Test
    fun pluralsFormatForOneAndMany() {
        assertEquals(3, pluralIds.size)
        for ((name, id) in pluralIds) {
            for (n in listOf(1, 5)) {
                val e = en.resources.getQuantityString(id, n, n)
                val z = zh.resources.getQuantityString(id, n, n)
                assertTrue("en/$name($n)=$e", e.contains("$n") && !han.containsMatchIn(e))
                assertTrue("zh/$name($n)=$z", z.contains("$n") && han.containsMatchIn(z))
            }
            assertNotEquals("英文单复数应不同：$name", en.resources.getQuantityString(id, 1, 1), en.resources.getQuantityString(id, 5, 5))
        }
    }

    @Test
    fun uiTextResolvesPerContextLanguage() {
        val t = UiText.of(R.string.camera_save_no_permission)
        assertEquals(en.getString(R.string.camera_save_no_permission), t.resolve(en))
        assertEquals(zh.getString(R.string.camera_save_no_permission), t.resolve(zh))
        assertEquals("raw", UiText.Raw("raw").resolve(en))
    }

    @Test
    fun syncUpdatesContentLanguageAndNotifiesListenersOnlyOnChange() {
        val seen = mutableListOf<ContentLanguage>()
        LocaleManager.addListener { seen += it }
        ContentLanguage.current = ContentLanguage.ZH
        LocaleManager.sync(en)
        assertEquals(ContentLanguage.EN, ContentLanguage.current)
        LocaleManager.sync(en)
        LocaleManager.sync(zh)
        assertEquals(ContentLanguage.ZH, ContentLanguage.current)
        assertEquals("相同语言不重复通知", listOf(ContentLanguage.EN, ContentLanguage.ZH), seen.takeLast(2))
        assertEquals(2, seen.size)
    }

    private fun resumedSettings(): SettingsActivity? = onMain {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<SettingsActivity>().firstOrNull()
    }

    /**
     * Android 13+ 上 AppCompat 读写应用语言依赖存活的 AppCompat 页面，因此经由真实设置页点击三档按钮：
     * 点击 → 设置页以新实例淡入重开（不走系统销毁重建）→ FontScaleActivity 同步内容语言；
     * 最后点回「跟随系统」清空应用语言。
     */
    @Test
    fun settingsButtons_switchAppLanguage_reopenActivityAndSyncContentLanguage() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            fun clickAndAwait(buttonId: Int, expected: AppLanguage, expectedText: String, expectedContent: ContentLanguage) {
                val before = resumedSettings()!!
                val changes = before.getString(R.string.camera_save_failed) != expectedText
                onMain { before.findViewById<View>(buttonId).performClick() }
                val deadline = SystemClock.uptimeMillis() + 10_000
                var page: SettingsActivity? = null
                var text = ""
                while (SystemClock.uptimeMillis() < deadline) {
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                    page = resumedSettings()
                    text = page?.let { onMain { it.getString(R.string.camera_save_failed) } } ?: ""
                    if (text == expectedText && ContentLanguage.current == expectedContent) break
                    SystemClock.sleep(200)
                }
                assertEquals("点击后页面语言未切换", expectedText, text)
                assertEquals(expectedContent, ContentLanguage.current)
                if (changes) {
                    assertTrue("语言变化应以新页面实例重开", page !== before)
                    assertTrue("旧页面应被主动关闭而非系统重建", before.isFinishing)
                }
                assertEquals(expected, onMain { LocaleManager.current() })
            }
            try {
                clickAndAwait(R.id.btnLanguageZh, AppLanguage.ZH_CN, zh.getString(R.string.camera_save_failed), ContentLanguage.ZH)
                clickAndAwait(R.id.btnLanguageEn, AppLanguage.EN, en.getString(R.string.camera_save_failed), ContentLanguage.EN)
                val systemLocale = target.resources.configuration.locales[0]
                clickAndAwait(
                    R.id.btnLanguageSystem,
                    AppLanguage.SYSTEM,
                    localized(systemLocale).getString(R.string.camera_save_failed),
                    ContentLanguage.from(systemLocale),
                )
            } finally {
                onMain { AppCompatDelegate.setApplicationLocales(savedAppLocales) }
                resumedSettings()?.let { onMain { it.finish() } }
            }
        }
    }

    @Test
    fun everyTemplateRendersInEnglish_andDiffersFromChinese(): Unit = runBlocking {
        WatermarkTemplateRegistry.install(target)
        val templates = WatermarkTemplateRegistry.templates
        assertTrue("应加载全部内置样式：${templates.map { it.id }}", templates.size >= 5)
        val dir = File(target.cacheDir, "wm_i18n").apply { mkdirs() }
        val src = File(dir, "src.jpg").also { solidJpeg(it, 1080, 1440) }
        val processor = WatermarkBitmapProcessor()
        try {
            for (base in templates) {
                val enSpec = WatermarkTemplateRegistry.resolve(base.id, ContentLanguage.EN)
                assertFalse("${base.id} 英文样式名含中文：${enSpec.label}", han.containsMatchIn(enSpec.label))
                enSpec.fields.forEach { assertFalse("${base.id} 英文字段含中文：${it.label}", han.containsMatchIn(it.label)) }

                val outputs = listOf(ContentLanguage.ZH, ContentLanguage.EN).map { lang ->
                    val texts = WatermarkTextCatalog.of(lang)
                    val out = File(dir, "${base.id}_${lang.name}.jpg")
                    val result = processor.process(
                        sourceFile = src,
                        outputFile = out,
                        config = WatermarkConfig(
                            badgeText = texts.fieldBadge,
                            timeText = "14:05",
                            dateWeekdayText = "2026/12/09 ${texts.weekdays[3]}",
                            locationText = "",
                            template = WatermarkTemplateRegistry.resolve(base.id, lang),
                            lang = lang,
                        ),
                        jpegQuality = 95,
                    )
                    assertEquals(1080, result.width)
                    assertEquals(1440, result.height)
                    assertTrue(result.bounds.left >= 0f && result.bounds.right <= 1081f && result.bounds.bottom <= 1441f)
                    out.readBytes().also { out.delete() }
                }
                assertFalse("${base.id}：中英文成片完全相同，说明文案未切换", outputs[0].contentEquals(outputs[1]))
            }
        } finally {
            src.delete()
        }
    }

    @Test
    fun englishConfigUsesEnglishLocationFallback() {
        val c = WatermarkConfig(timeText = "", dateWeekdayText = "", locationText = "位置暂不可用", lang = ContentLanguage.EN)
        assertEquals("Location unavailable", c.plainLocationText)
        assertTrue(c.formattedLocationLine.startsWith("Location: "))
    }

    private fun solidJpeg(file: File, w: Int, h: Int) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.rgb(92, 106, 120))
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        } finally {
            bmp.recycle()
        }
    }
}
