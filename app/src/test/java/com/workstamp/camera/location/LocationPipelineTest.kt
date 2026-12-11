package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocationPipelineTest {

    @Test
    fun offlineCityGeoProvider_matchesRealCityJsonAndRejectsOcean() = runBlocking {
        val jsonFile = File("src/main/assets/city_geo.json")
        assertTrue("Expected city_geo.json to exist at ${jsonFile.absolutePath}", jsonFile.exists())

        val provider = OfflineCityGeoProvider(streamProvider = { jsonFile.inputStream() })

        // 北京东城区坐标
        val beijing = provider.reverseGeocode(39.9348, 116.4224, CoordinateSystem.WGS_84)
        assertTrue(beijing.success)
        assertEquals(AddressSource.OFFLINE_CITY_GEO, beijing.source)
        assertTrue("Actual: ${beijing.formattedAddress}", beijing.formattedAddress.contains("北京"))

        // 太平洋公海坐标，不应错误匹配中国城市
        val ocean = provider.reverseGeocode(10.0, 160.0, CoordinateSystem.WGS_84)
        assertFalse(ocean.success)
    }

    @Test
    fun chainedGeocodingProvider_fallsBackInPriorityOrder() = runBlocking {
        val failBaidu = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ) = AddressResult.failure("未配置百度 AK", AddressSource.BAIDU)
        }
        val okNative = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ) = AddressResult(
                formattedAddress = "示例市 · 示例小区",
                city = "示例市",
                district = "示例区",
                success = true,
                source = AddressSource.ANDROID_GEOCODER,
            )
        }

        val chain = ChainedGeocodingProvider(listOf(failBaidu, okNative))
        val res = chain.reverseGeocode(39.9348, 116.4224, CoordinateSystem.WGS_84)
        assertTrue(res.success)
        assertEquals(AddressSource.ANDROID_GEOCODER, res.source)
        assertEquals("示例市 · 示例小区", res.formattedAddress)
    }

    @Test
    fun locationRepository_enforcesFreshnessAndAccuracy() = runBlocking {
        var now = 1_000_000L
        var geocodeCalls = 0
        val stubGeocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ): AddressResult {
                geocodeCalls++
                return AddressResult(
                    formattedAddress = "示例市 · 示例小区",
                    city = "示例市",
                    district = "示例区",
                    success = true,
                    source = AddressSource.ANDROID_GEOCODER,
                )
            }
        }

        val repo = LocationRepository(
            locationProvider = null,
            geocodingProvider = stubGeocoder,
            prefs = null,
            clockMs = { now },
            externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        // 精度过差（3500m 超过 3000m 上限）应被忽略
        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.9348,
                longitude = 116.4224,
                accuracy = 3500f,
                address = "",
                timestamp = now,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
            ),
        )
        assertNull(repo.getFreshLocationForCapture(now))

        // 正常高精度点应触发逆地理编码并缓存
        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.9348,
                longitude = 116.4224,
                accuracy = 18f,
                address = "",
                timestamp = now,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
            ),
        )
        val fresh = repo.getFreshLocationForCapture(now)
        assertNotNull(fresh)
        assertEquals("示例市 · 示例小区", fresh?.address)
        assertEquals(1, geocodeCalls)

        // 20 秒后同位置附近再次定位应命中地址缓存，不重复请求逆地理
        now += 20_000L
        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.93485,
                longitude = 116.42245,
                accuracy = 15f,
                address = "",
                timestamp = now,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
            ),
        )
        assertEquals(1, geocodeCalls)

        // 精确真实点在较新缓存窗口内仍可用（室内暂无新点时不至于无地址）
        val warmTime = now + LocationRepository.MAX_LOCATION_AGE_MS + 1_000L
        assertNotNull(repo.getFreshLocationForCapture(warmTime))

        // 超过较新缓存窗口后，绝不使用过期缓存冒充当前位置
        val expiredTime = now + LocationInfo.WARM_START_MAX_AGE_MS + 1_000L
        assertNull(repo.getFreshLocationForCapture(expiredTime))
    }

    @Test
    fun locationRepository_whenGeocodingFails_keepsGpsForExifButReportsUnavailableState() = runBlocking {
        val now = 2_000_000L
        val alwaysFailGeocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ) = AddressResult.failure("无网络")
        }
        val repo = LocationRepository(
            locationProvider = null,
            geocodingProvider = alwaysFailGeocoder,
            prefs = null,
            clockMs = { now },
            externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.9042,
                longitude = 116.4074,
                accuracy = 12f,
                address = "",
                timestamp = now,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
                provider = "gps",
            ),
        )

        // 状态机必须如实报告 Unavailable，不伪装 Success
        assertTrue(repo.locationState.value is LocationState.Unavailable)
        // 但 EXIF 仍可获取有效 WGS-84 坐标
        val fresh = repo.getFreshLocationForCapture(now)
        assertNotNull(fresh)
        assertEquals(39.9042, fresh!!.latitude, 0.0001)
    }

    @Test
    fun locationRepository_discardsStaleOutOfOrderGeocodeResponse() = runBlocking {
        val now = 3_000_000L
        val firstGate = CompletableDeferred<Unit>()
        val secondDone = CompletableDeferred<Unit>()
        val slowThenFastGeocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ): AddressResult {
                return if (latitude < 35.0) {
                    firstGate.await()
                    AddressResult(
                        formattedAddress = "示例市 · 旧地点",
                        city = "示例市",
                        success = true,
                        source = AddressSource.BAIDU,
                    )
                } else {
                    val res = AddressResult(
                        formattedAddress = "北京市 · 新地点",
                        city = "北京市",
                        success = true,
                        source = AddressSource.BAIDU,
                    )
                    secondDone.complete(Unit)
                    res
                }
            }
        }

        val repo = LocationRepository(
            locationProvider = null,
            geocodingProvider = slowThenFastGeocoder,
            prefs = null,
            clockMs = { now },
            externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        // 第 1 个慢请求发出
        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.9348,
                longitude = 116.4224,
                accuracy = 20f,
                address = "",
                timestamp = now,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
                provider = "gps",
            ),
        )
        // 第 2 个更远的新坐标到达并快速完成
        repo.onRawLocationReceived(
            LocationInfo(
                latitude = 39.9042,
                longitude = 116.4074,
                accuracy = 10f,
                address = "",
                timestamp = now + 500L,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
                provider = "gps",
            ),
        )
        secondDone.await()
        // 放行旧请求，确保不会回写覆盖新位置
        firstGate.complete(Unit)
        delay(80L)

        val state = repo.locationState.value
        assertTrue(state is LocationState.Success)
        assertEquals("北京市 · 新地点", (state as LocationState.Success).location.address)
    }

    @Test
    fun ipFallbackProvider_acceptsDomesticAndOverseasRegionCity() {
        val provider = IpLocationFallbackProvider()
        assertEquals("广东省 · 深圳市", provider.buildRegionCity("广东省", "深圳市"))
        assertEquals("北京市", provider.buildRegionCity("北京市", "北京市"))
        // 海外与无中文地名的结果同样接受，保留原文
        assertEquals("California · San Jose", provider.buildRegionCity("California", "San Jose"))
        assertEquals("法国 · 巴黎", provider.buildRegionCity("法国", "巴黎"))
        assertEquals("Tokyo", provider.buildRegionCity("", "Tokyo"))
        assertNull(provider.buildRegionCity(" ", ""))
    }

    @Test
    fun chainedGeocodingProvider_skipsOnlineProvidersWhenOffline() = runBlocking {
        var onlineCalled = false
        val onlineProvider = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ): AddressResult {
                onlineCalled = true
                return AddressResult(
                    formattedAddress = "在线结果",
                    success = true,
                    source = AddressSource.BAIDU,
                )
            }
        }
        val jsonFile = File("src/main/assets/city_geo.json")
        val offlineProvider = OfflineCityGeoProvider(streamProvider = { jsonFile.inputStream() })
        val chain = ChainedGeocodingProvider(
            providers = listOf(onlineProvider, offlineProvider),
            isNetworkAvailable = { false },
        )

        val res = chain.reverseGeocode(39.9348, 116.4224, CoordinateSystem.WGS_84)
        assertFalse(onlineCalled)
        assertTrue(res.success)
        assertEquals(AddressSource.OFFLINE_CITY_GEO, res.source)
    }
}
