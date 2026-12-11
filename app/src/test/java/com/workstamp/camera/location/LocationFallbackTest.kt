package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.KeyCipher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 百度 AK 失效、服务不可达、未配置 AK、配额用尽、断网以及境外坐标时兜底链路的行为（故障由 [BaiduFaultInjector] 注入，不发真实请求）。
 * 国内坐标取离线行政中心数据中的北京东城区中心点，境外坐标取巴黎市中心，不涉及任何真实用户位置。
 */
class LocationFallbackTest {

    private val lat = 39.9348
    private val lng = 116.4224
    private var mono = 1_000_000L

    private fun quota() = BaiduQuota(
        qps = 50,
        encodedAkProvider = { KeyCipher.encode("fake-test-ak") },
        monoClockMs = { mono },
        wallClockMs = { 0L },
    )

    private val offline = OfflineCityGeoProvider(streamProvider = { File("src/main/assets/city_geo.json").inputStream() })

    private class FakeProvider(private val source: AddressSource, private val ok: Boolean) : GeocodingProvider {
        var calls = 0
        override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem): AddressResult {
            calls++
            return if (ok) {
                AddressResult(formattedAddress = "示例市 · 示例路", success = true, source = source)
            } else {
                AddressResult.failure("模拟失败", source)
            }
        }
    }

    @After
    fun resetFault() {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.OFF
    }

    @Test
    fun akInvalidAndQuotaExceeded_disableBaiduAndFallBackToNativeGeocoder() = runBlocking {
        for (mode in listOf(BaiduFaultInjector.Mode.AK_INVALID, BaiduFaultInjector.Mode.QUOTA_EXCEEDED)) {
            BaiduFaultInjector.mode = mode
            val q = quota()
            val native = FakeProvider(AddressSource.ANDROID_GEOCODER, ok = true)
            val chain = ChainedGeocodingProvider(listOf(BaiduGeocodingProvider(q), native, offline))

            val first = chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84)
            assertTrue("$mode", first.success)
            assertEquals("$mode", AddressSource.ANDROID_GEOCODER, first.source)
            assertEquals(1, q.requestCount)

            // JVM 单测中的 org.json 是 Android 桩实现，无法解析模拟响应；这里取出模拟状态码交给配额熔断，
            // 「解析 -> 熔断」整段由真机脚本 verify-location-fallback.ps1 覆盖
            val body = BaiduFaultInjector.intercept("https://api.map.baidu.com/reverse_geocoding/v3/?ak=x")!!.body!!
            val status = Regex("\"status\":(\\d+)").find(body)!!.groupValues[1].toInt()
            q.onStatus(status, "模拟")

            // 熔断后第二次解析直接跳过百度，不再计入百度请求
            val second = chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84)
            assertEquals("$mode", AddressSource.ANDROID_GEOCODER, second.source)
            assertEquals("$mode 熔断后不应再请求百度", 1, q.requestCount)
            assertNull("$mode", q.reserve(10_000L))
        }
    }

    @Test
    fun unreachableAndNoAk_fallThroughEveryOnlineProviderToOffline() = runBlocking {
        for (mode in listOf(BaiduFaultInjector.Mode.UNREACHABLE, BaiduFaultInjector.Mode.NO_AK)) {
            BaiduFaultInjector.mode = mode
            val native = FakeProvider(AddressSource.ANDROID_GEOCODER, ok = false)
            val nominatim = FakeProvider(AddressSource.NOMINATIM, ok = false)
            val chain = ChainedGeocodingProvider(listOf(BaiduGeocodingProvider(quota()), native, nominatim, offline))

            val res = chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84)
            assertTrue("$mode", res.success)
            assertEquals("$mode", AddressSource.OFFLINE_CITY_GEO, res.source)
            assertTrue("$mode 离线地址应包含城市", res.formattedAddress.contains("北京"))
            assertEquals(1, native.calls)
            assertEquals(1, nominatim.calls)
        }
    }

    @Test
    fun interceptor_onlyTouchesBaiduHostAndNeverRealRequests() {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.AK_INVALID
        assertNull(BaiduFaultInjector.intercept("https://nominatim.openstreetmap.org/reverse?lat=1&lon=1"))
        assertNull(BaiduFaultInjector.intercept("https://ipwho.is/?lang=zh-CN"))
        assertTrue(BaiduFaultInjector.intercept("https://api.map.baidu.com/location/ip?ak=x")!!.body!!.contains("\"status\":5"))
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.OFF
        assertNull(BaiduFaultInjector.intercept("https://api.map.baidu.com/location/ip?ak=x"))
    }

    @Test
    fun noAk_neverConsumesBaiduQuota() = runBlocking {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.NO_AK
        val q = quota()
        val res = BaiduGeocodingProvider(q).reverseGeocode(lat, lng, CoordinateSystem.WGS_84)
        assertFalse(res.success)
        assertEquals(0, q.requestCount)
    }

    @Test
    fun unreachableBaidu_keepsLaterOnlineProviders() = runBlocking {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.UNREACHABLE
        val nominatim = FakeProvider(AddressSource.NOMINATIM, ok = true)
        val chain = ChainedGeocodingProvider(
            listOf(BaiduGeocodingProvider(quota()), FakeProvider(AddressSource.ANDROID_GEOCODER, ok = false), nominatim, offline),
        )
        assertEquals(AddressSource.NOMINATIM, chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84).source)
    }

    @Test
    fun networkDown_usesOfflineDataOnly() = runBlocking {
        val native = FakeProvider(AddressSource.ANDROID_GEOCODER, ok = true)
        val chain = ChainedGeocodingProvider(listOf(BaiduGeocodingProvider(quota()), native, offline), isNetworkAvailable = { false })
        val res = chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84)
        assertEquals(AddressSource.OFFLINE_CITY_GEO, res.source)
        assertEquals(0, native.calls)
    }

    @Test
    fun overseasCoordinate_skipsBaiduAndUsesGlobalFallbacks() = runBlocking {
        val q = quota()
        val native = FakeProvider(AddressSource.ANDROID_GEOCODER, ok = false)
        val nominatim = FakeProvider(AddressSource.NOMINATIM, ok = true)
        val chain = ChainedGeocodingProvider(listOf(BaiduGeocodingProvider(q), native, nominatim, offline, CoordinateTextProvider()))

        val res = chain.reverseGeocode(PARIS_LAT, PARIS_LNG, CoordinateSystem.WGS_84)
        assertEquals(AddressSource.NOMINATIM, res.source)
        assertEquals("境外坐标不应请求百度", 0, q.requestCount)
        assertEquals(1, native.calls)
    }

    @Test
    fun overseasWithoutNetwork_showsCoordinateText() = runBlocking {
        val q = quota()
        val chain = ChainedGeocodingProvider(
            listOf(BaiduGeocodingProvider(q), FakeProvider(AddressSource.ANDROID_GEOCODER, ok = true), offline, CoordinateTextProvider()),
            isNetworkAvailable = { false },
        )
        val res = chain.reverseGeocode(PARIS_LAT, PARIS_LNG, CoordinateSystem.WGS_84)
        assertTrue(res.success)
        assertEquals(AddressSource.COORDINATES, res.source)
        assertEquals("48.8566°N, 2.3522°E", res.formattedAddress)
        assertEquals(0, q.requestCount)
    }

    @Test
    fun domesticOfflineStillPrefersCityGeoOverCoordinates() = runBlocking {
        val chain = ChainedGeocodingProvider(listOf(offline, CoordinateTextProvider()), isNetworkAvailable = { false })
        assertEquals(AddressSource.OFFLINE_CITY_GEO, chain.reverseGeocode(lat, lng, CoordinateSystem.WGS_84).source)
    }

    @Test
    fun coordinateText_usesHemisphereLetters() {
        assertEquals("33.8688°S, 151.2093°E", CoordinateTextProvider.format(-33.8688, 151.2093))
        assertEquals("40.7128°N, 74.0060°W", CoordinateTextProvider.format(40.7128, -74.0060))
    }

    @Test
    fun ipFallback_skipsBroken_baiduAndUsesIpWhoIs() = runBlocking {
        for (mode in BaiduFaultInjector.Mode.entries.filter { it != BaiduFaultInjector.Mode.OFF }) {
            BaiduFaultInjector.mode = mode
            var ipWhoCalls = 0
            val provider = object : IpLocationFallbackProvider(baiduQuota = quota()) {
                override suspend fun fetchFromIpWhoIs(nowMs: Long): LocationInfo {
                    ipWhoCalls++
                    return LocationInfo(
                        latitude = lat,
                        longitude = lng,
                        accuracy = 1200f,
                        address = "示例市",
                        city = "示例市",
                        district = "",
                        timestamp = nowMs,
                        coordinateSystem = CoordinateSystem.WGS_84,
                        isValid = true,
                        provider = PROVIDER_NAME,
                        addressSource = AddressSource.IP_FALLBACK,
                    )
                }
            }
            assertNull("$mode", provider.fetchFromBaidu(0L))
            val info = provider.fetchIpLocation(0L)
            assertEquals("$mode", AddressSource.IP_FALLBACK, info?.addressSource)
            assertEquals("$mode", 1, ipWhoCalls)
        }
    }

    private companion object {
        // 公开地标城市中心点，仅用于验证境外分支
        const val PARIS_LAT = 48.8566
        const val PARIS_LNG = 2.3522
    }
}
