package com.dika.app.diagnostics

import com.dika.app.data.local.dao.FakeSettingsDao
import com.dika.app.data.repository.SettingsRepository
import com.dika.car.CarIdentity
import com.dika.car.CarProfile
import com.dika.car.ChannelStrategies
import com.dika.car.HvCurrentStrategy
import com.dika.car.Powertrain
import com.dika.car.WindowStrategy
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPInputStream

class LogUploaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var uploader: LogUploader

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        val recorder = mockk<LogRecorder>(relaxed = true) {
            every { state } returns MutableStateFlow(LogRecorder.State())
        }
        val settings = SettingsRepository(FakeSettingsDao(), mockk(relaxed = true))
        uploader = LogUploader(
            recorder,
            settings,
            OkHttpClient(),
            server.url("/").toString().trimEnd('/'),
        )
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun logFile(): File =
        tmp.newFile("dika_logs_20261219_101112.txt").also { it.writeText("hello log\n") }

    @Test fun `upload posts the raw log and parses the returned page url`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"ok":true,"id":"abcd1234","url":"https://debug.cosvast.com/?log=abcd1234"}""",
            ),
        )

        val result = uploader.upload(logFile())

        assertEquals(
            LogUploadResult.Uploaded("abcd1234", "https://debug.cosvast.com/?log=abcd1234"),
            result,
        )
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/logs", recorded.path)
        assertEquals("text/plain; charset=utf-8", recorded.getHeader("Content-Type"))
        assertEquals("dika_logs_20261219_101112.txt", recorded.getHeader("X-File-Name"))
        assertEquals("gzip", recorded.getHeader("Content-Encoding"))
        val plain = GZIPInputStream(recorded.body.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("hello log\n", plain)
    }

    @Test fun `large automatic uploads wait for Wi-Fi, manual ones do not`() {
        val limit = LogUploader.WIFI_GATE_BYTES
        assertTrue(LogUploader.deferAutoUpload(limit + 1, wifi = false))
        assertFalse(LogUploader.deferAutoUpload(limit + 1, wifi = true))
        assertFalse(LogUploader.deferAutoUpload(limit, wifi = false))
    }

    @Test fun `an automatic upload keeps the header and newest tail of a big log`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"ok":true,"id":"abcd1234","url":"https://debug.cosvast.com/?log=abcd1234"}""",
            ),
        )
        val recorder = mockk<LogRecorder>(relaxed = true) {
            every { state } returns MutableStateFlow(LogRecorder.State())
        }
        val settings = SettingsRepository(FakeSettingsDao(), mockk(relaxed = true))
        val trimUploader = LogUploader(
            recorder, settings, OkHttpClient(), server.url("/").toString().trimEnd('/'),
            autoUpload = AutoUploadPolicy(headerBytes = 20, tailBytes = 30),
        )
        val big = tmp.newFile("dika_logs_big.txt").also { file ->
            file.writeText("HEADER\n" + (1..200).joinToString("") { "line-$it-xxxxxxxx\n" } + "TAIL-MARKER\n")
        }

        val result = trimUploader.uploadAuto(big)

        assertTrue(result is LogUploadResult.Uploaded)
        val recorded = server.takeRequest()
        val plain = GZIPInputStream(recorded.body.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
        assertTrue(plain.startsWith("HEADER\n"))
        assertTrue(plain.contains("--- [trimmed:"))
        assertTrue(plain.endsWith("TAIL-MARKER\n"))
        assertTrue(plain.length < big.readText().length)
    }

    @Test fun `upload carries the car profile headers`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"ok":true,"id":"abcd1234","url":"https://debug.cosvast.com/?log=abcd1234"}""",
            ),
        )
        val profile = CarProfile(
            identity = CarIdentity(
                autoType = 90,
                powertrain = Powertrain.HYBRID,
                firmwareFingerprint = "qti/trinket/trinket:10/abc",
                overrideId = "song-pro-dmi",
            ),
            strategies = ChannelStrategies(
                windows = WindowStrategy.METHOD_AREA,
                hvCurrent = HvCurrentStrategy.CAN_INT,
            ),
        )
        val recorder = mockk<LogRecorder>(relaxed = true) {
            every { state } returns MutableStateFlow(LogRecorder.State())
        }
        val settings = SettingsRepository(FakeSettingsDao(), mockk(relaxed = true))
        val withProfile = LogUploader(
            recorder, settings, OkHttpClient(), server.url("/").toString().trimEnd('/'),
            profile = { profile },
        )

        withProfile.upload(logFile())

        val recorded = server.takeRequest()
        assertEquals("90", recorded.getHeader("X-Car-Auto-Type"))
        assertEquals("HYBRID", recorded.getHeader("X-Car-Powertrain"))
        assertEquals("song-pro-dmi", recorded.getHeader("X-Car-Profile"))
        assertEquals("qti/trinket/trinket:10/abc", recorded.getHeader("X-Car-Fingerprint"))
        assertEquals(
            "windows=METHOD_AREA,windowEncoding=DETENT,tpms=TYRE_PREFERRED,seatHeat=AUTO,hvCurrent=CAN_INT",
            recorded.getHeader("X-Car-Strategies"),
        )
    }

    @Test fun `a 413 response is reported as TooLarge`() = runTest {
        server.enqueue(MockResponse().setResponseCode(413).setBody("""{"ok":false,"error":"too_large"}"""))

        assertEquals(LogUploadResult.TooLarge, uploader.upload(logFile()))
    }

    @Test fun `a non-2xx response is reported as Failed with the HTTP code`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        assertEquals(LogUploadResult.Failed("HTTP 500"), uploader.upload(logFile()))
    }

    @Test fun `a missing file is reported without a network call`() = runTest {
        val missing = File(tmp.root, "dika_logs_missing.txt")

        assertEquals(LogUploadResult.Missing, uploader.upload(missing))
        assertEquals(0, server.requestCount)
    }
}
