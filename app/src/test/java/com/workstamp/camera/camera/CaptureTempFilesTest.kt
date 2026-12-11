package com.workstamp.camera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CaptureTempFilesTest {

    @Test
    fun newCaptureFiles_uniqueWithinSameMillisecondAndRegisteredInFlight() {
        val dir = Files.createTempDirectory("captures").toFile()
        val a = CaptureTempFiles.newCaptureFiles(dir, 1_000L)
        val b = CaptureTempFiles.newCaptureFiles(dir, 1_000L)

        assertNotEquals(a.raw.name, b.raw.name)
        assertNotEquals(a.watermarked.name, b.watermarked.name)
        assertTrue(CaptureTempFiles.isInFlight(a.raw))
        assertTrue(CaptureTempFiles.isInFlight(b.watermarked))

        CaptureTempFiles.release(a.raw, a.watermarked, b.raw, b.watermarked)
        assertFalse(CaptureTempFiles.isInFlight(a.raw))
        dir.deleteRecursively()
    }

    @Test
    fun cleanupStale_neverDeletesInFlightOrRecentFiles() {
        val dir = Files.createTempDirectory("captures").toFile()
        val now = System.currentTimeMillis()
        val staleAge = CaptureTempFiles.STALE_AGE_MS + 60_000L

        val orphanOld = File(dir, "raw_orphan.jpg").apply { writeText("x"); setLastModified(now - staleAge) }
        val inFlightOld = File(dir, "raw_inflight.jpg").apply { writeText("x"); setLastModified(now - staleAge) }
        val recent = File(dir, "wm_recent.jpg").apply { writeText("x"); setLastModified(now - 1_000L) }
        CaptureTempFiles.register(inFlightOld)

        val deleted = CaptureTempFiles.cleanupStale(dir, nowMs = now, previousProcessBeforeMs = now - 5_000L)

        assertEquals(1, deleted)
        assertFalse(orphanOld.exists())
        assertTrue(inFlightOld.exists())
        assertTrue(recent.exists())

        CaptureTempFiles.release(inFlightOld)
        dir.deleteRecursively()
    }

    @Test
    fun cleanupStale_deletesRecentLeftoversFromPreviousProcess() {
        val dir = Files.createTempDirectory("captures").toFile()
        val now = System.currentTimeMillis()
        val leftover = File(dir, "raw_crashed.jpg").apply { writeText("x"); setLastModified(now - 60_000L) }
        val current = File(dir, "wm_current.jpg").apply { writeText("x"); setLastModified(now - 1_000L) }

        val deleted = CaptureTempFiles.cleanupStale(dir, nowMs = now, previousProcessBeforeMs = now - 30_000L)

        assertEquals(1, deleted)
        assertFalse(leftover.exists())
        assertTrue(current.exists())
        dir.deleteRecursively()
    }
}
