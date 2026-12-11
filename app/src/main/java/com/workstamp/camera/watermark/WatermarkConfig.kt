package com.workstamp.camera.watermark

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.i18n.WatermarkTextCatalog
import com.workstamp.camera.model.WatermarkPosition
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.watermark.spec.WatermarkTemplateSpec

/**
 * 水印渲染输入配置（预览与最终成片共用同一数据结构）。
 * [lang] 决定地点前缀与「位置暂不可用」等固定文案；样式标签请传入已按语言本地化的 [template]。
 */
data class WatermarkConfig(
    val badgeText: String = WatermarkTextCatalog.of(ContentLanguage.current).fieldBadge,
    val timeText: String,
    val dateWeekdayText: String,
    val locationText: String,
    val fontScale: Float = 1.0f,
    val position: WatermarkPosition = WatermarkPosition.BOTTOM_LEFT,
    val template: WatermarkTemplateSpec = WatermarkTemplateRegistry.BUILTIN_CLASSIC,
    val lang: ContentLanguage = ContentLanguage.current,
) {
    private val texts: WatermarkTextCatalog.Texts
        get() = WatermarkTextCatalog.of(lang)

    /** 不带地点前缀的地点文本，供自带标签或分隔符的模板使用。 */
    val plainLocationText: String
        get() = stripLocationPrefix(displayLocation())

    /**
     * 带地点前缀（如「地点：」「Location: 」）的完整地点展示文本。
     */
    val formattedLocationLine: String
        get() = texts.locationPrefix + plainLocationText

    /** 空白或内部哨兵值「位置暂不可用」统一换成当前语言的不可用文案。 */
    private fun displayLocation(): String {
        val clean = stripLocationPrefix(locationText.trim())
        return if (clean.isBlank() || clean == AddressFormatter.FALLBACK_UNAVAILABLE) texts.locationUnavailable else clean
    }

    private fun stripLocationPrefix(text: String): String {
        val prefix = WatermarkTextCatalog.allLocationPrefixes.firstOrNull { text.startsWith(it) } ?: return text
        return text.removePrefix(prefix).trim()
    }
}
