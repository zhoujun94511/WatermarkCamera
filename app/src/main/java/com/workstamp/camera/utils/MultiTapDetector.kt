package com.workstamp.camera.utils

/**
 * 连击识别：[requiredTaps] 次点击落在 [windowMs] 内即触发并清零，超时则从当前这次重新计数。
 */
class MultiTapDetector(
    private val requiredTaps: Int = 3,
    private val windowMs: Long = 1_200L,
) {
    private var firstTapMs = 0L
    private var count = 0

    /** 记录一次点击，凑够连击次数时返回 true。 */
    fun onTap(nowMs: Long): Boolean {
        if (count == 0 || nowMs - firstTapMs > windowMs) {
            firstTapMs = nowMs
            count = 0
        }
        count++
        if (count >= requiredTaps) {
            count = 0
            return true
        }
        return false
    }
}
