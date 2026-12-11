package com.workstamp.camera.ui.gallery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatestResultGateTest {

    @Test
    fun onlyLatestTokenIsAccepted() {
        val gate = LatestResultGate()
        val first = gate.next()
        val second = gate.next()
        assertFalse(gate.isLatest(first))
        assertTrue(gate.isLatest(second))
    }

    @Test
    fun slowEarlierLoad_cannotOverwriteFasterLaterLoad() = runBlocking {
        val gate = LatestResultGate()
        var applied: String? = null
        val slowRelease = CompletableDeferred<Unit>()

        val slowToken = gate.next()
        val slow = async(Dispatchers.Default) {
            slowRelease.await()
            if (gate.isLatest(slowToken)) applied = "旧结果"
        }
        val fastToken = gate.next()
        if (gate.isLatest(fastToken)) applied = "新结果"

        slowRelease.complete(Unit)
        slow.await()
        assertEquals("新结果", applied)
    }
}
