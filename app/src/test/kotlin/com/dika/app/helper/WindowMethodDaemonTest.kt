package com.dika.app.helper

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 549: the method-level window daemon surface is reflection over firmware classes that only exist
 * on the head unit. Off the car (no system Context installed) every entry point must fail soft —
 * a missing instance is a reported absence, never a throw into the binder loop.
 */
class WindowMethodDaemonTest {

    @Test fun `probe without a daemon Context reports no instance`() {
        val r = windowMethodProbe()
        assertEquals(-1, r.status)
        assertEquals("instance=none", r.info)
    }

    @Test fun `a call without an instance fails soft`() {
        val r = windowMethodCall(HelperBinderProtocol.WINDOW_METHOD_WRITE, 3, 1)
        assertEquals(-1, r.status)
        assertEquals("instance=none", r.detail)
    }

    @Test fun `the dump target names the class the app resolves symbols from`() {
        // The app-side parser keys on "BYDAutoBodyworkDevice."; the dump target class must agree.
        assertEquals("android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice", WINDOW_METHOD_CLASS)
    }
}
