package com.workstamp.camera.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class ExifHelperTest {

    @Test
    fun decimalToExifDms_formatsNorthAndEastCorrectly() {
        // 39.9348° = 39° 56' 5.28"
        val latDms = ExifHelper.decimalToExifDms(39.9348)
        assertEquals("39/1,56/1,52800/10000", latDms)
        assertEquals("N", ExifHelper.latitudeRef(39.9348))
        assertEquals("S", ExifHelper.latitudeRef(-39.9348))

        // 116.4224° = 116° 25' 20.64"
        val lngDms = ExifHelper.decimalToExifDms(116.4224)
        assertEquals("116/1,25/1,206400/10000", lngDms)
        assertEquals("E", ExifHelper.longitudeRef(116.4224))
        assertEquals("W", ExifHelper.longitudeRef(-116.4224))
    }
}
