package com.workstamp.camera.watermark

import android.content.Context
import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.watermark.spec.LocalizedText
import com.workstamp.camera.watermark.spec.TemplateSpecLoader
import com.workstamp.camera.watermark.spec.WatermarkTemplateSpec
import kotlin.concurrent.thread

/**
 * 水印样式注册表：从 assets/watermark_templates/ 加载样式 JSON，一次加载、全进程共享。
 * 配置全部不可用时保留代码内置的经典样式，拍照流程不受配置错误影响。
 */
object WatermarkTemplateRegistry {

    const val DEFAULT_ID = "classic"
    const val ASSET_DIR = "watermark_templates"
    private const val TAG = "WatermarkTemplates"

    val BUILTIN_CLASSIC: WatermarkTemplateSpec by lazy {
        ClassicPainter.buildSpec(
            id = DEFAULT_ID,
            label = "经典打卡",
            order = 10,
            translations = mapOf(ContentLanguage.EN to LocalizedText(label = "Classic")),
        )
    }

    val loader = TemplateSpecLoader(WatermarkLayouts::find)

    @Volatile
    private var appContext: Context? = null

    /** 按 order 排序的全部可用样式；首次访问时同步加载（[install] 会在后台预热）。 */
    val templates: List<WatermarkTemplateSpec> by lazy { load() }

    fun install(context: Context) {
        appContext = context.applicationContext
        thread(name = "wm-template-load", isDaemon = true) { templates }
    }

    fun resolve(id: String?): WatermarkTemplateSpec = resolveIn(templates, id)

    /** 按 [lang] 本地化后的样式，供绘制与样式面板展示。 */
    fun resolve(id: String?, lang: ContentLanguage): WatermarkTemplateSpec = resolve(id).localized(lang)

    fun localizedTemplates(lang: ContentLanguage = ContentLanguage.current): List<WatermarkTemplateSpec> =
        templates.map { it.localized(lang) }

    /** 按 id 查找（忽略大小写，兼容旧版本保存的枚举名如 `BIG_TIME`），找不到回退经典样式或第一个样式。 */
    fun resolveIn(list: List<WatermarkTemplateSpec>, id: String?): WatermarkTemplateSpec =
        list.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
            ?: list.firstOrNull { it.id == DEFAULT_ID }
            ?: list.firstOrNull()
            ?: BUILTIN_CLASSIC

    private fun load(): List<WatermarkTemplateSpec> {
        val context = appContext ?: return listOf(BUILTIN_CLASSIC)
        val startMs = System.currentTimeMillis()
        val sources = try {
            context.assets.list(ASSET_DIR).orEmpty()
                .filter { it.endsWith(".json") }
                .map { name -> name to context.assets.open("$ASSET_DIR/$name").use { it.readBytes().toString(Charsets.UTF_8) } }
        } catch (e: Exception) {
            AppLogger.e(TAG, "读取水印样式配置失败，已回退内置经典样式", e)
            emptyList()
        }
        val result = loader.loadAll(sources, BUILTIN_CLASSIC)
        result.issues.forEach { issue ->
            val msg = "水印样式配置 ${issue.source}：${issue.message}"
            if (issue.fatal) AppLogger.e(TAG, msg) else AppLogger.w(TAG, msg)
        }
        AppLogger.i(
            TAG,
            "水印样式配置已加载：${result.specs.size} 个（${result.specs.joinToString { "${it.label}(${it.id})" }}），" +
                "耗时=${System.currentTimeMillis() - startMs}ms",
        )
        return result.specs
    }
}
