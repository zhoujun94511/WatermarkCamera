package com.workstamp.camera.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class KeyCipherTest {

    @Test
    fun encodeAndDecode_roundTripSucceeds() {
        val plain = "TestBaiduAk_1234567890_AbCdEf"
        val encoded = KeyCipher.encode(plain)
        assertNotEquals(plain, encoded)
        assertEquals(plain, KeyCipher.decode(encoded))
    }

    @Test
    fun encodeAndDecode_blankReturnsEmpty() {
        assertEquals("", KeyCipher.encode(""))
        assertEquals("", KeyCipher.decode(""))
        assertEquals("", KeyCipher.decode("   "))
    }
}
