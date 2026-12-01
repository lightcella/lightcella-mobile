package com.lightcella.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePasswordTest {
    // Checksums computed separately with Python's hashlib and base64.
    private val valid = "lcdav_" + "abcdefghijklmnopqrstuvwxyz0123456789-_ABCDE" + "MDKeZg"

    @Test
    fun acceptsWellFormedValues() {
        assertTrue(DevicePassword.isWellFormed(valid))
        assertTrue(DevicePassword.isWellFormed("lcdav_" + "A".repeat(43) + "DwBzhQ"))
    }

    @Test
    fun refusesTypos() {
        assertFalse(DevicePassword.isWellFormed(valid.replace('a', 'b')))
        assertFalse(DevicePassword.isWellFormed(valid.dropLast(1) + "h"))
        assertFalse(DevicePassword.isWellFormed(valid.dropLast(1)))
        assertFalse(DevicePassword.isWellFormed("$valid "))
        assertFalse(DevicePassword.isWellFormed(valid.replace("lcdav_", "lcdav-")))
        assertFalse(DevicePassword.isWellFormed(""))
    }

    @Test
    fun refusesCharactersOutsideBase64Url() {
        // Standard base64's '+' in place of '-', with the checksum that would match it.
        assertFalse(DevicePassword.isWellFormed("lcdav_" + "abcdefghijklmnopqrstuvwxyz0123456789+_ABCDE" + "3CzhAA"))
    }
}
