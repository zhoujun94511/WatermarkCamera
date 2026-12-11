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
import java.net.URLEncoder
import java.util.Locale

/**
 * 百度逆地理编码适配器（国内坐标的增强通道；境外坐标直接跳过，交给后续全球兜底链）。
 * AK 从构建期加密的 BuildConfig.BAIDU_AK_ENC 动态解密获取，绝不在源码中以明文存在。
 * 若未配置 AK、配额限流/熔断、无网络或请求失败，返回明确失败结果以便自动降级至 Android 原生 Geocoder。
 */
class BaiduGeocodingProvider internal constructor(
    private val quota: BaiduQuota,
    private val http: HttpGet,
) : GeocodingProvider {

    constructor(quota: BaiduQuota = BaiduQuota.shared) : this(quota, DefaultHttpGet)

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult {
        val wgs = CoordinateConverter.toWgs84(latitude, longitude, coordinateSystem)
        if (CoordinateConverter.isOutOfChina(wgs.latitude, wgs.longitude)) {
            AppLogger.d(TAG) { "境外坐标，跳过百度地址解析" }
            return AddressResult.failure("境外坐标不使用百度", AddressSource.BAIDU)
        }
        val ak = quota.ak
        if (ak.isBlank()) {
            return AddressResult.failure("未配置百度 AK", AddressSource.BAIDU)
        }
        if (!quota.acquire()) {
            AppLogger.d(TAG) { "百度配额限流或已停用，本次跳过百度地址解析" }
            return AddressResult.failure("百度配额限流", AddressSource.BAIDU)
        }
        AppLogger.i(TAG, "请求百度地址解析（本次运行第${quota.requestCount}次百度请求）")

        val coordType = when (coordinateSystem) {
            CoordinateSystem.WGS_84 -> "wgs84ll"
            CoordinateSystem.GCJ_02 -> "gcj02ll"
            CoordinateSystem.BD_09 -> "bd09ll"
        }

        val urlStr = String.format(
            Locale.US,
            "https://api.map.baidu.com/reverse_geocoding/v3/?ak=%s&output=json&coordtype=%s&location=%.6f,%.6f&extensions_poi=1&radius=$POI_MAX_DISTANCE_METERS&language=${GeoLanguage.baidu()}",
            URLEncoder.encode(ak, "UTF-8"),
            coordType,
            latitude,
            longitude,
        )

        return try {
            val resp = http(urlStr, emptyMap())
            if (!resp.isOk) {
                return AddressResult.failure("百度服务 HTTP ${resp.code}", AddressSource.BAIDU)
            }
            parseBaiduResponse(resp.body.orEmpty())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.w(TAG, "百度地址解析失败：${t.message}")
            AddressResult.failure(t.localizedMessage ?: "百度逆地理请求异常", AddressSource.BAIDU)
        }
    }

    internal fun parseBaiduResponse(jsonBody: String): AddressResult {
        return try {
            val root = JSONObject(jsonBody)
            val status = root.optInt("status", -1)
            if (status != 0) {
                val msg = root.optString("message", "status=$status")
                quota.onStatus(status, msg)
                AppLogger.w(TAG, "百度地址解析返回错误：状态码$status，$msg")
                return AddressResult.failure("百度服务返回异常($status): $msg", AddressSource.BAIDU)
            }
            val result = root.optJSONObject("result")
                ?: return AddressResult.failure("百度返回为空", AddressSource.BAIDU)
            val comp = result.optJSONObject("addressComponent")
            val province = comp?.optString("province", "").orEmpty()
            val city = comp?.optString("city", "").orEmpty()
            val district = comp?.optString("district", "").orEmpty()
            val street = comp?.optString("street", "").orEmpty()
            val streetNumber = comp?.optString("street_number", "").orEmpty()
            val township = comp?.optString("town", "").orEmpty()

            // 百度默认按综合排序，第一个 POI 可能在几百米外；只采用足够近的 POI，否则退回街道地址
            val pois = result.optJSONArray("pois")
            val firstPoi = (0 until (pois?.length() ?: 0))
                .mapNotNull { pois?.optJSONObject(it) }
                .filter { (it.optString("distance").toIntOrNull() ?: Int.MAX_VALUE) <= POI_MAX_DISTANCE_METERS }
                .minByOrNull { it.optString("distance").toInt() }
                ?.optString("name", "")
                .orEmpty()
            val rawFormatted = result.optString("formatted_address", "")

            val base = AddressResult(
                formattedAddress = rawFormatted,
                province = province,
                city = city,
                district = district,
                street = street,
                streetNumber = streetNumber,
                township = township,
                poiName = firstPoi,
                success = true,
                source = AddressSource.BAIDU,
            )
            val display = AddressFormatter.formatForWatermark(base)
            if (display == AddressFormatter.FALLBACK_UNAVAILABLE) {
                AddressResult.failure("百度未解析出有效地址", AddressSource.BAIDU)
            } else {
                base.copy(formattedAddress = display)
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "百度返回数据解析失败", t)
            AddressResult.failure("解析百度地址失败", AddressSource.BAIDU)
        }
    }

    private companion object {
        const val TAG = "BaiduGeocoder"
        const val POI_MAX_DISTANCE_METERS = 100
    }
}
