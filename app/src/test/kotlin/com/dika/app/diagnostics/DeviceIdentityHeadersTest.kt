package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device-identity headers every upload carries. Only the pure derivations are tested: `Build.*`
 * is unpopulated on the JVM, which is exactly why [DeviceIdentityHeaders.of] must survive it.
 */
class DeviceIdentityHeadersTest {

    // --- head unit generation ---

    @Test
    fun `the android 10 firmwares map to the legacy dilink branch`() {
        for (sdk in intArrayOf(21, 28, 29)) {
            assertEquals("sdk=$sdk", DeviceIdentityHeaders.HEAD_UNIT_LEGACY, DeviceIdentityHeaders.headUnit(sdk))
        }
    }

    @Test
    fun `android 12 and up map to the dilink 5 branch`() {
        for (sdk in intArrayOf(31, 33, 34)) {
            assertEquals("sdk=$sdk", DeviceIdentityHeaders.HEAD_UNIT_MODERN, DeviceIdentityHeaders.headUnit(sdk))
        }
    }

    @Test
    fun `an sdk with no documented byd branch is unknown rather than rounded into a bucket`() {
        // SDK 30 (Android 11) is not a firmware this codebase claims to identify; guessing it would
        // make a developer filter on a generation the unit may not be.
        assertEquals(DeviceIdentityHeaders.HEAD_UNIT_UNKNOWN, DeviceIdentityHeaders.headUnit(30))
        assertEquals(DeviceIdentityHeaders.HEAD_UNIT_UNKNOWN, DeviceIdentityHeaders.headUnit(0))
    }

    // --- car model key ---

    @Test
    fun `a mapped autoType travels as the ascii preset key`() {
        val autoType = com.dika.app.data.car.CarVisualCatalog.allMappedAutoTypes().first()
        val key = DeviceIdentityHeaders.modelKey(autoType)

        assertTrue("key for autoType=$autoType came back empty", key.isNotEmpty())
        assertTrue("must be header-safe: $key", key.all { it.code in 32..126 })
        assertEquals(
            com.dika.app.data.car.CarVisualCatalog.presetForAutoType(autoType).key,
            key,
        )
    }

    @Test
    fun `an unmapped or absent autoType sends no model rather than the generic fallback`() {
        // presetForAutoType() answers GENERIC_SUV for anything unknown; putting that in a header would
        // read as a positive identification of a car we have never seen.
        assertEquals("", DeviceIdentityHeaders.modelKey(null))
        assertEquals("", DeviceIdentityHeaders.modelKey(999_999))
    }

    // --- header-value hygiene ---

    @Test
    fun `line breaks are neutralised so a firmware string cannot inject a header`() {
        val cleaned = DeviceIdentityHeaders.clean("BYD\r\nX-Injected: yes")

        assertFalse(cleaned.contains('\r'))
        assertFalse(cleaned.contains('\n'))
    }

    @Test
    fun `non-ascii is replaced because an http header value may not carry it`() {
        val cleaned = DeviceIdentityHeaders.clean("比亚迪 Han")

        assertTrue("got $cleaned", cleaned.all { it.code in 32..126 })
        assertTrue(cleaned, cleaned.endsWith("Han"))
    }

    @Test
    fun `a value is truncated to the header budget`() {
        val long = "x".repeat(400)

        assertEquals(DeviceIdentityHeaders.MAX_VALUE_CHARS, DeviceIdentityHeaders.clean(long).length)
    }

    @Test
    fun `null build fields degrade to empty values instead of throwing`() {
        assertEquals("", DeviceIdentityHeaders.clean(null))
    }

    @Test
    fun `every identity header is present even with an unpopulated Build`() {
        // On the JVM Build.* is empty and SDK_INT is 0: an upload path must still emit the full set
        // (with blanks) rather than fail or silently drop a field the site filters on.
        val headers = DeviceIdentityHeaders.of(null)

        assertEquals(
            setOf(
                DeviceIdentityHeaders.BRAND,
                DeviceIdentityHeaders.MANUFACTURER,
                DeviceIdentityHeaders.HARDWARE,
                DeviceIdentityHeaders.ANDROID_VERSION,
                DeviceIdentityHeaders.ANDROID_SDK,
                DeviceIdentityHeaders.HEAD_UNIT,
                DeviceIdentityHeaders.CAR_MODEL,
            ),
            headers.keys,
        )
        assertTrue(headers.values.all { value -> value.all { it.code in 32..126 } })
    }
}
