package com.dika.app.data.vehicle

import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import com.dika.app.car.AppCarProfileSource
import com.dika.app.helper.HelperBinderProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The two wake-takeover verbs on the client side: the kill names no package at all (the daemon owns
 * the list), and the guard carries a single flag. Both must degrade to false against a daemon too old
 * to answer, which is what keeps the wake word closed instead of coexisting with the stock engine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HelperClientAssistantTakeoverTest {

    private abstract class FakeIBinder : IBinder {
        override fun isBinderAlive(): Boolean = true
        override fun pingBinder(): Boolean = true
        override fun getInterfaceDescriptor(): String = HelperBinderProtocol.DESCRIPTOR
        override fun queryLocalInterface(descriptor: String): IInterface? = null
        @Suppress("OVERRIDE_DEPRECATION")
        override fun dump(fd: java.io.FileDescriptor, args: Array<String>?) {}
        override fun dumpAsync(fd: java.io.FileDescriptor, args: Array<String>?) {}
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {}
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean = true
    }

    @Test fun `killNativeAssistant sends no package and is true on status 0`() = runBlocking {
        var seenCode = -1
        var leftover = -1
        val fake = object : FakeIBinder() {
            override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                seenCode = code
                data.setDataPosition(0)
                data.enforceInterface(HelperBinderProtocol.DESCRIPTOR)
                leftover = data.dataAvail()
                reply!!.writeInt(0); reply.writeInt(0); reply.setDataPosition(0)
                return true
            }
        }
        val client = object : HelperClientImpl(AppCarProfileSource()) { override fun resolveBinder(): IBinder = fake }

        assertTrue(client.killNativeAssistant())
        assertEquals(HelperBinderProtocol.TX_KILL_NATIVE_ASSISTANT, seenCode)
        // A body beyond the interface token would mean the app gets to name what the daemon kills.
        assertEquals(0, leftover)
    }

    @Test fun `a daemon that reports failure makes the kill false`() = runBlocking {
        val fake = object : FakeIBinder() {
            override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                reply!!.writeInt(-1); reply.writeInt(0); reply.setDataPosition(0)
                return true
            }
        }
        val client = object : HelperClientImpl(AppCarProfileSource()) { override fun resolveBinder(): IBinder = fake }

        assertFalse(client.killNativeAssistant())
    }

    @Test fun `an old daemon without the kill verb reports false`() = runBlocking {
        val fake = object : FakeIBinder() {
            override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = false
        }
        val client = object : HelperClientImpl(AppCarProfileSource()) { override fun resolveBinder(): IBinder = fake }

        assertFalse(client.killNativeAssistant())
        assertFalse(client.setAssistantGuard(HelperBinderProtocol.GUARD_ARM))
    }

    @Test fun `setAssistantGuard marshals every guard mode`() = runBlocking {
        val codes = mutableListOf<Int>()
        val seen = mutableListOf<Int>()
        val fake = object : FakeIBinder() {
            override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                codes.add(code)
                data.setDataPosition(0)
                data.enforceInterface(HelperBinderProtocol.DESCRIPTOR)
                seen.add(data.readInt())
                reply!!.writeInt(0); reply.writeInt(0); reply.setDataPosition(0)
                return true
            }
        }
        val client = object : HelperClientImpl(AppCarProfileSource()) { override fun resolveBinder(): IBinder = fake }

        assertTrue(client.setAssistantGuard(HelperBinderProtocol.GUARD_ARM))
        assertTrue(client.setAssistantGuard(HelperBinderProtocol.GUARD_DISARM))
        assertTrue(client.setAssistantGuard(HelperBinderProtocol.GUARD_RELEASE))
        assertEquals(List(3) { HelperBinderProtocol.TX_ASSISTANT_GUARD }, codes)
        // The daemon branches on these three numbers; a mode sent as a boolean would silently drop the
        // release request, leaving an app that is being swiped away without a handback.
        assertEquals(listOf(1, 0, 2), seen)
    }
}
