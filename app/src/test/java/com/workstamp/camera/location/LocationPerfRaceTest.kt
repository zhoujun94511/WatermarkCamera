package com.workstamp.camera.location

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LocationPerfRaceTest {

    private fun fix(lat: Double, lng: Double, ts: Long, acc: Float = 10f) = LocationInfo(
        latitude = lat,
        longitude = lng,
        accuracy = acc,
        address = "",
        timestamp = ts,
        coordinateSystem = CoordinateSystem.WGS_84,
        isValid = true,
        provider = "gps",
    )

    private fun repoWith(geocoder: GeocodingProvider, clock: () -> Long) = LocationRepository(
        locationProvider = null,
        geocodingProvider = geocoder,
        prefs = null,
        clockMs = clock,
        externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    @Test
    fun lowPower_entryRequiresAccurateHardwareFix() {
        assertTrue(LocationRepository.qualifiesForLowPower(fix(30.0, 120.0, 0L, acc = 100f)))
        assertFalse(LocationRepository.qualifiesForLowPower(fix(30.0, 120.0, 0L, acc = 800f)))
        val ip = fix(30.0, 120.0, 0L, acc = 50f).copy(provider = IpLocationFallbackProvider.PROVIDER_NAME)
        assertFalse(LocationRepository.qualifiesForLowPower(ip))
        // 冷启动借用的旧缓存点不允许降级，必须继续高精度搜新点
        val now = 10_000_000L
        assertFalse(LocationRepository.qualifiesForLowPower(fix(30.0, 120.0, now - 300_000L, acc = 50f), now))
    }

    @Test
    fun warmStart_recentCachedRealFixIsUsableButIpAndOldFixesAreNot() {
        val now = 10_000_000L
        assertTrue(fix(30.0, 120.0, now - 300_000L, acc = 129f).isUsableAt(now))
        assertFalse(fix(30.0, 120.0, now - 300_000L, acc = 800f).isUsableAt(now))
        assertFalse(fix(30.0, 120.0, now - 700_000L, acc = 20f).isUsableAt(now))
        // IP 兜底点是城市级，30 分钟内都可沿用，超过即失效
        val ip = fix(30.0, 120.0, now, acc = 1200f).copy(provider = IpLocationFallbackProvider.PROVIDER_NAME)
        assertTrue(ip.isUsableAt(now + 20 * 60_000L))
        assertFalse(ip.isUsableAt(now + LocationInfo.IP_FALLBACK_MAX_AGE_MS + 1_000L))
    }

    @Test
    fun warmStart_cachedFixFillsGapButNeverOverridesNewerFix() = runBlocking {
        var now = 10_000_000L
        val geocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem) =
                AddressResult(success = true, formattedAddress = "addr-$latitude", source = AddressSource.ANDROID_GEOCODER)
        }
        val repo = repoWith(geocoder) { now }

        repo.onRawLocationReceived(fix(30.0, 120.0, now - 300_000L, acc = 129f))
        assertEquals(30.0, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)

        now += 1_000L
        repo.onRawLocationReceived(fix(30.1, 120.0, now))
        repo.onRawLocationReceived(fix(30.2, 120.0, now - 400_000L, acc = 50f))
        assertEquals(30.1, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)
    }

    @Test
    fun addressCache_jitterWithinFixAccuracyDoesNotRequestAgain() = runBlocking {
        var now = 10_000_000L
        var calls = 0
        val geocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem): AddressResult {
                calls++
                return AddressResult(success = true, formattedAddress = "addr-$calls", source = AddressSource.BAIDU)
            }
        }
        val repo = repoWith(geocoder) { now }
        val metersLat = 1.0 / 111_000.0

        // 冷启动缓存点先解析一次
        repo.onRawLocationReceived(fix(30.0, 120.0, now - 300_000L, acc = 100f))
        assertEquals(1, calls)

        // 新点与缓存点相距 80m，但二者误差都在 ~90m 以上：同一地点，不再请求
        now += 1_500L
        repo.onRawLocationReceived(fix(30.0 + 80 * metersLat, 120.0, now, acc = 88f))
        assertEquals(1, calls)

        // 20 分钟后原地重新定位仍复用缓存
        now += 20 * 60_000L
        repo.onRawLocationReceived(fix(30.0 + 10 * metersLat, 120.0, now, acc = 90f))
        assertEquals(1, calls)

        // 精确点与缓存点相距 80m（超过 50m 下限）：真的换了位置，重新解析
        now += 1_000L
        repo.onRawLocationReceived(fix(30.0 - 80 * metersLat, 120.0, now, acc = 8f))
        assertEquals(2, calls)

        // 缓存过期后原地也会刷新一次
        now += LocationRepository.ADDRESS_CACHE_TTL_MS + 1_000L
        repo.onRawLocationReceived(fix(30.0 - 80 * metersLat, 120.0, now, acc = 8f))
        assertEquals(3, calls)
    }

    @Test
    fun addressReuseDistance_isClampedBetweenFloorAndCeiling() {
        assertEquals(50.0, LocationRepository.addressReuseDistanceMeters(5f, 10f), 0.0)
        assertEquals(88.0, LocationRepository.addressReuseDistanceMeters(100f, 88f), 0.0)
        assertEquals(150.0, LocationRepository.addressReuseDistanceMeters(1200f, 900f), 0.0)
    }

    @Test
    fun satelliteGradeFusedFix_isNotOverriddenByCoarseNetworkFix() = runBlocking {
        var now = 10_000_000L
        val geocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem) =
                AddressResult(success = true, formattedAddress = "addr-$latitude", source = AddressSource.ANDROID_GEOCODER)
        }
        val repo = repoWith(geocoder) { now }

        repo.onRawLocationReceived(fix(30.0, 120.0, now, acc = 6f).copy(provider = "fused"))
        now += 2_000L
        repo.onRawLocationReceived(fix(30.05, 120.0, now, acc = 800f).copy(provider = "network"))
        assertEquals(30.0, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)

        repo.onRawLocationReceived(fix(30.001, 120.0, now, acc = 18f).copy(provider = "fused"))
        assertEquals(30.001, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)

        // 卫星级保护窗口过后，1 分钟内精度差 200m 以上的点仍被忽略
        now += LocationRepository.GPS_PRIORITY_WINDOW_MS
        repo.onRawLocationReceived(fix(30.05, 120.0, now, acc = 800f).copy(provider = "network"))
        assertEquals(30.001, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)

        // 当前点已明显变旧（1 分钟以上没有更好的点）时接受网络点
        now += LocationRepository.SIGNIFICANTLY_NEWER_MS
        repo.onRawLocationReceived(fix(30.05, 120.0, now, acc = 800f).copy(provider = "network"))
        assertEquals(30.05, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)
    }

    @Test
    fun olderFixArrivingLate_neverReplacesNewerFix() = runBlocking {
        val now = 10_000_000L
        val geocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem) =
                AddressResult(success = true, formattedAddress = "addr-$latitude", source = AddressSource.BAIDU)
        }
        val repo = repoWith(geocoder) { now }
        repo.onRawLocationReceived(fix(30.0, 120.0, now - 30_000L, acc = 8f))
        // 谷歌缓存位置异步晚到：仍在 3 分钟新鲜期内，但比当前点更旧且更差
        repo.onRawLocationReceived(fix(30.01, 120.0, now - 90_000L, acc = 600f).copy(provider = "fused"))
        assertEquals(30.0, repo.getFreshLocationForCapture(now)!!.latitude, 0.0)
    }

    @Test
    fun approximateLocationOnlyFix_isUsableButIpIsReplacedByAnyRealFix() {
        val now = 10_000_000L
        assertTrue(fix(30.0, 120.0, now, acc = 2000f).isUsableAt(now))
        val ip = fix(30.0, 120.0, now, acc = 1200f).copy(provider = IpLocationFallbackProvider.PROVIDER_NAME)
        assertNull(LocationRepository.worseThanCurrentReason(fix(30.0, 120.0, now, acc = 2000f), ip, now))
    }

    @Test
    fun lowPower_staleFixWellBeforeCaptureAgeLimitTriggersHighAccuracy() {
        val now = 10_000_000L
        assertTrue(LocationRepository.isLowPowerFixStale(null, now))
        assertFalse(LocationRepository.isLowPowerFixStale(fix(30.0, 120.0, now - 30_000L), now))
        assertTrue(LocationRepository.isLowPowerFixStale(fix(30.0, 120.0, now - 91_000L), now))
        assertTrue(LocationRepository.LOW_POWER_STALE_MS < LocationRepository.MAX_LOCATION_AGE_MS)
    }

    @Test
    fun geocodeFailure_backsOffNearbyRetriesUntilWindowExpiresOrUserRefreshes() {
        var now = 5_000_000L
        var calls = 0
        val failing = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ): AddressResult {
                calls++
                return AddressResult.failure("限流")
            }
        }
        val repo = repoWith(failing) { now }

        repo.onRawLocationReceived(fix(39.9042, 116.4074, now))
        assertEquals(1, calls)
        assertTrue(repo.locationState.value is LocationState.Unavailable)

        // 退避窗口内、50 米范围内的新点不再重复发起整条逆地理链，但坐标仍刷新供 EXIF 使用
        now += 3_000L
        repo.onRawLocationReceived(fix(39.90425, 116.40745, now))
        assertEquals(1, calls)
        assertEquals(now, repo.getFreshLocationForCapture(now)?.timestamp)

        // 远离失败位置（>50 米）立即重试
        now += 1_000L
        repo.onRawLocationReceived(fix(39.9100, 116.4074, now))
        assertEquals(2, calls)

        // 退避窗口过期后同位置可再次尝试
        now += LocationRepository.GEOCODE_FAILURE_BACKOFF_MS + 1_000L
        repo.onRawLocationReceived(fix(39.9100, 116.4074, now))
        assertEquals(3, calls)

        // 用户主动刷新跳过退避
        now += 1_000L
        repo.refreshLocation()
        repo.onRawLocationReceived(fix(39.9100, 116.4074, now))
        assertEquals(4, calls)
    }

    @Test
    fun successState_notReEmittedForSubFiveMeterJitterButLatestFixStaysFresh() {
        var now = 6_000_000L
        val geocoder = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ) = AddressResult(
                formattedAddress = "北京市 · 东城区",
                city = "北京市",
                success = true,
                source = AddressSource.BAIDU,
            )
        }
        val repo = repoWith(geocoder) { now }

        repo.onRawLocationReceived(fix(39.9042, 116.4074, now))
        val first = repo.locationState.value
        assertTrue(first is LocationState.Success)

        // 约 2 米抖动：命中地址缓存，地址未变 → 不重新发射状态
        now += 3_000L
        repo.onRawLocationReceived(fix(39.90422, 116.4074, now))
        assertSame(first, repo.locationState.value)
        assertEquals(now, repo.getFreshLocationForCapture(now)?.timestamp)

        // 约 20 米位移：仍在缓存半径内但超过 5 米 → 发射新状态
        now += 3_000L
        repo.onRawLocationReceived(fix(39.90438, 116.4074, now))
        assertNotSame(first, repo.locationState.value)
    }

    private class BlockingConnection : HttpURLConnection(URL("http://localhost/")) {
        val disconnected = CountDownLatch(1)

        override fun getResponseCode(): Int {
            disconnected.await(10, TimeUnit.SECONDS)
            throw IOException("connection aborted")
        }

        override fun disconnect() {
            disconnected.countDown()
        }

        override fun usingProxy(): Boolean = false

        override fun connect() = Unit
    }

    private class OkConnection(private val body: String) : HttpURLConnection(URL("http://localhost/")) {
        override fun getResponseCode(): Int = HTTP_OK
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }

    @Test
    fun cancellableHttp_timeoutDisconnectsBlockingReadAndReturnsPromptly() = runBlocking {
        val conn = BlockingConnection()
        val startNs = System.nanoTime()
        val result = withTimeoutOrNull(200L) {
            CancellableHttp.get("http://localhost/", connectionFactory = { conn })
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertNull(result)
        assertTrue("Timeout should return promptly, took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertTrue("Blocking connection must be disconnected", conn.disconnected.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun cancellableHttp_returnsBodyOnSuccess() = runBlocking {
        val resp = CancellableHttp.get("http://localhost/", connectionFactory = { OkConnection("{\"ok\":true}") })
        assertTrue(resp.isOk)
        assertEquals("{\"ok\":true}", resp.body)
    }

    @Test
    fun offlineStreamingParser_handlesNumericValuesEscapesAndBadEntries() = runBlocking {
        val json = """
            [
              {"area": "东城区", "city": "市辖区", "lat": 39.93482, "lng": "116.42240", "province": "北京市"},
              {"area": "坏\"数据", "lat": "abc", "lng": "116.0", "province": "无效"},
              {"area": "", "city": "广州市", "lat": "23.1291", "lng": "113.2644", "province": "广东省"}
            ]
        """.trimIndent()
        val provider = OfflineCityGeoProvider(streamProvider = { ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)) })
        provider.prewarm()

        val beijing = provider.reverseGeocode(39.9348, 116.4224, CoordinateSystem.WGS_84)
        assertTrue(beijing.success)
        assertTrue("Actual: ${beijing.formattedAddress}", beijing.formattedAddress.contains("北京"))

        val guangzhou = provider.reverseGeocode(23.13, 113.26, CoordinateSystem.WGS_84)
        assertTrue(guangzhou.success)
        assertTrue("Actual: ${guangzhou.formattedAddress}", guangzhou.formattedAddress.contains("广州"))

        assertFalse(provider.reverseGeocode(10.0, 160.0, CoordinateSystem.WGS_84).success)
    }

    @Test
    fun chainedProvider_prewarmForwardsToAllProviders() = runBlocking {
        var warmed = 0
        val p = object : GeocodingProvider {
            override suspend fun reverseGeocode(
                latitude: Double,
                longitude: Double,
                coordinateSystem: CoordinateSystem,
            ) = AddressResult.failure("n/a")

            override suspend fun prewarm() {
                warmed++
            }
        }
        ChainedGeocodingProvider(listOf(p, p)).prewarm()
        assertEquals(2, warmed)
        assertNotNull(p)
    }
}
