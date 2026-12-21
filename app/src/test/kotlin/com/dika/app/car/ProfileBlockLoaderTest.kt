package com.dika.app.car

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.car.Capability
import com.dika.car.CarIdentity
import com.dika.car.CarProfile
import com.dika.car.CarProfileMerge
import com.dika.car.Powertrain
import com.dika.car.WindowStateEncoding
import com.dika.car.WindowStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The loader is the IO half of the configuration-block layer; these tests read the real shipped
 * asset and check that the Song Pro DM-i facts from the debug upload (code 2YNVNG) select it,
 * while another car's identity does not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ProfileBlockLoaderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val songProIdentity = CarIdentity(
        autoType = 90,
        powertrain = Powertrain.HYBRID,
        firmwareFingerprint = "qti/trinket/trinket:10/QKQ1.200816.002/eng.build.20260527.030656:user/release-key",
    )

    @After
    fun cleanUserProfiles() {
        context.getExternalFilesDir(null)?.resolve(ProfileBlockLoader.USER_DIR)?.deleteRecursively()
    }

    @Test
    fun `shipped song-pro block matches the debug identity and selects the method window channel`() {
        val loaded = ProfileBlockLoader(context).load()
        assertTrue("no shipped block may be rejected: ${loaded.rejected}", loaded.rejected.isEmpty())
        assertTrue(loaded.blocks.any { it.id == "song-pro-dmi" })

        val merged = CarProfileMerge.applyAll(CarProfile(identity = songProIdentity), loaded.blocks)

        assertEquals(listOf("song-pro-dmi"), merged.applied)
        assertEquals(WindowStrategy.METHOD_AREA, merged.profile.strategies.windows)
        assertEquals(WindowStateEncoding.BINARY, merged.profile.strategies.windowEncoding)
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in merged.profile.capabilities)
        assertTrue(Capability.HYBRID_POWERTRAIN in merged.profile.capabilities)
        assertFalse(Capability.WINDOW_FID_POSITION in merged.profile.capabilities)
        assertEquals("song-pro-dmi", merged.profile.identity.overrideId)
    }

    @Test
    fun `the song-pro block does not match another model or an electric powertrain`() {
        val loaded = ProfileBlockLoader(context).load()

        val otherModel = CarProfileMerge.applyAll(
            CarProfile(identity = songProIdentity.copy(autoType = 162)),
            loaded.blocks,
        )
        assertTrue(otherModel.applied.isEmpty())
        assertTrue(otherModel.skipped.any { it.id == "song-pro-dmi" })

        val electric = CarProfileMerge.applyAll(
            CarProfile(identity = songProIdentity.copy(powertrain = Powertrain.ELECTRIC)),
            loaded.blocks,
        )
        assertEquals(WindowStrategy.FID_POSITION, electric.profile.strategies.windows)
        assertTrue(Capability.WINDOW_METHOD_CHANNEL !in electric.profile.capabilities)
    }

    @Test
    fun `a user block in the external profiles directory replaces a builtin block of the same id`() {
        val dir = context.getExternalFilesDir(null)!!.resolve(ProfileBlockLoader.USER_DIR).apply { mkdirs() }
        File(dir, "song-pro-dmi.json").writeText(
            """{
              "id": "song-pro-dmi",
              "match": { "autoTypes": [90], "powertrain": "HYBRID" },
              "strategies": { "windows": "UNAVAILABLE" }
            }""".trimIndent(),
        )

        val loaded = ProfileBlockLoader(context).load()
        assertEquals(1, loaded.blocks.count { it.id == "song-pro-dmi" })
        val merged = CarProfileMerge.applyAll(CarProfile(identity = songProIdentity), loaded.blocks)
        assertEquals(WindowStrategy.UNAVAILABLE, merged.profile.strategies.windows)
    }

    @Test
    fun `a broken user block is reported by name without hiding the builtin block`() {
        val dir = context.getExternalFilesDir(null)!!.resolve(ProfileBlockLoader.USER_DIR).apply { mkdirs() }
        File(dir, "broken.json").writeText("""{ "id": "broken", "match": {} }""")

        val loaded = ProfileBlockLoader(context).load()
        assertEquals(listOf("user:broken.json"), loaded.rejected.map { it.name })
        assertTrue(loaded.blocks.any { it.id == "song-pro-dmi" })
    }
}
