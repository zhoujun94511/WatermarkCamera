package com.workstamp.camera.location

import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.KeyCipher
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * 白盒链路 A：地址解析通道（百度 / Nominatim / IP 兜底）。
 * 用假 HTTP 驱动请求构造 → 状态码分支 → JSON 解析 → 地址格式化 → 配额熔断，并校验中英文语言参数。
 */
class GeocodingChainTest {

    private var mono = 0L
    private val requests = mutableListOf<Pair<String, Map<String, String>>>()

    private fun quota(qps: Int = 50) = BaiduQuota(
        qps = qps,
        encodedAkProvider = { KeyCipher.encode("fake-test-ak") },
        monoClockMs = { mono },
        wallClockMs = { 0L },
    )

    private fun fakeHttp(vararg responses: HttpResponse): HttpGet {
        val queue = ArrayDeque(responses.toList())
        return { url, headers ->
            requests += url to headers
            queue.removeFirstOrNull() ?: HttpResponse(500, null)
        }
    }

    private companion object {
        var epochMs = 0L
    }

    private val throwingHttp: HttpGet = { url, headers ->
        requests += url to headers
        throw IOException("network down")
    }

    @Before
    fun setUp() {
        // Nominatim 限流器为进程级静态状态：每个用例都从更晚的时刻开始，避免被前一个用例限流
        epochMs += 10_000_000L
        mono = epochMs
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.OFF
        ContentLanguage.current = ContentLanguage.ZH
    }

    @After
    fun tearDown() {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.OFF
        ContentLanguage.current = ContentLanguage.ZH
    }

    // ---------- 百度逆地理 ----------

    private val baiduOk = """
        {"status":0,"result":{
          "formatted_address":"北京市海淀区中关村大街1号",
          "addressComponent":{"province":"北京市","city":"北京市","district":"海淀区","street":"中关村大街","street_number":"1号","town":""},
          "pois":[{"name":"远处大厦","distance":"90"},{"name":"近处广场","distance":"20"},{"name":"超远","distance":"500"},{"name":"坏距离","distance":"x"}]
        }}
    """.trimIndent()

    @Test
    fun baidu_success_picksNearestPoiWithin100m_andSendsZhLanguage() = runBlocking {
        val p = BaiduGeocodingProvider(quota(), fakeHttp(HttpResponse(200, baiduOk)))
        val res = p.reverseGeocode(39.98, 116.31, CoordinateSystem.GCJ_02)
        assertTrue(res.success)
        assertEquals(AddressSource.BAIDU, res.source)
        assertEquals("北京市 · 近处广场", res.formattedAddress)
        val url = requests.single().first
        assertTrue(url, url.contains("coordtype=gcj02ll"))
        assertTrue(url, url.contains("language=zh-CN"))
        assertTrue(url, url.contains("location=39.980000,116.310000"))
    }

    @Test
    fun baidu_coordTypeFollowsCoordinateSystem_andEnglishLanguage() = runBlocking {
        ContentLanguage.current = ContentLanguage.EN
        val p = BaiduGeocodingProvider(quota(), fakeHttp(HttpResponse(200, baiduOk), HttpResponse(200, baiduOk)))
        p.reverseGeocode(39.98, 116.31, CoordinateSystem.WGS_84)
        mono += 1_000
        p.reverseGeocode(39.98, 116.31, CoordinateSystem.BD_09)
        assertTrue(requests[0].first.contains("coordtype=wgs84ll"))
        assertTrue(requests[1].first.contains("coordtype=bd09ll"))
        assertTrue(requests.all { it.first.contains("language=en") })
    }

    @Test
    fun baidu_overseasCoordinate_skipsWithoutRequest() = runBlocking {
        val q = quota()
        val res = BaiduGeocodingProvider(q, fakeHttp()).reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84)
        assertFalse(res.success)
        assertTrue(requests.isEmpty())
        assertEquals(0, q.requestCount)
    }

    @Test
    fun baidu_noAk_failsWithoutRequest() = runBlocking {
        BaiduFaultInjector.mode = BaiduFaultInjector.Mode.NO_AK
        val res = BaiduGeocodingProvider(quota(), fakeHttp()).reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84)
        assertFalse(res.success)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun baidu_quotaExhausted_failsWithoutRequest() = runBlocking {
        val q = quota(qps = 1)
        val p = BaiduGeocodingProvider(q, fakeHttp(HttpResponse(200, baiduOk)))
        assertTrue(p.reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84).success)
        // 同一时刻第二次：下一时间片在 1000ms 后，超过 acquire 默认最长等待 → 直接跳过
        mono -= 1
        val second = p.reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84)
        assertFalse(second.success)
        assertEquals(1, requests.size)
    }

    @Test
    fun baidu_httpErrorAndException_returnFailure() = runBlocking {
        val p1 = BaiduGeocodingProvider(quota(), fakeHttp(HttpResponse(503, "busy")))
        val r1 = p1.reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84)
        assertFalse(r1.success)
        assertTrue(r1.errorMessage.orEmpty().contains("503"))

        val r2 = BaiduGeocodingProvider(quota(), throwingHttp).reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84)
        assertFalse(r2.success)
        assertEquals("network down", r2.errorMessage)
    }

    @Test
    fun baidu_akInvalidStatus_tripsQuotaBreaker() = runBlocking {
        val q = quota()
        val p = BaiduGeocodingProvider(q, fakeHttp(HttpResponse(200, """{"status":5,"message":"AK有误"}""")))
        assertFalse(p.reverseGeocode(39.9, 116.4, CoordinateSystem.WGS_84).success)
        mono += 10_000
        assertFalse("AK 无效后本次运行不再放行", q.acquire())
    }

    @Test
    fun baiduParse_edgeCases() {
        val p = BaiduGeocodingProvider(quota(), fakeHttp())
        assertFalse(p.parseBaiduResponse("""{"status":0}""").success)
        assertFalse(p.parseBaiduResponse("not json").success)
        assertFalse("各字段都为空时视为无效地址", p.parseBaiduResponse("""{"status":0,"result":{}}""").success)
        val township = p.parseBaiduResponse(
            """{"status":0,"result":{"addressComponent":{"province":"浙江省","city":"杭州市","district":"西湖区","town":"转塘街道"}}}""",
        )
        assertEquals("杭州市 · 西湖区转塘街道", township.formattedAddress)
    }

    // ---------- Nominatim ----------

    private val nominatimOk = """
        {"display_name":"Big Ben, London","name":"Big Ben",
         "address":{"state":"England","city":"London","suburb":"Westminster","road":"Bridge St"}}
    """.trimIndent()

    @Test
    fun nominatim_success_buildsUrlAndHeadersPerLanguage() = runBlocking {
        ContentLanguage.current = ContentLanguage.EN
        val p = NominatimGeocodingProvider(fakeHttp(HttpResponse(200, nominatimOk)), { mono })
        val res = p.reverseGeocode(51.5007, -0.1246, CoordinateSystem.WGS_84)
        assertTrue(res.success)
        assertEquals(AddressSource.NOMINATIM, res.source)
        assertEquals("London · Big Ben", res.formattedAddress)
        val (url, headers) = requests.single()
        assertTrue(url, url.contains("lat=51.500700&lon=-0.124600"))
        assertTrue(url, url.endsWith("accept-language=en"))
        assertTrue(headers.getValue("Accept-Language").startsWith("en"))
        assertTrue(headers.getValue("User-Agent").contains("WatermarkCamera"))
    }

    @Test
    fun nominatim_rateLimit_secondCallWithin1100msRejected() = runBlocking {
        val p = NominatimGeocodingProvider(fakeHttp(HttpResponse(200, nominatimOk), HttpResponse(200, nominatimOk)), { mono })
        assertTrue(p.reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84).success)
        mono += 1_099
        val limited = p.reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84)
        assertFalse(limited.success)
        assertEquals(1, requests.size)
        mono += 1
        assertTrue(p.reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84).success)
        assertEquals(2, requests.size)
    }

    @Test
    fun nominatim_zhLanguage_gcjInputConvertedToWgs() = runBlocking {
        val p = NominatimGeocodingProvider(fakeHttp(HttpResponse(200, nominatimOk)), { mono })
        p.reverseGeocode(39.9087, 116.3975, CoordinateSystem.GCJ_02)
        val url = requests.single().first
        assertTrue(url, url.contains("accept-language=zh-CN"))
        assertFalse("GCJ-02 须先纠偏为 WGS-84 再请求", url.contains("lat=39.908700"))
    }

    @Test
    fun nominatim_httpErrorAndException() = runBlocking {
        val r1 = NominatimGeocodingProvider(fakeHttp(HttpResponse(429, null)), { mono })
            .reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84)
        assertTrue(r1.errorMessage.orEmpty().contains("429"))
        mono += 5_000
        val r2 = NominatimGeocodingProvider(throwingHttp, { mono }).reverseGeocode(51.5, -0.12, CoordinateSystem.WGS_84)
        assertFalse(r2.success)
    }

    @Test
    fun nominatimParse_fieldFallbacks() {
        val p = NominatimGeocodingProvider(fakeHttp(), { 0L })
        assertFalse(p.parseResponse("{}").success)
        assertFalse(p.parseResponse("broken").success)
        assertFalse(p.parseResponse("""{"address":{}}""").success)
        val town = p.parseResponse("""{"address":{"province":"Bavaria","town":"Füssen","district":"Ost","amenity":"Schloss"}}""")
        assertEquals("Füssen · Schloss", town.formattedAddress)
        val county = p.parseResponse("""{"address":{"county":"Kent","road":"High St","house_number":"5","city_district":"Old"}}""")
        assertEquals("Kent · OldHigh St5", county.formattedAddress)
    }

    // ---------- IP 兜底 ----------

    @Test
    fun ip_baiduSuccess_convertsBd09AndUsesCityDistrict() = runBlocking {
        val body = """{"status":0,"content":{"point":{"x":"116.404","y":"39.915"},"address_detail":{"province":"北京市","city":"北京市","district":"东城区"}}}"""
        val p = IpLocationFallbackProvider(quota(), fakeHttp(HttpResponse(200, body)))
        val loc = p.fetchIpLocation(nowMs = 42L)!!
        assertEquals("北京市 · 东城区", loc.address)
        assertEquals(IpLocationFallbackProvider.PROVIDER_NAME, loc.provider)
        assertEquals(AddressSource.IP_FALLBACK, loc.addressSource)
        assertEquals(CoordinateSystem.WGS_84, loc.coordinateSystem)
        assertEquals(42L, loc.timestamp)
        assertTrue("BD-09 已转 WGS-84", loc.longitude < 116.404)
        assertEquals(1, requests.size)
        assertTrue(requests.single().first.startsWith("https://api.map.baidu.com/location/ip"))
    }

    @Test
    fun ip_baiduFails_fallsBackToIpWhoIs_withLanguage() = runBlocking {
        ContentLanguage.current = ContentLanguage.EN
        val who = """{"success":true,"latitude":35.68,"longitude":139.69,"country":"Japan","country_code":"JP","region":"Tokyo","city":"Shinjuku"}"""
        val p = IpLocationFallbackProvider(quota(), fakeHttp(HttpResponse(200, """{"status":2}"""), HttpResponse(200, who)))
        val loc = p.fetchIpLocation()!!
        assertEquals("Japan · Shinjuku", loc.address)
        assertEquals("https://ipwho.is/?lang=en", requests[1].first)
    }

    @Test
    fun ip_noQuota_goesStraightToIpWhoIs_zh() = runBlocking {
        val who = """{"success":true,"latitude":30.27,"longitude":120.15,"country_code":"CN","region":"浙江","city":"杭州"}"""
        val p = IpLocationFallbackProvider(null, fakeHttp(HttpResponse(200, who)))
        assertEquals("浙江 · 杭州", p.fetchIpLocation()!!.address)
        assertEquals("https://ipwho.is/?lang=zh-CN", requests.single().first)
    }

    @Test
    fun ip_allChannelsFail_returnsNull() = runBlocking {
        val p = IpLocationFallbackProvider(quota(), throwingHttp)
        assertNull(p.fetchIpLocation())
        assertEquals(2, requests.size)
        requests.clear()
        val p2 = IpLocationFallbackProvider(null, fakeHttp(HttpResponse(404, "x")))
        assertNull(p2.fetchIpLocation())
    }

    @Test
    fun ipParse_branches() {
        val p = IpLocationFallbackProvider(null, fakeHttp())
        assertNull(p.parseIpWhoIsJson(JSONObject("""{"success":false}"""), 0))
        assertNull(p.parseIpWhoIsJson(JSONObject("""{"success":true,"latitude":0,"longitude":0,"city":"X"}"""), 0))
        assertNull(p.parseIpWhoIsJson(JSONObject("""{"success":true,"latitude":1}"""), 0))
        assertNull(p.parseIpWhoIsJson(JSONObject("""{"success":true,"latitude":1,"longitude":2}"""), 0))
        val regionOnly = p.parseIpWhoIsJson(JSONObject("""{"success":true,"latitude":1,"longitude":2,"country":"France","country_code":"FR","region":"Île-de-France"}"""), 0)
        assertEquals("France · Île-de-France", regionOnly!!.address)

        assertNull(p.parseBaiduIpJson(JSONObject("""{"status":0}"""), 0))
        assertNull(p.parseBaiduIpJson(JSONObject("""{"status":0,"content":{}}"""), 0))
        assertNull(p.parseBaiduIpJson(JSONObject("""{"status":0,"content":{"point":{"x":"a","y":"1"}}}"""), 0))
        assertNull("无地名不产出", p.parseBaiduIpJson(JSONObject("""{"status":0,"content":{"point":{"x":"116","y":"39"}}}"""), 0))
        assertNull(p.buildBaiduIpLocation(0.0, 0.0, "北京市", "北京市", "", 0))
        assertEquals("广东省 · 深圳市", p.buildBaiduIpLocation(22.5, 114.0, "广东省", "深圳市", "", 0)!!.address)

        assertEquals("上海市", p.buildRegionCity("上海市", "上海市"))
        assertEquals("上海市", p.buildRegionCity(" ", "上海市"))
        assertEquals("江苏省", p.buildRegionCity("江苏省", ""))
        assertNull(p.buildRegionCity("", " "))
    }

    @Test
    fun ip_baiduDailyQuotaStatus_blocksLaterBaiduCalls() = runBlocking {
        val q = quota()
        val who = """{"success":true,"latitude":30.27,"longitude":120.15,"country_code":"CN","region":"浙江","city":"杭州"}"""
        val p = IpLocationFallbackProvider(q, fakeHttp(HttpResponse(200, """{"status":302,"message":"天配额超限"}"""), HttpResponse(200, who), HttpResponse(200, who)))
        assertEquals("浙江 · 杭州", p.fetchIpLocation()!!.address)
        mono += 5_000
        assertEquals("浙江 · 杭州", p.fetchIpLocation()!!.address)
        assertEquals("熔断后第二次直接走 ipwho.is", 3, requests.size)
        assertTrue(requests[2].first.startsWith("https://ipwho.is"))
    }
}
