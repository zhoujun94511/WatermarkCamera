package com.workstamp.camera.location

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 白盒链路 B：应用语言切换 → 定位仓库地址缓存。
 * 覆盖：缓存条目带语言标记、跨语言不复用、onContentLanguageChanged 清空当前点并回到 Idle、
 * 持久化缓存写入/恢复语言字段、旧版本无语言字段的缓存按中文处理。
 */
class LocationLanguageSwitchTest {

    private var now = 5_000_000L
    private val geocodeLangs = mutableListOf<ContentLanguage>()

    private val geocoder = object : GeocodingProvider {
        override suspend fun reverseGeocode(
            latitude: Double,
            longitude: Double,
            coordinateSystem: CoordinateSystem,
        ): AddressResult {
            val lang = ContentLanguage.current
            geocodeLangs += lang
            val text = if (lang == ContentLanguage.EN) "Beijing · Sample Plaza" else "北京市 · 示例广场"
            return AddressResult(formattedAddress = text, city = text.substringBefore(" ·"), success = true, source = AddressSource.BAIDU)
        }
    }

    private fun repo(prefs: InMemoryPrefs? = null) = LocationRepository(
        locationProvider = null,
        geocodingProvider = geocoder,
        prefs = prefs,
        clockMs = { now },
        externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    private fun fix(lat: Double = 39.9348, lng: Double = 116.4224) = LocationInfo(
        latitude = lat,
        longitude = lng,
        accuracy = 15f,
        address = "",
        timestamp = now,
        coordinateSystem = CoordinateSystem.WGS_84,
        isValid = true,
        provider = "gps",
    )

    @Before
    fun setUp() {
        ContentLanguage.current = ContentLanguage.ZH
    }

    @After
    fun tearDown() {
        ContentLanguage.current = ContentLanguage.ZH
    }

    @Test
    fun sameLanguage_reusesCache_otherLanguage_reGeocodes() {
        val r = repo()
        r.onRawLocationReceived(fix())
        assertEquals("北京市 · 示例广场", r.getFreshLocationForCapture(now)?.address)

        now += 5_000
        r.onRawLocationReceived(fix())
        assertEquals("同语言命中缓存", listOf(ContentLanguage.ZH), geocodeLangs)

        ContentLanguage.current = ContentLanguage.EN
        now += 5_000
        r.onRawLocationReceived(fix())
        assertEquals("切到英文后中文缓存不可复用", listOf(ContentLanguage.ZH, ContentLanguage.EN), geocodeLangs)
        assertEquals("Beijing · Sample Plaza", r.getFreshLocationForCapture(now)?.address)

        ContentLanguage.current = ContentLanguage.ZH
        now += 5_000
        r.onRawLocationReceived(fix())
        assertEquals("切回中文复用中文条目", 2, geocodeLangs.size)
        assertEquals("北京市 · 示例广场", r.getFreshLocationForCapture(now)?.address)
    }

    @Test
    fun onContentLanguageChanged_whenNotLocating_clearsPointAndGoesIdle() {
        val r = repo()
        r.onRawLocationReceived(fix())
        assertTrue(r.locationState.value is LocationState.Success)

        ContentLanguage.current = ContentLanguage.EN
        r.onContentLanguageChanged()
        assertEquals(LocationState.Idle, r.locationState.value)
        assertNull("旧语言地址不能再用于拍照", r.getFreshLocationForCapture(now))

        // 同语言下缓存也已清空：再次到点必须重新解析
        ContentLanguage.current = ContentLanguage.ZH
        r.onContentLanguageChanged()
        now += 1_000
        r.onRawLocationReceived(fix())
        assertEquals(2, geocodeLangs.size)
    }

    @Test
    fun onContentLanguageChanged_resetsFailureBackoff() {
        var fail = true
        val flaky = object : GeocodingProvider {
            override suspend fun reverseGeocode(latitude: Double, longitude: Double, coordinateSystem: CoordinateSystem): AddressResult {
                geocodeLangs += ContentLanguage.current
                return if (fail) AddressResult.failure("down") else AddressResult(formattedAddress = "London · Tower", success = true, source = AddressSource.NOMINATIM)
            }
        }
        val r = LocationRepository(null, flaky, null, { now }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        r.onRawLocationReceived(fix())
        assertTrue(r.locationState.value is LocationState.Unavailable)
        now += 1_000
        r.onRawLocationReceived(fix())
        assertEquals("失败退避期内不重试", 1, geocodeLangs.size)

        fail = false
        ContentLanguage.current = ContentLanguage.EN
        r.onContentLanguageChanged()
        now += 1_000
        r.onRawLocationReceived(fix())
        assertEquals("语言切换后跳过退避立即重试", 2, geocodeLangs.size)
        assertEquals("London · Tower", r.getFreshLocationForCapture(now)?.address)
    }

    @Test
    fun persistedCache_recordsLanguage_andRestoresPerLanguage() {
        val prefs = InMemoryPrefs()
        ContentLanguage.current = ContentLanguage.EN
        repo(prefs).onRawLocationReceived(fix())
        assertEquals("EN", prefs.data["lang"])
        assertEquals("Beijing · Sample Plaza", prefs.data["address"])

        // 冷启动（英文）：恢复的英文缓存直接复用
        now += 60_000
        val restartedEn = repo(prefs)
        restartedEn.onRawLocationReceived(fix())
        assertEquals(1, geocodeLangs.size)
        assertEquals("Beijing · Sample Plaza", restartedEn.getFreshLocationForCapture(now)?.address)

        // 冷启动（中文）：英文缓存不复用
        ContentLanguage.current = ContentLanguage.ZH
        val restartedZh = repo(prefs)
        restartedZh.onRawLocationReceived(fix())
        assertEquals(2, geocodeLangs.size)
        assertEquals("ZH", prefs.data["lang"])
    }

    @Test
    fun legacyCacheWithoutLanguage_isTreatedAsChinese() {
        val prefs = InMemoryPrefs()
        prefs.edit()
            .putLong("lat", java.lang.Double.doubleToRawLongBits(39.9348))
            .putLong("lng", java.lang.Double.doubleToRawLongBits(116.4224))
            .putString("address", "北京市 · 老缓存")
            .putString("source", "NOT_A_SOURCE")
            .putFloat("accuracy", 15f)
            .putLong("saved_at", now - 60_000)
            .apply()

        ContentLanguage.current = ContentLanguage.EN
        repo(prefs).onRawLocationReceived(fix())
        assertEquals("英文下不复用旧中文缓存", 1, geocodeLangs.size)

        ContentLanguage.current = ContentLanguage.ZH
        // 上一步英文解析已覆盖持久化缓存，这里还原为旧版本格式
        prefs.data["address"] = "北京市 · 老缓存"
        prefs.data["source"] = "NOT_A_SOURCE"
        prefs.data.remove("lang")
        val zh = repo(prefs)
        zh.onRawLocationReceived(fix())
        assertEquals("中文下复用旧缓存", 1, geocodeLangs.size)
        val loc = zh.getFreshLocationForCapture(now)!!
        assertEquals("北京市 · 老缓存", loc.address)
        assertEquals("非法来源回退为 NONE", AddressSource.NONE, loc.addressSource)
    }

    @Test
    fun expiredPersistedCache_isIgnored() {
        val prefs = InMemoryPrefs()
        repo(prefs).onRawLocationReceived(fix())
        now += LocationRepository.ADDRESS_CACHE_TTL_MS + 1
        repo(prefs).onRawLocationReceived(fix())
        assertEquals(2, geocodeLangs.size)
    }
}
