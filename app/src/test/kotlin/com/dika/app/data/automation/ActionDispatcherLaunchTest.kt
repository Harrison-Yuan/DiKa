package com.dika.app.data.automation

import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.dika.app.cluster.ClusterVoiceControl
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.entity.ActionDef
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.VehicleApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric so the real Intent/Uri built by the music/go_home branches
// can be inspected; the daemon-launch tests still use only mocked collaborators.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ActionDispatcherLaunchTest {
    private val vehicleApi = mockk<VehicleApi>(relaxed = true)
    private val helper = mockk<HelperClient>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val packageManager = mockk<PackageManager>(relaxed = true)
    private val notificationManager = mockk<NotificationManager>(relaxed = true)
    private val dispatcher: ActionDispatcher

    init {
        // Reasons come from the real resources, asserted in Russian.
        LocalePreferences(ApplicationProvider.getApplicationContext()).setLanguage("ru")
        every { context.packageManager } returns packageManager
        every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns notificationManager
        dispatcher = testDispatcher(vehicleApi, helper, context, appStrings = com.dika.app.util.AppStrings(ApplicationProvider.getApplicationContext()))
    }

    private fun launchAction(pkg: String) = ActionDef(
        command = "", displayName = "launch", kind = "app_launch",
        payload = """{"packageName":"$pkg"}""",
    )

    /** Dispatch [action] and return the Intent it handed to context.startActivity. */
    private fun dispatchAndCapture(action: ActionDef): Pair<DispatchResult, Intent> {
        val captured = slot<Intent>()
        every { context.startActivity(capture(captured)) } returns Unit
        val result = runBlocking { dispatcher.dispatch(action, null) }
        return result to captured.captured
    }

    @Test fun `app_launch goes through daemon am start when daemon launches it`() = runBlocking {
        every { packageManager.getLaunchIntentForPackage("com.example.app") } returns mockk<Intent>(relaxed = true)
        coEvery { helper.launchApp("com.example.app") } returns true
        val result = dispatcher.dispatch(launchAction("com.example.app"), null)
        assertTrue(result.success)
        coVerify(exactly = 1) { helper.launchApp("com.example.app") }
        // Daemon succeeded → no fallback startActivity.
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test fun `app_launch reports not installed without calling daemon`() = runBlocking {
        every { packageManager.getLaunchIntentForPackage("com.absent.app") } returns null
        val result = dispatcher.dispatch(launchAction("com.absent.app"), null)
        assertFalse(result.success)
        coVerify(exactly = 0) { helper.launchApp(any()) }
    }

    @Test fun `app_launch falls back to startActivity when daemon returns false`() = runBlocking {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.addFlags(any()) } returns intent
        every { packageManager.getLaunchIntentForPackage("com.example.app") } returns intent
        coEvery { helper.launchApp("com.example.app") } returns false
        dispatcher.dispatch(launchAction("com.example.app"), null)
        coVerify(exactly = 1) { helper.launchApp("com.example.app") }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    // --- music ---

    @Test fun `music search launches MEDIA_PLAY_FROM_SEARCH on the installed music app`() {
        every { packageManager.getLaunchIntentForPackage("com.netease.cloudmusic") } returns
            mockk<Intent>(relaxed = true)
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"search","query":"Кино"}""")
        val (result, intent) = dispatchAndCapture(action)
        assertTrue(result.success)
        assertEquals(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, intent.action)
        assertEquals("com.netease.cloudmusic", intent.`package`)
        assertEquals("Кино", intent.getStringExtra(SearchManager.QUERY))
        assertEquals("vnd.android.cursor.item/*", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
    }

    @Test fun `music mybeat opens the first installed music app`() {
        val netease = mockk<Intent>(relaxed = true)
        every { netease.addFlags(any()) } returns netease
        every { packageManager.getLaunchIntentForPackage("com.netease.cloudmusic") } returns netease
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"mybeat"}""")
        val (result, intent) = dispatchAndCapture(action)
        assertTrue(result.success)
        assertEquals(netease, intent)
    }

    @Test fun `music mybeat fails when no music app is installed`() {
        every { packageManager.getLaunchIntentForPackage(any()) } returns null
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"mybeat"}""")
        val result = runBlocking { dispatcher.dispatch(action, null) }
        assertFalse(result.success)
        assertEquals(
            "Не установлено приложение музыки (NetEase Cloud Music, QQ Music или KuGou Music)",
            result.reason,
        )
    }

    @Test fun `music search without query is rejected`() {
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"search"}""")
        val result = runBlocking { dispatcher.dispatch(action, null) }
        assertFalse(result.success)
        assertEquals("query не задан", result.reason)
    }

    // Media-session-available success path is covered in ActionDispatcherMusicPlayTest
    // (plain JUnit; mocking MediaController conflicts with Robolectric's shadow of it here).
    @Test fun `music play without live session falls back to search intent`() {
        dispatcher.activeMediaControllers = { emptyList() }
        every { packageManager.getLaunchIntentForPackage("com.netease.cloudmusic") } returns
            mockk<Intent>(relaxed = true)
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"play","query":"группа кино"}""")
        val (result, intent) = dispatchAndCapture(action)
        assertTrue(result.success)
        assertEquals(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, intent.action)
        assertEquals("com.netease.cloudmusic", intent.`package`)
        assertEquals("группа кино", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test fun `music play without query is rejected`() {
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"play"}""")
        val result = runBlocking { dispatcher.dispatch(action, null) }
        assertFalse(result.success)
        assertEquals("query не задан", result.reason)
    }

    @Test fun `music search fails when no music app is installed`() {
        every { packageManager.getLaunchIntentForPackage(any()) } returns null
        val action = ActionDef(command = "", displayName = "music", kind = "yandex_music",
            payload = """{"mode":"search","query":"周杰伦"}""")
        val result = runBlocking { dispatcher.dispatch(action, null) }
        assertFalse(result.success)
        assertEquals(
            "Не установлено приложение музыки (NetEase Cloud Music, QQ Music или KuGou Music)",
            result.reason,
        )
    }

    // --- go_home ---

    // Android 12 blocks a background activity start silently: a rule run while another app is in
    // front would report success with nothing happening. The daemon's Home key is not blocked.
    @Test fun `go_home presses the Home key through the daemon when it answers`() {
        coEvery { helper.pressHome() } returns true
        val action = ActionDef(command = "", displayName = "home", kind = "go_home", payload = null)
        val result = runBlocking { dispatcher.dispatch(action, null) }
        assertTrue(result.success)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    // Daemon down or older than this verb: the HOME intent, as before.
    @Test fun `go_home starts HOME intent`() {
        val action = ActionDef(command = "", displayName = "home", kind = "go_home", payload = null)
        val (result, intent) = dispatchAndCapture(action)
        assertTrue(result.success)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.categories?.contains(Intent.CATEGORY_HOME) == true)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
