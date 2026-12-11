package com.workstamp.camera.location

import com.workstamp.camera.BuildConfig
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.KeyCipher
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.TimeZone

/**
 * 百度开放平台调用配额控制：逆地理与 IP 定位共用同一 AK，合计请求速率不超过 [qps]。
 * 并按百度返回的状态码自动熔断：并发超限短暂停用、日配额用尽停到北京时间次日零点、AK 无效则本次运行不再请求。
 * 名额不足或已熔断时调用方应直接跳过百度通道，交给后续降级通道，绝不阻塞定位链路。
 */
class BaiduQuota(
    qps: Int,
    private val encodedAkProvider: () -> String = { BuildConfig.BAIDU_AK_ENC },
    private val monoClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val intervalMs = 1_000L / qps.coerceAtLeast(1)
    private var nextSlotMs = Long.MIN_VALUE
    private var blockedUntilMs = Long.MIN_VALUE

    /** 本次运行已放行的百度请求次数（逆地理 + IP 定位），用于日志核对用量。 */
    @Volatile
    var requestCount: Int = 0
        private set

    private val decodedAk: String by lazy { KeyCipher.decode(encodedAkProvider()).trim() }

    val ak: String get() = if (BaiduFaultInjector.isNoAk) "" else decodedAk

    /**
     * 申请一次调用名额，必要时挂起等待到下一个时间片。
     * @return 成功取得名额返回 true；已熔断或需等待超过 [maxWaitMs] 返回 false。
     */
    suspend fun acquire(maxWaitMs: Long = DEFAULT_MAX_WAIT_MS): Boolean {
        val waitMs = reserve(maxWaitMs) ?: return false
        if (waitMs > 0) delay(waitMs)
        return true
    }

    @Synchronized
    internal fun reserve(maxWaitMs: Long): Long? {
        val now = monoClockMs()
        if (now < blockedUntilMs) return null
        val slot = maxOf(now, nextSlotMs)
        val waitMs = slot - now
        if (waitMs > maxWaitMs) return null
        nextSlotMs = slot + intervalMs
        requestCount++
        return waitMs
    }

    /** 根据百度接口返回的 status 更新熔断状态。 */
    @Synchronized
    fun onStatus(status: Int, message: String) {
        val blockMs = when (status) {
            0 -> return
            STATUS_CONCURRENCY_EXCEEDED, STATUS_TOTAL_CONCURRENCY_EXCEEDED -> CONCURRENCY_BLOCK_MS
            STATUS_QUOTA_CHECK_FAILED, STATUS_DAILY_QUOTA_EXCEEDED -> msUntilBeijingMidnight()
            STATUS_PERMANENT_QUOTA_EXCEEDED, STATUS_PERMISSION_DENIED, STATUS_AK_INVALID -> Long.MAX_VALUE / 2
            in 101..299 -> Long.MAX_VALUE / 2
            else -> return
        }
        // 并发请求先后返回时，较短的熔断（401）不能覆盖已生效的较长熔断（302 日配额）
        blockedUntilMs = maxOf(blockedUntilMs, monoClockMs() + blockMs)
        when {
            blockMs >= Long.MAX_VALUE / 4 ->
                AppLogger.e(TAG, "百度AK不可用（状态码$status：$message），本次运行停用百度服务，改用系统定位与地址解析")
            blockMs == CONCURRENCY_BLOCK_MS ->
                AppLogger.w(TAG, "百度并发超限（状态码$status），暂停${CONCURRENCY_BLOCK_MS}ms")
            else ->
                AppLogger.w(TAG, "百度今日配额已用完（状态码$status：$message），停用至北京时间次日零点")
        }
    }

    private fun msUntilBeijingMidnight(): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            timeInMillis = wallClockMs()
            add(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return (cal.timeInMillis - wallClockMs()).coerceAtLeast(CONCURRENCY_BLOCK_MS)
    }

    companion object {
        private const val TAG = "BaiduQuota"
        const val DEFAULT_MAX_WAIT_MS = 1_000L
        const val CONCURRENCY_BLOCK_MS = 1_000L

        const val STATUS_PERMISSION_DENIED = 3
        const val STATUS_QUOTA_CHECK_FAILED = 4
        const val STATUS_AK_INVALID = 5
        const val STATUS_PERMANENT_QUOTA_EXCEEDED = 301
        const val STATUS_DAILY_QUOTA_EXCEEDED = 302
        const val STATUS_CONCURRENCY_EXCEEDED = 401
        const val STATUS_TOTAL_CONCURRENCY_EXCEEDED = 402

        /** 进程内共享：逆地理与 IP 定位合计受同一 QPS 约束。 */
        val shared: BaiduQuota by lazy { BaiduQuota(BuildConfig.BAIDU_QPS) }
    }
}
