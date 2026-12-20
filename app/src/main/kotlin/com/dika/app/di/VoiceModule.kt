package com.dika.app.di

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.dika.app.R
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.data.remote.DiParsData
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.platform.LegacyHeadUnit
import com.dika.app.service.TrackingService
import com.dika.app.voice.*
import com.dika.app.util.appLocalizedContext
import com.dika.app.voice.online.MiniMaxTtsBackend
import com.dika.app.voice.online.OnlineTtsFailureKind
import com.dika.app.voice.online.OnlineTtsFailureNotifier
import com.dika.app.voice.online.OnlineVoiceCatalog
import com.dika.app.voice.online.OpenRouterSttClient
import com.dika.app.voice.online.OpenRouterTtsBackend
import com.dika.app.voice.online.TtsRouter
import com.dika.app.voice.online.effectiveTtsSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Named
import javax.inject.Singleton

/**
 * Returns the resolved TTS source, migrating legacy "openai" to "offline" at the runtime read
 * seam so that a user who speaks before ever opening Settings still gets the correct source.
 * Calls [persist] with the new value when a migration is needed (idempotent: next read will
 * see the already-written "offline" and skip this branch entirely).
 */
internal fun migrateLegacyTtsSource(stored: String, persist: (String) -> Unit): String {
    if (stored == "openai") {
        persist(TtsRouter.OFFLINE)
        return TtsRouter.OFFLINE
    }
    return stored
}

@Module
@InstallIn(SingletonComponent::class)
object VoiceModule {
    @Provides @Singleton
    fun provideTtsModelManager(@ApplicationContext ctx: Context, http: OkHttpClient) =
        TtsModelManager(ctx, http)

    @Provides @Singleton
    fun provideAsrModels(@ApplicationContext ctx: Context, http: OkHttpClient): AsrModels =
        AsrModels(ctx, http)

    @Provides @Singleton
    fun provideGigaAmModelManager(models: AsrModels): GigaAmModelManager =
        models.vadManager()

    @Provides @Singleton
    fun provideOpenRouterSttClient(http: OkHttpClient, connections: LlmConnectionResolver): OpenRouterSttClient =
        OpenRouterSttClient(http, connections)

    @Provides @Singleton
    fun provideAsrLoadGuard(@ApplicationContext ctx: Context) = AsrLoadGuard(ctx)

    @Named("ttsLoadGuard") @Provides @Singleton
    fun provideTtsLoadGuard(@ApplicationContext ctx: Context): AsrLoadGuard =
        AsrLoadGuard(ctx.getSharedPreferences("tts_load_guard", Context.MODE_PRIVATE))

    // Enabled on every Android SDK so Silero VAD's onset latency never clips the first syllable.
    private const val SPEECH_PRE_ROLL_MS = 400

    // Incremental partial-transcript cadence while speech is in progress. Re-decoding the
    // accumulated segment with the offline recognizer every 500 ms gives the driver live
    // recognition ahead of the VAD segment close without requiring a second streaming model.
    private const val PARTIAL_DECODE_MS = 500

    /** Direct offline-engine builder, kept as a non-Hilt entry point for the Android 10 head-unit tests. */
    fun provideContinuousAsr(mm: GigaAmModelManager, guard: AsrLoadGuard): ContinuousAsr =
        GigaAmAsrEngine(
            mm,
            loadGuard = guard,
            warmVad = LegacyHeadUnit.isAndroid10,
            preRollMs = SPEECH_PRE_ROLL_MS,
            partialDecodeMs = PARTIAL_DECODE_MS,
        )

    @Provides @Singleton
    fun provideContinuousAsr(
        @ApplicationContext ctx: Context,
        models: AsrModels,
        guard: AsrLoadGuard,
        stt: OpenRouterSttClient,
    ): ContinuousAsr {
        val prefs = { ctx.getSharedPreferences("voice", Context.MODE_PRIVATE) }
        val language = { VoiceLanguage.fromCode(prefs().getString(VoiceLanguage.PREF_KEY, null)) }
        return LanguageRoutedAsr(
            language = language,
            runnable = models::runnableSpec,
            engineFor = { spec ->
                if (spec != null) {
                    provideContinuousAsr(models.manager(spec), guard)
                } else {
                    GigaAmAsrEngine(
                        modelManager = models.vadManager(),
                        loadGuard = guard,
                        warmVad = LegacyHeadUnit.isAndroid10,
                        preRollMs = SPEECH_PRE_ROLL_MS,
                        cloudDecode = { samples -> stt.transcribe(samples, GigaAmAsrEngine.SAMPLE_RATE, language()) },
                        cloudReady = { stt.lastKnownConfigured },
                    )  // cloud one-shot STT has no partial results; PARTIAL_DECODE_MS is offline-only
                }
            },
        )
    }

    @Provides @Singleton
    fun provideSelectedTtsVoice(@ApplicationContext ctx: Context): () -> TtsVoice = {
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        // An install that never picked a voice gets one that speaks its assistant language.
        val stored = prefs.getString("tts_voice", null)
        if (stored != null) {
            TtsVoiceCatalog.byId(stored)
        } else {
            TtsVoiceCatalog.defaultFor(VoiceLanguage.fromCode(prefs.getString(VoiceLanguage.PREF_KEY, null)))
        }
    }

    @Provides @Singleton
    @Suppress("LongParameterList") // voice wiring: one provider builds the whole engine stack
    fun provideTtsEngine(
        mm: TtsModelManager,
        @ApplicationContext ctx: Context,
        http: OkHttpClient,
        connections: LlmConnectionResolver,
        settings: SettingsRepository,
        selectedTtsVoice: () -> TtsVoice,
        @Named("ttsLoadGuard") ttsGuard: AsrLoadGuard,
    ): TtsEngine {
        val prefs = { ctx.getSharedPreferences("voice", Context.MODE_PRIVATE) }
        val offline = SherpaTtsEngine(
            mm,
            selectedVoice = selectedTtsVoice,
            rate = { prefs().getFloat("tts_rate", 1.0f) },
            liveliness = { prefs().getInt("tts_liveliness", 33) },
            loadGuard = ttsGuard,
            voiceLanguage = { VoiceLanguage.fromCode(prefs().getString(VoiceLanguage.PREF_KEY, null)) },
        )
        // Tells the driver why the online voice went quiet, once per voice and reason.
        val failureNotifier = OnlineTtsFailureNotifier { kind, spokenOffline ->
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    val localized = ctx.appLocalizedContext()
                    val reason = localized.getString(
                        if (kind == OnlineTtsFailureKind.DATA_POLICY) R.string.tts_online_failed_policy
                        else R.string.tts_online_failed_other,
                    )
                    val outcome = localized.getString(
                        if (spokenOffline) R.string.tts_online_failed_spoken_local else R.string.tts_online_failed_silent,
                    )
                    Toast.makeText(localized, "$reason $outcome", Toast.LENGTH_LONG).show()
                }.onFailure { Log.w("VoiceModule", "online tts failure toast failed", it) }
            }
        }
        return TtsRouter(
            delegate = offline,
            backends = buildOnlineBackends(prefs, http, connections, settings),
            selectedSource = {
                val p = prefs()
                val stored = p.getString("tts_source", TtsRouter.OFFLINE) ?: TtsRouter.OFFLINE
                val migrated = migrateLegacyTtsSource(stored) { newVal ->
                    Log.i("VoiceModule", "legacy tts_source 'openai' migrated to offline")
                    p.edit().putString("tts_source", newVal).apply()
                }
                val gender = if (p.getString("agent_gender", "m") == "f") TtsGender.FEMALE else TtsGender.MALE
                val lang = VoiceLanguage.fromCode(p.getString(VoiceLanguage.PREF_KEY, null))
                effectiveTtsSource(migrated, gender, lang)
            },
            selectedGender = { if (prefs().getString("agent_gender", "m") == "f") TtsGender.FEMALE else TtsGender.MALE },
            precachePhrases = {
                val p = prefs()
                val lang = VoiceLanguage.fromCode(p.getString(VoiceLanguage.PREF_KEY, null))
                val persona = AgentPersona.fromId(p.getString("agent_persona", null))
                val gender = if (p.getString("agent_gender", "m") == "f") TtsGender.FEMALE else TtsGender.MALE
                lang.outcomePhrases(persona, gender)
            },
            phraseDir = File(ctx.filesDir, "tts_phrases"),
            onOnlineFailure = failureNotifier::onFailure,
        )
    }

    private fun buildOnlineBackends(
        prefs: () -> android.content.SharedPreferences,
        http: OkHttpClient,
        connections: LlmConnectionResolver,
        settings: SettingsRepository,
    ): List<com.dika.app.voice.online.OnlineTtsBackend> {
        val onlineVoiceFor: (String) -> (TtsGender) -> String = { source ->
            { gender ->
                val p = prefs()
                val stored = p.getString(OnlineVoiceCatalog.prefKey(source, gender), null)
                val lang = VoiceLanguage.fromCode(p.getString(VoiceLanguage.PREF_KEY, null))
                (OnlineVoiceCatalog.resolve(source, gender, stored, lang)
                    ?: OnlineVoiceCatalog.defaultVoice(source, gender)).id
            }
        }
        return listOf(
            OpenRouterTtsBackend(
                id = OnlineVoiceCatalog.GEMINI,
                model = OpenRouterTtsBackend.GEMINI_MODEL,
                voiceFor = onlineVoiceFor(OnlineVoiceCatalog.GEMINI),
                http = http,
                connections = connections,
            ),
            OpenRouterTtsBackend(
                id = OnlineVoiceCatalog.SEED,
                model = OnlineVoiceCatalog.SEED_MODEL,
                voiceFor = onlineVoiceFor(OnlineVoiceCatalog.SEED),
                http = http,
                connections = connections,
            ),
            MiniMaxTtsBackend(http = http, settingsRepository = settings),
        )
    }

    @Provides @Singleton
    fun provideVoiceSamples(@ApplicationContext ctx: Context, ttsEngine: TtsEngine): VoiceSamples =
        AssetVoiceSamples(ctx.assets, ttsEngine)

    @Provides @Singleton
    fun provideAgentIdentity(@ApplicationContext context: Context): () -> AgentIdentity = {
        val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        AgentIdentity(
            name = prefs.getString("agent_name", "").orEmpty().trim(),
            persona = AgentPersona.fromId(prefs.getString("agent_persona", null)),
            gender = if (prefs.getString("agent_gender", "m") == "f") TtsGender.FEMALE else TtsGender.MALE,
            language = VoiceLanguage.fromCode(prefs.getString(VoiceLanguage.PREF_KEY, null)),
        )
    }

    @Provides @Singleton
    fun provideAutoVoiceDuck(@ApplicationContext ctx: Context, helper: com.dika.app.data.vehicle.HelperClient) =
        AutoVoiceDuck(helper::setAutoVoiceActive, ctx.getSharedPreferences("voice", Context.MODE_PRIVATE))

    @Provides @Singleton
    fun provideAudioCapture(@ApplicationContext ctx: Context, autoVoiceDuck: AutoVoiceDuck) =
        AudioCapture(
            ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE),
            autoVoiceDuck,
        )

    @Provides @Singleton
    fun provideVoiceEarcon() = VoiceEarcon()

    @Provides @Singleton
    fun provideVoiceGate(@ApplicationContext ctx: Context): VoiceGate = object : VoiceGate {
        // 555 (field 2026-12-20): the voice switch is the driver's choice only. A BootScribe
        // crash-loop strike now gates the automatic paths (pre-warm, wake loop) in their own
        // callers, never this gate — putting it here muted the steering-wheel PTT as well, so a
        // car that the system merely force-stopped a few times answered no key press at all.
        override fun isEnabled(): Boolean =
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
                .getBoolean(
                    SettingsRepository.KEY_VOICE_ENABLED, SettingsRepository.DEFAULT_VOICE_ENABLED)
        override fun vehicleSnapshot(): DiParsData? = TrackingService.lastData.value
        override fun snapshotAgeMs(): Long? =
            TrackingService.lastDataAtMs.takeIf { it > 0L }?.let { System.currentTimeMillis() - it }
        override fun rangeKm(): Double? = TrackingService.lastRangeKm.value
        override fun ttsEnabled(): Boolean =
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
                .getBoolean("tts_enabled", true)
        override fun closeAfterCommand(): Boolean =
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
                .getBoolean("close_after_command", false)
    }

    @Provides @Singleton
    fun provideSelfEchoFilter() = SelfEchoFilter()
}
