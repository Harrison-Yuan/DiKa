package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootScribeTest {

    @Test
    fun `a stabilized boot resets the strike count`() {
        assertEquals(0 to false, BootScribe.decide(prevStable = true, prevDeaths = 1))
    }

    @Test
    fun `one short-lived boot is tolerated`() {
        assertEquals(1 to false, BootScribe.decide(prevStable = false, prevDeaths = 0))
    }

    @Test fun `two consecutive short-lived boots arm the voice skip`() {
        assertEquals(2 to true, BootScribe.decide(prevStable = false, prevDeaths = 1))
        // and it stays armed while the loop continues
        assertEquals(3 to true, BootScribe.decide(prevStable = false, prevDeaths = 2))
    }

    @Test fun `device codes are six unambiguous letters`() {
        assertTrue(DeviceCode.isValid("K7MNPQ"))
        assertFalse("lowercase", DeviceCode.isValid("k7mnpq"))
        assertFalse("too short", DeviceCode.isValid("K7MNP"))
        assertFalse("confusable 0", DeviceCode.isValid("K7MN0Q"))
        assertFalse("confusable O", DeviceCode.isValid("K7MNOQ"))
        assertFalse("confusable 1", DeviceCode.isValid("K7MNP1"))
        assertFalse("confusable I", DeviceCode.isValid("K7MNPI"))
    }
}
