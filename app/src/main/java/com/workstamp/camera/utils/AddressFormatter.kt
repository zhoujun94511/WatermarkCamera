package com.workstamp.camera.utils

import com.workstamp.camera.model.AddressResult

/**
 * 水印地址格式化工具（中文优先，海外地名保持原文）。
 * 目标风格：「示例市 · 示例小区」，简洁直观，适合中老年用户阅读。
 */
object AddressFormatter {

    /**
     * 地址不可用的内部哨兵值（定位链路与缓存比较用，不直接展示）。
     * 界面与水印按语言换成对应文案：见 R.string.location_unavailable 与 WatermarkTextCatalog。
     */
    const val FALLBACK_UNAVAILABLE = "位置暂不可用"

    fun formatForWatermark(result: AddressResult): String {
        if (!result.success) return FALLBACK_UNAVAILABLE

        val cityName = normalizeCity(result.province, result.city)
        val detail = buildDetail(result)

        return when {
            cityName.isNotBlank() && detail.isNotBlank() -> "$cityName · $detail"
            detail.isNotBlank() -> detail
            cityName.isNotBlank() && result.district.isNotBlank() -> "$cityName · ${result.district}"
            cityName.isNotBlank() -> cityName
            result.formattedAddress.isNotBlank() -> cleanRawAddress(result.formattedAddress)
            else -> FALLBACK_UNAVAILABLE
        }
    }

    private fun normalizeCity(province: String, city: String): String {
        val c = city.trim()
        val p = province.trim()
        return when {
            c.isBlank() || c == "市辖区" || c == "县" || c == "省直辖县级行政区划" -> p
            else -> c
        }
    }

    private fun buildDetail(result: AddressResult): String {
        val poi = result.poiName.trim()
        if (poi.isNotBlank()) return poi

        val streetPart = buildString {
            if (result.street.isNotBlank()) append(result.street.trim())
            if (result.streetNumber.isNotBlank()) append(result.streetNumber.trim())
        }
        val district = result.district.trim()
        val township = result.township.trim()

        return when {
            streetPart.isNotBlank() -> {
                if (district.isNotBlank() && !streetPart.startsWith(district)) {
                    "$district$streetPart"
                } else {
                    streetPart
                }
            }
            township.isNotBlank() -> {
                if (district.isNotBlank() && !township.startsWith(district)) {
                    "$district$township"
                } else {
                    township
                }
            }
            district.isNotBlank() -> district
            else -> ""
        }
    }

    private fun cleanRawAddress(raw: String): String {
        return raw.trim()
            .removePrefix("中国")
            .replace(Regex("邮政编码[:：]?\\s*\\d+"), "")
            .trim()
            .ifBlank { FALLBACK_UNAVAILABLE }
    }
}
