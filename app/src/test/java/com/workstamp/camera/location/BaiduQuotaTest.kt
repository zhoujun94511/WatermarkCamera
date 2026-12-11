package com.workstamp.camera.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import com.workstamp.camera.utils.CoordinateConverter
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

class BaiduQuotaTest {

    private var mono = 1_000_000L

    private fun quota(qps: Int = 2, wallMs: Long = 0L) =
        BaiduQuota(qps, encodedAkProvider = { "" }, monoClockMs = { mono }, wallClockMs = { wallMs })

    @Test
    fun spacesRequestsToConfiguredQps() {
        val q = quota(qps = 2)
        assertEquals(0L, q.reserve(1_000L))
        assertEquals(500L, q.reserve(1_000L))
        assertEquals(1_000L, q.reserve(1_000L))
        assertNull(q.reserve(1_000L))

        mono += 1_500L
        assertEquals(0L, q.reserve(1_000L))
    }

    @Test
    fun concurrencyExceededPausesBriefly() {
        val q = quota()
        q.onStatus(BaiduQuota.STATUS_CONCURRENCY_EXCEEDED, "当前并发量已经超过约定并发配额")
        assertNull(q.reserve(10_000L))
        mono += BaiduQuota.CONCURRENCY_BLOCK_MS
        assertNotNull(q.reserve(10_000L))
    }

    @Test
    fun dailyQuotaExceededBlocksUntilBeijingMidnight() {
        val wall = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            set(2026, Calendar.DECEMBER, 10, 23, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val q = quota(wallMs = wall)
        q.onStatus(BaiduQuota.STATUS_DAILY_QUOTA_EXCEEDED, "天配额超限")
        mono += 3_600_000L - 1
        assertNull(q.reserve(10_000L))
        mono += 1
        assertNotNull(q.reserve(10_000L))
    }

    @Test
    fun invalidAkDisablesForProcessButOtherErrorsDoNot() {
        val q = quota()
        q.onStatus(1, "服务器内部错误")
        assertNotNull(q.reserve(10_000L))

        q.onStatus(240, "APP 服务被禁用")
        mono += 365L * 24 * 3_600_000L
        assertNull(q.reserve(10_000L))
    }

    @Test
    fun baiduIpLocationConvertsToWgs84AndPrefersDistrict() {
        val provider = IpLocationFallbackProvider(baiduQuota = quota())
        val info = provider.buildBaiduIpLocation(30.0, 120.0, "示例省", "示例市", "示例区", 42L)!!
        assertEquals("示例市 · 示例区", info.address)
        assertEquals("示例区", info.district)
        assertEquals(IpLocationFallbackProvider.PROVIDER_NAME, info.provider)
        val expected = CoordinateConverter.bd09ToWgs84(30.0, 120.0)
        assertEquals(expected.latitude, info.latitude, 1e-9)
        assertEquals(expected.longitude, info.longitude, 1e-9)
        assertTrue(abs(info.latitude - 30.0) > 1e-3)

        assertEquals("示例省 · 示例市", provider.buildBaiduIpLocation(30.0, 120.0, "示例省", "示例市", "", 0L)!!.address)
        assertNull(provider.buildBaiduIpLocation(0.0, 0.0, "示例省", "示例市", "示例区", 0L))
        assertEquals("Singapore", provider.buildBaiduIpLocation(1.35, 103.8, "Singapore", "Singapore", "", 0L)!!.address)
    }
}
