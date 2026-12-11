package com.workstamp.camera.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class BitmapSampleSizeTest {

    private val mb = 1024L * 1024L

    @Test
    fun withinBudget_keepsFullResolution() {
        // 12MP ARGB ≈ 48MB，预算 200MB 且需旋转（2 份 ≈ 96MB）仍保持原图
        assertEquals(1, BitmapUtils.computeSampleSize(4000, 3000, needsTransformCopy = true, budgetBytes = 200 * mb))
    }

    @Test
    fun rotationDoublesPeak_andTriggersDownsampleOnlyWhenNeeded() {
        // 12MP：单份 48MB 在 64MB 预算内；需旋转时 96MB 超预算 → 采样 2
        assertEquals(1, BitmapUtils.computeSampleSize(4000, 3000, needsTransformCopy = false, budgetBytes = 64 * mb))
        assertEquals(2, BitmapUtils.computeSampleSize(4000, 3000, needsTransformCopy = true, budgetBytes = 64 * mb))
    }

    @Test
    fun hugeSensor_picksSmallestPowerOfTwoWithinBudget() {
        // 200MP（16320x12240）单份 ≈ 800MB；预算 128MB：/2 ≈ 200MB 仍超出，/4 ≈ 50MB 满足 → 4
        assertEquals(4, BitmapUtils.computeSampleSize(16320, 12240, needsTransformCopy = false, budgetBytes = 128 * mb))
    }

    @Test
    fun invalidInput_fallsBackToOne_andSampleIsCapped() {
        assertEquals(1, BitmapUtils.computeSampleSize(0, 0, needsTransformCopy = true, budgetBytes = 64 * mb))
        assertEquals(1, BitmapUtils.computeSampleSize(4000, 3000, needsTransformCopy = true, budgetBytes = 0L))
        assertEquals(16, BitmapUtils.computeSampleSize(100_000, 100_000, needsTransformCopy = true, budgetBytes = 1L))
    }
}
