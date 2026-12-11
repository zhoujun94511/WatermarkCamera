package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.CoordinateSystem

/**
 * 逆地理编码提供者抽象接口。
 */
interface GeocodingProvider {
    suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem = CoordinateSystem.WGS_84,
    ): AddressResult

    /** 后台预热本地数据，避免首次解析时在逆地理关键路径上付出加载成本。 */
    suspend fun prewarm() = Unit
}

/** 不依赖网络的本地兜底：责任链在在线通道之后、且断网时仍会依次调用。 */
interface OfflineGeocodingProvider : GeocodingProvider
