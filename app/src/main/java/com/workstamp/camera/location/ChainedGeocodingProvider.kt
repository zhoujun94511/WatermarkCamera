package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.AppLogger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 多级逆地理编码责任链：
 * 依次尝试 百度逆地理（仅国内坐标） -> Android 原生 Geocoder -> Nominatim -> 本地离线 city_geo.json -> 经纬度文本，
 * 带在线网络预判与总超时上限保护，避免弱网/局域网无外网场景长时间串行阻塞；
 * 返回首个有效地址，全部失败时优雅返回失败结果。
 */
class ChainedGeocodingProvider(
    private val providers: List<GeocodingProvider>,
    private val isNetworkAvailable: () -> Boolean = { true },
    private val onlineTotalTimeoutMs: Long = DEFAULT_ONLINE_TIMEOUT_MS,
) : GeocodingProvider {

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult {
        val onlineProviders = providers.filterNot { it is OfflineGeocodingProvider }
        val offlineProviders = providers.filterIsInstance<OfflineGeocodingProvider>()
        var lastError = "地址解析失败"

        if (onlineProviders.isNotEmpty() && isNetworkAvailable()) {
            val onlineResult = withTimeoutOrNull(onlineTotalTimeoutMs) {
                var err = lastError
                for (provider in onlineProviders) {
                    val res = provider.reverseGeocode(latitude, longitude, coordinateSystem)
                    if (res.success && res.formattedAddress.isNotBlank()) {
                        AppLogger.d(TAG) { "地址解析成功（${res.source}）：${res.formattedAddress}" }
                        return@withTimeoutOrNull res
                    }
                    if (!res.errorMessage.isNullOrBlank()) {
                        err = res.errorMessage
                    }
                }
                AddressResult.failure(err)
            }
            if (onlineResult != null && onlineResult.success && onlineResult.formattedAddress.isNotBlank()) {
                return onlineResult
            }
            if (onlineResult == null) {
                lastError = "在线逆地理总超时"
                AppLogger.w(TAG, "在线地址解析超时（${onlineTotalTimeoutMs / 1000}秒），改用离线数据")
            } else if (!onlineResult.errorMessage.isNullOrBlank()) {
                lastError = onlineResult.errorMessage
            }
        }

        for (provider in offlineProviders) {
            val res = provider.reverseGeocode(latitude, longitude, coordinateSystem)
            if (res.success && res.formattedAddress.isNotBlank()) {
                AppLogger.d(TAG) { "地址解析成功（离线 ${res.source}）：${res.formattedAddress}" }
                return res
            }
            if (!res.errorMessage.isNullOrBlank()) {
                lastError = res.errorMessage
            }
        }
        return AddressResult.failure(lastError)
    }

    override suspend fun prewarm() {
        providers.forEach { it.prewarm() }
    }

    private companion object {
        const val TAG = "ChainedGeocoder"
        const val DEFAULT_ONLINE_TIMEOUT_MS = 8_000L
    }
}
