package com.workstamp.camera.utils

import com.workstamp.camera.model.CoordinateSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateConverterTest {

    @Test
    fun toWgs84_wgs84InputRemainsUnchanged() {
        val lat = 39.934812
        val lng = 116.422345
        val res = CoordinateConverter.toWgs84(lat, lng, CoordinateSystem.WGS_84)
        assertEquals(lat, res.latitude, 1e-9)
        assertEquals(lng, res.longitude, 1e-9)
    }

    @Test
    fun wgs84ToGcj02AndBack_errorWithinFewMeters() {
        val wgsLat = 39.908823
        val wgsLng = 116.397470
        val gcj = CoordinateConverter.wgs84ToGcj02(wgsLat, wgsLng)
        val back = CoordinateConverter.toWgs84(gcj.latitude, gcj.longitude, CoordinateSystem.GCJ_02)
        val dist = CoordinateConverter.distanceMeters(wgsLat, wgsLng, back.latitude, back.longitude)
        assertTrue("Expected round-trip error < 10m, actual=${dist}m", dist < 10.0)
    }

    @Test
    fun distanceMeters_computesReasonableDistance() {
        val d = CoordinateConverter.distanceMeters(39.9042, 116.4074, 39.9142, 116.4074)
        // 纬度相差 0.01 度约 1112 米
        assertTrue("Expected ~1112m, actual=$d", d in 1050.0..1180.0)
    }
}
