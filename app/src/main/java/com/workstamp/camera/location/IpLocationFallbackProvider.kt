package com.workstamp.camera.location

import com.workstamp.camera.i18n.GeoLanguage
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.CoordinateConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 室内/无 SIM 卡环境下的网络 IP 定位最终兜底：
 * - 仅当 GMS 与 Android 原生定位在 6 秒内均未返回任何硬件定位点时才触发；
 * - 依次尝试 百度 IP 定位（国内可到区县）-> ipwho.is（全球，优先中文），整体限时 5 秒；
 * - 国内外结果均接受：有中文地名用中文，没有时保留英文原文，海外显示为「国家 · 城市」；
 * - 标记 provider = PROVIDER_NAME ("ip_fallback") 与 AddressSource.IP_FALLBACK，
 *   绝不写入伪造的高精度 EXIF GPS，也绝不覆盖已有硬件定位点。
 */
open class IpLocationFallbackProvider internal constructor(
    private val baiduQuota: BaiduQuota?,
    private val http: HttpGet,
) {

    constructor(baiduQuota: BaiduQuota? = BaiduQuota.shared) : this(baiduQuota, DefaultHttpGet)

    /** 整条兜底链限时 [TOTAL_TIMEOUT_MS]，保证 12 秒定位看门狗按时给出结果。 */
    open suspend fun fetchIpLocation(nowMs: Long = System.currentTimeMillis()): LocationInfo? =
        withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            fetchFromBaidu(nowMs) ?: fetchFromIpWhoIs(nowMs)
        }

    internal open suspend fun fetchFromBaidu(nowMs: Long): LocationInfo? {
        val quota = baiduQuota ?: return null
        val ak = quota.ak
        if (ak.isBlank() || !quota.acquire()) return null
        AppLogger.i(TAG, "请求百度IP定位（本次运行第${quota.requestCount}次百度请求）")
        return requestJson("https://api.map.baidu.com/location/ip?ak=${URLEncoder.encode(ak, "UTF-8")}&coor=bd09ll") { root ->
            parseBaiduIpJson(root, nowMs)
        }
    }

    /** 百度 IP 定位：坐标为 BD-09，转换为 WGS-84 后与硬件定位统一处理。 */
    internal fun parseBaiduIpJson(root: JSONObject, nowMs: Long): LocationInfo? {
        val status = root.optInt("status", -1)
        if (status != 0) {
            val msg = root.optString("message", "status=$status")
            baiduQuota?.onStatus(status, msg)
            AppLogger.w(TAG, "百度IP定位返回错误：状态码$status，$msg")
            return null
        }
        val content = root.optJSONObject("content") ?: return null
        val point = content.optJSONObject("point") ?: return null
        val detail = content.optJSONObject("address_detail")
        return buildBaiduIpLocation(
            bdLat = point.optString("y").toDoubleOrNull() ?: return null,
            bdLng = point.optString("x").toDoubleOrNull() ?: return null,
            province = detail?.optString("province", "").orEmpty().trim(),
            city = detail?.optString("city", "").orEmpty().trim(),
            district = detail?.optString("district", "").orEmpty().trim(),
            nowMs = nowMs,
        )
    }

    internal fun buildBaiduIpLocation(
        bdLat: Double,
        bdLng: Double,
        province: String,
        city: String,
        district: String,
        nowMs: Long,
    ): LocationInfo? {
        if (bdLat == 0.0 && bdLng == 0.0) return null
        val address = if (city.isNotBlank() && district.isNotBlank()) {
            "$city · $district"
        } else {
            buildRegionCity(province, city) ?: return null
        }
        val wgs = CoordinateConverter.bd09ToWgs84(bdLat, bdLng)
        return LocationInfo(
            latitude = wgs.latitude,
            longitude = wgs.longitude,
            accuracy = IP_FALLBACK_ACCURACY_METERS,
            address = address,
            city = city.ifBlank { province },
            district = district,
            timestamp = nowMs,
            coordinateSystem = CoordinateSystem.WGS_84,
            isValid = true,
            provider = PROVIDER_NAME,
            addressSource = AddressSource.IP_FALLBACK,
        )
    }

    internal open suspend fun fetchFromIpWhoIs(nowMs: Long): LocationInfo? {
        return requestJson("https://ipwho.is/?lang=${GeoLanguage.ipWhoIs()}") { root ->
            parseIpWhoIsJson(root, nowMs)
        }
    }

    internal fun parseIpWhoIsJson(root: JSONObject, nowMs: Long): LocationInfo? {
        if (!root.optBoolean("success", false)) return null
        val lat = root.optDouble("latitude", Double.NaN)
        val lng = root.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lng.isNaN() || (lat == 0.0 && lng == 0.0)) return null
        val region = root.optString("region", "").trim()
        val city = root.optString("city", "").trim()
        val countryCode = root.optString("country_code", "").trim()
        val address = if (countryCode.isNotEmpty() && !countryCode.equals(CHINA_COUNTRY_CODE, ignoreCase = true)) {
            buildRegionCity(root.optString("country", "").trim(), city.ifBlank { region })
        } else {
            buildRegionCity(region, city)
        } ?: return null
        return LocationInfo(
            latitude = lat,
            longitude = lng,
            accuracy = IP_FALLBACK_ACCURACY_METERS,
            address = address,
            city = city.ifBlank { region },
            district = "",
            timestamp = nowMs,
            coordinateSystem = CoordinateSystem.WGS_84,
            isValid = true,
            provider = PROVIDER_NAME,
            addressSource = AddressSource.IP_FALLBACK,
        )
    }

    /** 拼接「上级区域 · 城市」，国内外地名均接受；两者相同时只保留一个。 */
    internal fun buildRegionCity(region: String, city: String): String? {
        val validRegion = region.trim()
        val validCity = city.trim()
        return when {
            validRegion.isNotBlank() && validCity.isNotBlank() && validRegion != validCity ->
                "$validRegion · $validCity"
            validCity.isNotBlank() -> validCity
            validRegion.isNotBlank() -> validRegion
            else -> null
        }
    }

    private suspend fun requestJson(urlStr: String, parser: (JSONObject) -> LocationInfo?): LocationInfo? {
        return try {
            val resp = http(urlStr, mapOf("User-Agent" to "WatermarkCamera-Android/1.0"))
            if (!resp.isOk) return null
            val result = parser(JSONObject(resp.body.orEmpty()))
            if (result != null) {
                // 地址与坐标属于用户隐私，仅在 DEBUG 级别输出
                AppLogger.i(TAG, "IP兜底定位成功")
                AppLogger.d(TAG) { "IP兜底定位结果：${result.address}（${result.latitude}, ${result.longitude}）" }
            }
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // 只记录域名：完整 URL 含百度 AK
            AppLogger.w(TAG, "IP兜底定位失败（${java.net.URI(urlStr).host}）：${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "IpLocationFallback"
        const val PROVIDER_NAME = LocationInfo.IP_FALLBACK_PROVIDER
        private const val IP_FALLBACK_ACCURACY_METERS = 1200f
        private const val TOTAL_TIMEOUT_MS = 5_000L
        private const val CHINA_COUNTRY_CODE = "CN"
    }
}
