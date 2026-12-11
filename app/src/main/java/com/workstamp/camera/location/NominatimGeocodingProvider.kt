package com.workstamp.camera.location

import com.workstamp.camera.i18n.GeoLanguage
import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.CoordinateConverter
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.Locale

/**
 * 全球通用 OpenStreetMap Nominatim 逆地理编码兜底通道：
 * - 无需 API Key，兼容国内外手机与海外旅行场景；
 * - 仅在前置百度/系统 Geocoder 均失败时作为兜底调用，优先简体中文，没有中文时返回当地语言或英文原文。
 */
class NominatimGeocodingProvider internal constructor(
    private val http: HttpGet,
    private val monoClockMs: () -> Long,
) : GeocodingProvider {

    constructor() : this(DefaultHttpGet, { System.nanoTime() / 1_000_000L })

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult {
        if (!tryAcquireSlot(monoClockMs())) {
            return AddressResult.failure("Nominatim 限流（每秒最多 1 次）", AddressSource.NOMINATIM)
        }
        val wgs = CoordinateConverter.toWgs84(latitude, longitude, coordinateSystem)
        val urlStr = String.format(
            Locale.US,
            "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.6f&lon=%.6f&zoom=18&addressdetails=1&accept-language=%s",
            wgs.latitude,
            wgs.longitude,
            GeoLanguage.nominatimQuery(),
        )

        return try {
            val resp = http(
                urlStr,
                mapOf(
                    "User-Agent" to "WatermarkCamera-Android/1.0 (com.workstamp.camera)",
                    "Accept-Language" to GeoLanguage.nominatimHeader(),
                ),
            )
            if (!resp.isOk) {
                return AddressResult.failure("Nominatim HTTP ${resp.code}", AddressSource.NOMINATIM)
            }
            parseResponse(resp.body.orEmpty())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Nominatim 地址解析失败：${t.message}")
            AddressResult.failure(t.localizedMessage ?: "全球逆地理请求失败", AddressSource.NOMINATIM)
        }
    }

    internal fun parseResponse(jsonBody: String): AddressResult {
        return try {
            val root = JSONObject(jsonBody)
            val addr = root.optJSONObject("address")
                ?: return AddressResult.failure("Nominatim 返回为空", AddressSource.NOMINATIM)
            val province = addr.optString("state", "").ifBlank { addr.optString("province", "") }
            val city = addr.optString("city", "")
                .ifBlank { addr.optString("town", "") }
                .ifBlank { addr.optString("county", "") }
            val district = addr.optString("city_district", "")
                .ifBlank { addr.optString("suburb", "") }
                .ifBlank { addr.optString("district", "") }
            val road = addr.optString("road", "")
            val house = addr.optString("house_number", "")
            val poi = root.optString("name", "").ifBlank {
                addr.optString("amenity", "")
                    .ifBlank { addr.optString("building", "") }
                    .ifBlank { addr.optString("neighbourhood", "") }
            }

            val base = AddressResult(
                formattedAddress = root.optString("display_name", ""),
                province = province,
                city = city,
                district = district,
                street = road,
                streetNumber = house,
                poiName = poi,
                success = true,
                source = AddressSource.NOMINATIM,
            )
            val display = AddressFormatter.formatForWatermark(base)
            if (display == AddressFormatter.FALLBACK_UNAVAILABLE) {
                AddressResult.failure("Nominatim 地址为空", AddressSource.NOMINATIM)
            } else {
                base.copy(formattedAddress = display)
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Nominatim 返回数据解析失败", t)
            AddressResult.failure("解析全球地址失败", AddressSource.NOMINATIM)
        }
    }

    private companion object {
        const val TAG = "NominatimGeocoder"

        // Nominatim 使用政策：每个应用每秒最多 1 次请求，超出会被封禁 IP
        const val MIN_INTERVAL_MS = 1_100L
        var lastRequestAtMs = Long.MIN_VALUE / 2

        @Synchronized
        fun tryAcquireSlot(now: Long): Boolean {
            if (now - lastRequestAtMs < MIN_INTERVAL_MS) return false
            lastRequestAtMs = now
            return true
        }
    }
}
