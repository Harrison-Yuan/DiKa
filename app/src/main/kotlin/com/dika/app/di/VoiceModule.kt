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
import com.dika.app.data.remote.HttpPrewarm
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.settings.voiceSettingsStore
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.diagnostics.BootScribe
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.helper.HelperBinderProtocol
import com.dika.app.platform.LegacyHeadUnit
import com.dika.app.service.TrackingService
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentPersona
import com.dika.app.voice.AssetVoiceSamples
import com.dika.app.voice.VoiceEarcon
import com.dika.app.voice.VoiceModelDownloads
import com.dika.app.voice.VoiceGate
import com.dika.app.voice.VoiceSamples
import com.dika.app.voice.outcomePhrases
import com.dika.voice.core.RemoteConnection
import com.dika.voice.core.RemoteConnectionProvider
import com.dika.voice.core.VoiceConfigSource
import com.dika.voice.core.VoiceSettingsRepository
import com.dika.voice.asr.AsrTelemetry
import com.dika.voice.input.AudioCapture
import com.dika.voice.input.AutoVoiceDuck
import dagger.Lazy
import com.dika.voice.input.DuckOutcome
import com.dika.voice.input.DuckReply
import com.dika.voice.input.MediaDuck
import com.dika.voice.input.SelfEchoFilter
import com.dika.app.util.appLocalizedContext
import com.dika.voice.tts.SherpaTtsEngine
import com.dika.voice.tts.TtsEngine

import com.dika.voice.tts.TtsModelManager
import com.dika.voice.tts.TtsTelemetry
import com.dika.voice.tts.TtsVoice
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.tts.online.MiniMaxTtsBackend
import com.dika.voice.tts.online.OnlineTtsBackend
import com.dika.voice.tts.online.OnlineTtsFailureKind
import com.dika.voice.tts.online.OnlineTtsFailureNotifier
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.asr.OpenRouterSttClient
import com.dika.voice.tts.online.OpenRouterTtsBackend
import com.dika.voice.tts.online.TtsRouter
import com.dika.voice.tts.online.effectiveTtsSource
import com.dika.app.agent.AgentTools
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.util.AppStrings
import com.dika.app.voice.AppSessionAssets
import com.dika.app.voice.AppSessionAutomation
import com.dika.app.voice.AppSessionCommands
import com.dika.app.voice.AppSessionGate
import com.dika.app.voice.AppSessionNavigation
import com.dika.app.voice.AppSessionOverlay
import com.dika.app.voice.AppSessionStrings
import com.dika.app.voice.AppSessionTelemetry
import com.dika.app.voice.AppSessionTtsPolicy
import com.dika.app.voice.VoiceAutomationResolver
import com.dika.voice.session.SessionAssets
import com.dika.voice.session.SessionAutomation
import com.dika.voice.session.SessionCommands
import com.dika.voice.session.SessionGate
import com.dika.voice.session.SessionNavigation
import com.dika.voice.session.SessionOverlay
import com.dika.voice.session.SessionStrings
import com.dika.voice.session.SessionTtsPolicy
import com.dika.voice.session.VoiceCues
import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceSessionTelemetry
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Named
import javax.inject.Singleton
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.models.ModelLoadGuard
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModels
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.asr.LanguageRoutedAsr
import com.dika.voice.asr.SherpaAsrEngine
import com.dika.voice.core.VoiceGender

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
    fun provideVoiceSettingsRepository(@ApplicationContext ctx: Context): VoiceSettingsRepository =
        VoiceSettingsRepository(voiceSettingsStore(ctx))

    @Provides
    fun provideVoiceConfigSource(repo: VoiceSettingsRepository): VoiceConfigSource = repo

    @Provides @Singleton
    fun provideTtsModelManager(@ApplicationContext ctx: Context, http: OkHttpClient) =
        TtsModelManager(ctx, http)

    @Provides @Singleton
    fun provideAsrModels(@ApplicationContext ctx: Context, http: OkHttpClient): AsrModels =
        AsrModels(ctx, http)

    @Provides @Singleton
    fun provideAsrModelManager(models: AsrModels): AsrModelManager =
        models.vadManager()

    private fun openRouterConnections(connections: LlmConnectionResolver) = RemoteConnectionProvider {
        connections.get(LlmConnectionResolver.ID_OPENROUTER)?.let { RemoteConnection(it.baseUrl, it.apiKey) }
    }

    @Provides @Singleton
    fun provideOpenRouterSttClient(http: OkHttpClient, connections: LlmConnectionResolver): OpenRouterSttClient =
        OpenRouterSttClient(http, openRouterConnections(connections))

    @Provides @Singleton
    fun provideAsrGuard(@ApplicationContext ctx: Context) = ModelLoadGuard(ctx)

    @Named("ttsLoadGuard") @Provides @Singleton
    fun provideTtsLoadGuard(@ApplicationContext ctx: Context): ModelLoadGuard =
        ModelLoadGuard(ctx.getSharedPreferences(ModelLoadGuard.TTS_PREFS_NAME, Context.MODE_PRIVATE))

    // Enabled on every Android SDK so Silero VAD's onset latency never clips the first syllable.
    private const val SPEECH_PRE_ROLL_MS = 400

    // Incremental partial-transcript cadence while speech is in progress. Re-decoding the
    // accumulated segment with the offline recognizer every 500 ms gives the driver live
    // recognition ahead of the VAD segment close without requiring a second streaming model.
    private const val PARTIAL_DECODE_MS = 500

    @Suppress("SpreadOperator") // bridge list-typed telemetry payload into the trace journal's vararg API
    private fun voiceTelemetry() = AsrTelemetry { what, fields ->
        Trace.event(TraceArea.VOICE, what, *fields.toTypedArray())
    }

    @Suppress("SpreadOperator") // bridge list-typed telemetry payload into the trace journal's vararg API
    private fun ttsTelemetry() = TtsTelemetry { what, fields ->
        Trace.event(TraceArea.NET, what, *fields.toTypedArray())
    }

    /**
     * The only event bridged outside the trace: sherpa-onnx answers a request its C++ frontend
     * rejects with `exit(-1)`, which ends the process with no Java throwable, so CrashLog, the
     * uncaught handler and the young-death watchdog all report a clean boot (owner report
     * 2026-12-21: a read-aloud agent reply closing DiKa, `deaths=0`, no bootreport). The pair
     * [BootScribe.noteSpeechBegin] / [BootScribe.noteSpeechDone] leaves an on-disk in-flight stamp
     * instead, which the next start prints into its boot report and uploads.
     */
    private fun speechWatchdog(context: Context) = TtsTelemetry { what, fields ->
        when (what) {
            "speech-begin" -> BootScribe.noteSpeechBegin(
                context,
                fields.firstOrNull { it.first == "chars" }?.second as? Int ?: 0,
                fields.firstOrNull { it.first == "voice" }?.second as? String ?: "-",
            )
            "speech-end" -> BootScribe.noteSpeechDone(context)
            else -> Unit
        }
    }

    /** Direct offline-engine builder, kept as a non-Hilt entry point for the Android 10 head-unit tests. */
    fun provideContinuousAsr(mm: AsrModelManager, guard: ModelLoadGuard): ContinuousAsr =
        SherpaAsrEngine(
            mm,
            loadGuard = guard,
            warmVad = LegacyHeadUnit.isAndroid10,
            preRollMs = SPEECH_PRE_ROLL_MS,
            partialDecodeMs = PARTIAL_DECODE_MS,
            telemetry = voiceTelemetry(),
        )

    @Provides @Singleton
    fun provideContinuousAsr(
        models: AsrModels,
        guard: ModelLoadGuard,
        stt: OpenRouterSttClient,
        voiceSettings: VoiceSettingsRepository,
    ): ContinuousAsr {
        val language = { VoiceLanguage.fromCode(voiceSettings.config.value.language.value) }
        return LanguageRoutedAsr(
            language = language,
            runnable = models::runnableSpec,
            engineFor = { spec ->
                if (spec != null) {
                    provideContinuousAsr(models.manager(spec), guard)
                } else {
                    SherpaAsrEngine(
                        modelManager = models.vadManager(),
                        loadGuard = guard,
                        warmVad = LegacyHeadUnit.isAndroid10,
                        preRollMs = SPEECH_PRE_ROLL_MS,
                        cloudDecode = { samples -> stt.transcribe(samples, SherpaAsrEngine.SAMPLE_RATE, language()) },
                        cloudReady = { stt.lastKnownConfigured },
                        telemetry = voiceTelemetry(),
                    )  // cloud one-shot STT has no partial results; PARTIAL_DECODE_MS is offline-only
                }
            },
        )
    }

    @Provides @Singleton
    fun provideSelectedTtsVoice(voiceSettings: VoiceSettingsRepository): () -> TtsVoice = {
        // An install that never picked a voice gets one that speaks its assistant language.
        val config = voiceSettings.config.value
        val stored = config.offlineVoiceId
        if (stored != null) {
            TtsVoiceCatalog.byId(stored)
        } else {
            TtsVoiceCatalog.defaultFor(VoiceLanguage.fromCode(config.language.value))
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
        @Named("ttsLoadGuard") ttsGuard: ModelLoadGuard,
        voiceSettings: VoiceSettingsRepository,
    ): TtsEngine {
        val offline = SherpaTtsEngine(
            mm,
            selectedVoice = selectedTtsVoice,
            rate = { voiceSettings.config.value.speechRate },
            liveliness = { voiceSettings.config.value.liveliness },
            loadGuard = ttsGuard,
            voiceLanguage = { VoiceLanguage.fromCode(voiceSettings.config.value.language.value) },
            legacyHeadUnit = { LegacyHeadUnit.isAndroid10 },
            telemetry = speechWatchdog(ctx),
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
            backends = buildOnlineBackends(voiceSettings, http, connections, settings),
            selectedSource = {
                val config = voiceSettings.config.value
                val migrated = migrateLegacyTtsSource(config.onlineVoiceSource) { newVal ->
                    Log.i("VoiceModule", "legacy tts_source 'openai' migrated to offline")
                    voiceSettings.setTtsSource(newVal)
                }
                val lang = VoiceLanguage.fromCode(config.language.value)
                effectiveTtsSource(migrated, config.gender, lang)
            },
            selectedGender = { voiceSettings.config.value.gender },
            precachePhrases = {
                val config = voiceSettings.config.value
                val lang = VoiceLanguage.fromCode(config.language.value)
                val persona = AgentPersona.fromId(config.personaId)
                lang.outcomePhrases(persona, config.gender)
            },
            phraseDir = File(ctx.filesDir, "tts_phrases"),
            onOnlineFailure = failureNotifier::onFailure,
            telemetry = ttsTelemetry(),
        )
    }

    private fun buildOnlineBackends(
        voiceSettings: VoiceSettingsRepository,
        http: OkHttpClient,
        connections: LlmConnectionResolver,
        settings: SettingsRepository,
    ): List<OnlineTtsBackend> {
        val onlineVoiceFor: (String) -> (VoiceGender) -> String = { source ->
            { gender ->
                val config = voiceSettings.config.value
                val stored = voiceSettings.onlineVoiceId(OnlineVoiceCatalog.prefKey(source, gender))
                val lang = VoiceLanguage.fromCode(config.language.value)
                (OnlineVoiceCatalog.resolve(source, gender, stored, lang)
                    ?: OnlineVoiceCatalog.defaultVoice(source, gender)).id
            }
        }
        val openRouter = openRouterConnections(connections)
        val prewarmHost = { url: String -> HttpPrewarm.fire(http, url) }
        return listOf(
            OpenRouterTtsBackend(
                id = OnlineVoiceCatalog.GEMINI,
                model = OpenRouterTtsBackend.GEMINI_MODEL,
                voiceFor = onlineVoiceFor(OnlineVoiceCatalog.GEMINI),
                http = http,
                connections = openRouter,
                prewarmHost = prewarmHost,
            ),
            OpenRouterTtsBackend(
                id = OnlineVoiceCatalog.SEED,
                model = OnlineVoiceCatalog.SEED_MODEL,
                voiceFor = onlineVoiceFor(OnlineVoiceCatalog.SEED),
                http = http,
                connections = openRouter,
                prewarmHost = prewarmHost,
            ),
            MiniMaxTtsBackend(
                http = http,
                apiKey = { settings.getString(SettingsRepository.KEY_MINIMAX_TTS_KEY, "") },
                prewarmHost = prewarmHost,
            ),
        )
    }

    @Provides @Singleton
    fun provideVoiceSamples(@ApplicationContext ctx: Context, ttsEngine: TtsEngine): VoiceSamples =
        AssetVoiceSamples(ctx.assets, ttsEngine)

    @Provides @Singleton
    fun provideAgentIdentity(voiceSettings: VoiceSettingsRepository): () -> AgentIdentity = {
        val config = voiceSettings.config.value
        AgentIdentity(
            name = config.agentName.trim(),
            persona = AgentPersona.fromId(config.personaId),
            gender = config.gender,
            language = VoiceLanguage.fromCode(config.language.value),
        )
    }

    @Provides @Singleton
    fun provideAutoVoiceDuck(@ApplicationContext ctx: Context, helper: HelperClient) =
        AutoVoiceDuck(
            setActive = { active ->
                helper.setAutoVoiceActive(active)?.let { reply ->
                    DuckReply(
                        outcome = when (reply.outcome) {
                            HelperBinderProtocol.AUTO_VOICE_APPLIED -> DuckOutcome.APPLIED
                            HelperBinderProtocol.AUTO_VOICE_UNSUPPORTED -> DuckOutcome.UNSUPPORTED
                            else -> DuckOutcome.FAILED
                        },
                        detail = reply.detail,
                    )
                }
            },
            prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE),
        )

    @Provides @Singleton
    fun provideMediaDuck(@ApplicationContext ctx: Context) =
        MediaDuck(
            ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE),
        )

    @Provides @Singleton
    fun provideAudioCapture(@ApplicationContext ctx: Context) =
        AudioCapture(
            ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
            onAecMode = { platform ->
                Trace.event(TraceArea.VOICE, "aec", "mode" to if (platform) "platform" else "software")
            },
        )

    @Provides @Singleton
    fun provideVoiceEarcon() = VoiceEarcon()

    @Provides @Singleton
    fun provideVoiceGate(voiceSettings: VoiceSettingsRepository): VoiceGate = object : VoiceGate {
        // 555 (field 2026-12-20): the voice switch is the driver's choice only. A BootScribe
        // crash-loop strike now gates the automatic paths (pre-warm, wake loop) in their own
        // callers, never this gate — putting it here muted the steering-wheel PTT as well, so a
        // car that the system merely force-stopped a few times answered no key press at all.
        override fun isEnabled(): Boolean = voiceSettings.current().voiceEnabled
        override fun vehicleSnapshot(): DiParsData? = TrackingService.lastData.value
        override fun snapshotAgeMs(): Long? =
            TrackingService.lastDataAtMs.takeIf { it > 0L }?.let { System.currentTimeMillis() - it }
        override fun rangeKm(): Double? = TrackingService.lastRangeKm.value
        override fun ttsEnabled(): Boolean = voiceSettings.current().ttsEnabled
        override fun closeAfterCommand(): Boolean = voiceSettings.current().closeAfterCommand
    }

    @Provides @Singleton
    fun provideSelfEchoFilter() = SelfEchoFilter()

    @Provides
    @Singleton
    fun provideVoiceJournal(@ApplicationContext ctx: Context): VoiceJournal =
        VoiceJournal(File(ctx.filesDir, VoiceJournal.FILE_NAME))

    @Provides
    @Singleton
    fun provideSessionGate(gate: VoiceGate, @ApplicationContext ctx: Context): SessionGate =
        AppSessionGate(gate, ctx)

    @Provides
    @Singleton
    fun provideSessionTtsPolicy(voiceSettings: VoiceSettingsRepository): SessionTtsPolicy =
        AppSessionTtsPolicy(voiceSettings)

    @Provides
    @Singleton
    fun provideSessionStrings(strings: AppStrings): SessionStrings = AppSessionStrings(strings)

    @Provides
    @Singleton
    fun provideSessionOverlay(@ApplicationContext ctx: Context): SessionOverlay = AppSessionOverlay(ctx)

    @Provides
    @Singleton
    fun provideSessionTelemetry(): VoiceSessionTelemetry = AppSessionTelemetry

    @Provides
    @Singleton
    fun provideSessionCommands(dispatcher: ActionDispatcher, gate: VoiceGate): SessionCommands =
        AppSessionCommands(dispatcher, gate)

    @Provides
    @Singleton
    fun provideSessionAutomation(
        resolver: VoiceAutomationResolver,
        engine: AutomationEngine,
        gate: VoiceGate,
    ): SessionAutomation = AppSessionAutomation(resolver, engine, gate)

    @Provides
    @Singleton
    fun provideSessionNavigation(tools: Lazy<AgentTools>, @ApplicationContext ctx: Context): SessionNavigation =
        AppSessionNavigation(tools, ctx)

    @Provides
    @Singleton
    fun provideSessionAssets(
        downloads: Lazy<VoiceModelDownloads>,
        samples: Lazy<VoiceSamples>,
    ): SessionAssets = AppSessionAssets(downloads, samples)

    @Provides
    @Singleton
    fun provideVoiceCues(earcon: VoiceEarcon): VoiceCues = earcon
}
