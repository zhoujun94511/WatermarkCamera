package com.workstamp.camera.location

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.workstamp.camera.i18n.GeoLanguage
import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.CoordinateConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Android 原生 Geocoder 逆地理编码兜底实现。
 * - 语言随应用内容语言（见 GeoLanguage）：中文时优先简体中文，海外无中文地名时系统返回当地语言原文；
 * - Android 13（API 33）及以上使用异步 GeocodeListener API；
 * - Android 8~12L（API 26~32）在 Dispatchers.IO 后台线程调用。
 */
class NativeGeocodingProvider(
    private val context: Context,
) : GeocodingProvider {

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult {
        if (!Geocoder.isPresent()) {
            return AddressResult.failure("设备未提供系统 Geocoder 服务", AddressSource.ANDROID_GEOCODER)
        }

        val wgs = CoordinateConverter.toWgs84(latitude, longitude, coordinateSystem)
        val geocoder = Geocoder(context.applicationContext, GeoLanguage.geocoderLocale())

        val address = withTimeoutOrNull(TIMEOUT_MS) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                fetchAsyncApi33(geocoder, wgs.latitude, wgs.longitude)
            } else {
                fetchLegacyBackground(geocoder, wgs.latitude, wgs.longitude)
            }
        } ?: return AddressResult.failure("系统 Geocoder 解析超时或无结果", AddressSource.ANDROID_GEOCODER)

        return mapAndroidAddress(address)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun fetchAsyncApi33(
        geocoder: Geocoder,
        lat: Double,
        lng: Double,
    ): Address? = suspendCancellableCoroutine { cont ->
        try {
            geocoder.getFromLocation(
                lat,
                lng,
                1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        if (cont.isActive) cont.resume(addresses.firstOrNull())
                    }

                    override fun onError(errorMessage: String?) {
                        AppLogger.w(TAG, "系统地址解析出错：$errorMessage")
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "系统地址解析异常", t)
            if (cont.isActive) cont.resume(null)
        }
    }

    /**
     * 旧版同步 Geocoder 为不可中断的 Binder 调用：脱离协程在 IO 线程池执行，
     * 超时/取消时挂起方立即恢复，不再被阻塞调用拖住整条逆地理链。
     */
    @Suppress("DEPRECATION")
    private suspend fun fetchLegacyBackground(
        geocoder: Geocoder,
        lat: Double,
        lng: Double,
    ): Address? = suspendCancellableCoroutine { cont ->
        Dispatchers.IO.asExecutor().execute {
            val result = try {
                geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "系统地址解析失败（旧版接口）：${t.message}")
                null
            }
            if (cont.isActive) cont.resume(result)
        }
    }

    private fun mapAndroidAddress(addr: Address): AddressResult {
        val province = addr.adminArea.orEmpty().trim()
        val city = addr.locality.orEmpty().trim()
        val district = addr.subLocality.orEmpty().trim()
        val street = addr.thoroughfare.orEmpty().trim()
        val streetNum = addr.subThoroughfare.orEmpty().trim()
        val feature = addr.featureName.orEmpty().trim()
        val poi = if (feature.isNotBlank() && feature != streetNum && feature != street && feature != district) {
            feature
        } else {
            ""
        }
        val rawLine = if (addr.maxAddressLineIndex >= 0) addr.getAddressLine(0).orEmpty() else ""

        val base = AddressResult(
            formattedAddress = rawLine,
            province = province,
            city = city,
            district = district,
            street = street,
            streetNumber = streetNum,
            poiName = poi,
            success = true,
            source = AddressSource.ANDROID_GEOCODER,
        )
        val display = AddressFormatter.formatForWatermark(base)
        return if (display == AddressFormatter.FALLBACK_UNAVAILABLE) {
            AddressResult.failure("系统 Geocoder 未返回有效地址", AddressSource.ANDROID_GEOCODER)
        } else {
            base.copy(formattedAddress = display)
        }
    }

    private companion object {
        const val TAG = "NativeGeocoder"
        const val TIMEOUT_MS = 5_000L
    }
}
