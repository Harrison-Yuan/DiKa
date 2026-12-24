package com.dika.app.voice

import com.dika.voice.core.VoiceLanguage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The gate in front of the silent model download.
 *
 * A driver whose recognition archive is missing gets it provisioned on the spot — that is the whole
 * point of [SessionAssets-autoProvision][com.dika.voice.session.SessionAssets.autoProvision] — and on a
 * head unit whose only link is cellular, "on the spot" means 74 MB out of his own data plan. The class
 * used to hand `wifiAvailable = true` to the downloader regardless of the network, which made the
 * promise in the README and in VoiceModelDownloads' own documentation false exactly where a driver
 * cannot see it.
 */
class AppSessionAssetsTest {

    private fun assets(onWifi: () -> Boolean, downloads: VoiceModelDownloads) =
        AppSessionAssets(dagger.Lazy { downloads }, dagger.Lazy { mockk(relaxed = true) }, onWifi)

    @Test fun `a driver on cellular is not handed a silent download`() {
        val downloads = mockk<VoiceModelDownloads>(relaxed = true)

        assets({ false }, downloads).autoProvision(VoiceLanguage.ZH)

        verify(exactly = 1) { downloads.autoProvision(VoiceLanguage.ZH, wifiAvailable = false) }
    }

    @Test fun `on Wi-Fi the provisioning goes ahead`() {
        val downloads = mockk<VoiceModelDownloads>(relaxed = true)

        assets({ true }, downloads).autoProvision(VoiceLanguage.EN)

        verify(exactly = 1) { downloads.autoProvision(VoiceLanguage.EN, wifiAvailable = true) }
    }

    @Test fun `the network is asked per session, not remembered from the first one`() {
        val downloads = mockk<VoiceModelDownloads>(relaxed = true)
        val link = listOf(true, false).iterator()
        val seen = mutableListOf<Boolean>()
        val assets = assets({ link.next().also { seen += it } }, downloads)

        assets.autoProvision(VoiceLanguage.ZH)
        assets.autoProvision(VoiceLanguage.ZH)

        // A car that joins the owner's hotspot mid-drive is provisioned; one that drops back to the
        // built-in SIM is not. A verdict read once at construction could not tell the two apart.
        assertEquals(listOf(true, false), seen)
        verify(exactly = 1) { downloads.autoProvision(any(), wifiAvailable = true) }
        verify(exactly = 1) { downloads.autoProvision(any(), wifiAvailable = false) }
    }

    @Test fun `an outdated voice archive waits for Wi-Fi too`() {
        val downloads = mockk<VoiceModelDownloads>(relaxed = true)

        assets({ false }, downloads).updateOutdatedTts()

        // The old voice keeps speaking, so skipping costs the driver nothing he notices; the next
        // session on the owner's hotspot performs the update.
        verify(exactly = 0) { downloads.updateOutdatedTts() }
    }

    @Test fun `sample playback is stopped without touching the network`() {
        val samples = mockk<VoiceSamples>()
        every { samples.stop() } returns Unit
        val downloads = mockk<VoiceModelDownloads>(relaxed = true)
        val assets = AppSessionAssets(
            dagger.Lazy { downloads }, dagger.Lazy { samples }, onWifi = { error("no download was asked for") },
        )

        assets.stopSamples()

        verify(exactly = 1) { samples.stop() }
        verify(exactly = 0) { downloads.autoProvision(any(), any()) }
    }
}
