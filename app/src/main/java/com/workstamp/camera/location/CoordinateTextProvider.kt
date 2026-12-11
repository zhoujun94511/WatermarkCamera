package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.CoordinateConverter
import java.util.Locale
import kotlin.math.abs

/**
 * 最后一级离线兜底：所有地名解析都失败（如海外断网、国内离线数据未命中）但 GPS 有效时，
 * 地点行显示 WGS-84 经纬度文本，例如「48.8566°N, 2.3522°E」。
 */
class CoordinateTextProvider : OfflineGeocodingProvider {

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult {
        if (latitude.isNaN() || longitude.isNaN() || (latitude == 0.0 && longitude == 0.0)) {
            return AddressResult.failure("坐标无效", AddressSource.COORDINATES)
        }
        val wgs = CoordinateConverter.toWgs84(latitude, longitude, coordinateSystem)
        return AddressResult(
            formattedAddress = format(wgs.latitude, wgs.longitude),
            success = true,
            source = AddressSource.COORDINATES,
        )
    }

    companion object {
        fun format(latitude: Double, longitude: Double): String = String.format(
            Locale.US,
            "%.4f°%s, %.4f°%s",
            abs(latitude),
            if (latitude >= 0.0) "N" else "S",
            abs(longitude),
            if (longitude >= 0.0) "E" else "W",
        )
    }
}
