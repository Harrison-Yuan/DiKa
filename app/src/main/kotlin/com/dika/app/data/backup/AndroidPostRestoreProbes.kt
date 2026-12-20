package com.dika.app.data.backup

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.dika.app.camera.BlindSpotPreferences
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.settings.voiceSettingsOf
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.ui.widget.WidgetController
import com.dika.app.ui.widget.WidgetPreferences
import com.dika.voice.asr.AsrModels
import com.dika.voice.tts.TtsModelManager
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.recognitionReadyFor
import com.dika.voice.tts.online.OnlineVoiceCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [PostRestoreProbes] over the real system: the same sources the features themselves read. */
class AndroidPostRestoreProbes(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val helperBootstrap: HelperBootstrap,
    private val helperClient: HelperClient,
    private val asrModels: AsrModels,
    private val ttsModelManager: TtsModelManager,
) : PostRestoreProbes {

    private val voiceSettings = voiceSettingsOf(context)

    override suspend fun toggles(): RestoredToggles {
        // Voice/TTS: the "voice" prefs mirror is what VoiceGate and the key service read.
        val config = voiceSettings.read()
        return RestoredToggles(
            widget = WidgetPreferences(context).isEnabled(),
            blindSpot = BlindSpotPreferences(context).enabled,
            voice = config.voiceEnabled,
            tts = config.ttsEnabled,
            ttsOffline = config.onlineVoiceSource !in ONLINE_TTS_SOURCES,
            ttsVoiceId = config.offlineVoiceId ?: TtsModelManager.DEFAULT_VOICE_ID,
            nativeAssistantDisabled =
                settingsRepository.getString(SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, "") == "true",
        )
    }

    override fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    override fun hasPermission(name: String): Boolean =
        context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    override fun asrModelReady(): Boolean {
        val lang = VoiceLanguage.fromCode(voiceSettings.read().language.value)
        return recognitionReadyFor(lang, asrModels)
    }

    override fun ttsVoiceReady(voiceId: String): Boolean = ttsModelManager.isReady(TtsVoiceCatalog.byId(voiceId))

    override suspend fun grantOverlayViaDaemon(): Boolean =
        helperBootstrap.ensureRunning() && helperClient.grantOverlayPermission()

    override suspend fun attachWidget() = withContext(Dispatchers.Main) { WidgetController.attach(context, "post_restore") }

    private companion object {
        // Ids of the online backends wired into TtsRouter in VoiceModule; any other source value
        // (including a legacy one) speaks through the downloaded offline voice.
        val ONLINE_TTS_SOURCES = setOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED, "minimax")
    }
}
