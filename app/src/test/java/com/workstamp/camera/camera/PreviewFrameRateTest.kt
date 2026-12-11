package com.workstamp.camera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewFrameRateTest {

    @Test
    fun picksVariableRangeCappedAt25WithLowestFloor() {
        val xiaomi = listOf(15 to 15, 24 to 24, 14 to 25, 25 to 25, 10 to 10, 10 to 15, 12 to 12, 14 to 30)
        assertEquals(14 to 25, pickPreviewFrameRate(xiaomi))
    }

    @Test
    fun rejectsFixedHighFloorRangesThatWouldDarkenLowLight() {
        assertNull(pickPreviewFrameRate(listOf(24 to 24, 25 to 25, 15 to 30, 30 to 30)))
    }

    @Test
    fun prefersHigherCapWhenFloorsTie() {
        assertEquals(10 to 25, pickPreviewFrameRate(listOf(10 to 24, 10 to 25, 7 to 30)))
    }
}
