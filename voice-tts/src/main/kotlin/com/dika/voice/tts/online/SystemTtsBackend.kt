package com.dika.voice.tts.online

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.dika.voice.core.AudioChunk
import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.WavCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The head unit's own TTS engine (Android [TextToSpeech] bound to the system engine, e.g. BYD's
 * built-in voice). Unlike the cloud backends it needs no key and no network: a sentence is
 * rendered to a WAV file and the PCM is played through the same route as Edge/MiniMax. When the
 * unit has no engine, or none that speaks the assistant language, [configured] is false and
 * [TtsRouter] reports the failure once / keeps the offline voice.
 */
class SystemTtsBackend(
    private val speaker: SystemTts,
    private val language: () -> VoiceLanguage = { VoiceLanguage.ZH },
    private val workDir: () -> File,
) : OnlineTtsBackend {

    override val id: String = OnlineVoiceCatalog.SYSTEM

    override suspend fun configured(): Boolean = speaker.voiceIdentity(language()) != null

    override suspend fun voiceIdentity(gender: VoiceGender): String? = speaker.voiceIdentity(language())

    override suspend fun prewarm() {
        runCatching { speaker.voiceIdentity(language()) }
            .onFailure { Log.w(TAG, "system tts warmup failed", it) }
    }

    override suspend fun synthesize(text: String, gender: VoiceGender): AudioChunk =
        withContext(Dispatchers.IO) {
            val dir = workDir()
            dir.mkdirs()
            val file = File(dir, "system-${UUID.randomUUID()}.wav")
            try {
                speaker.synthesizeToFile(text, language(), file)
                WavCodec.decodeWav(file.readBytes())
            } catch (e: IllegalArgumentException) {
                throw IOException("System TTS: unreadable audio from the engine", e)
            } finally {
                file.delete()
            }
        }

    companion object {
        private const val TAG = "SystemTtsBackend"
    }
}

/** The platform TTS engine narrowed to what [SystemTtsBackend] needs, so JVM tests can stand in
 *  for it (Android's TextToSpeech is absent there). */
interface SystemTts {
    /** Engine identity for [language], or null when the unit has no engine or none that speaks
     *  it. Boots the engine lazily; the identity keeps cached phrases tied to its voice. */
    suspend fun voiceIdentity(language: VoiceLanguage): String?

    /** Renders [text] in [language] as a PCM16 WAV file at [target]; throws IOException on failure. */
    suspend fun synthesizeToFile(text: String, language: VoiceLanguage, target: File)
}

/** [SystemTts] over Android's [TextToSpeech], bound to whichever engine the system has selected.
 *  The engine is created on the main thread (its contract), every call is awaited off it, and the
 *  synthesis file lands in app cache and is deleted by [SystemTtsBackend] after decoding. */
class AndroidSystemTts(
    context: Context,
    private val initTimeoutMs: Long = INIT_TIMEOUT_MS,
    private val synthTimeoutMs: Long = SYNTH_TIMEOUT_MS,
) : SystemTts {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var engine: TextToSpeech? = null
    private var pendingInit: CompletableDeferred<TextToSpeech?>? = null
    private var failedAtMs = NEVER
    private val pendingSynth = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    override suspend fun voiceIdentity(language: VoiceLanguage): String? {
        val tts = awaitEngine() ?: return null
        val locale = localeFor(language)
        if (!selectLanguage(tts, language, locale)) return null
        val voice = tts.voice
        return "system|${tts.defaultEngine ?: "-"}|${voice?.name ?: "-"}|${locale.toLanguageTag()}"
    }

    @Suppress("DEPRECATION") // the CharSequence overload is the non-deprecated one since API 21
    override suspend fun synthesizeToFile(text: String, language: VoiceLanguage, target: File) {
        val tts = awaitEngine() ?: throw IOException("System TTS: no engine available")
        if (!selectLanguage(tts, language, localeFor(language))) {
            throw IOException("System TTS: engine '${tts.defaultEngine}' cannot speak ${language.code}")
        }
        val utteranceId = "system-${UUID.randomUUID()}"
        val done = CompletableDeferred<Unit>()
        pendingSynth[utteranceId] = done
        try {
            val result = tts.synthesizeToFile(text as CharSequence, Bundle(), target, utteranceId)
            if (result != TextToSpeech.SUCCESS) throw IOException("System TTS: synthesizeToFile=$result")
            withTimeoutOrNull(synthTimeoutMs) { done.await() }
                ?: throw IOException("System TTS: synthesis timed out")
        } finally {
            pendingSynth.remove(utteranceId)
        }
    }

    private suspend fun awaitEngine(): TextToSpeech? {
        val deferred = synchronized(lock) {
            engine?.let { return it }
            if (SystemClock.elapsedRealtime() - failedAtMs < RETRY_BACKOFF_MS) return null
            pendingInit ?: CompletableDeferred<TextToSpeech?>().also {
                pendingInit = it
                startEngine(it)
            }
        }
        val ready = withTimeoutOrNull(initTimeoutMs) { deferred.await() }
        if (ready == null) {
            Log.w(TAG, "system tts init did not finish in ${initTimeoutMs}ms")
            synchronized(lock) {
                if (pendingInit === deferred) pendingInit = null
                failedAtMs = SystemClock.elapsedRealtime()
            }
        }
        return ready
    }

    private fun startEngine(deferred: CompletableDeferred<TextToSpeech?>) {
        main.post {
            var created: TextToSpeech? = null
            created = try {
                TextToSpeech(appContext) { status -> onInit(status, created, deferred) }
            } catch (e: RuntimeException) {
                Log.w(TAG, "system tts construction failed", e)
                null
            }
            if (created == null) {
                synchronized(lock) {
                    if (pendingInit === deferred) pendingInit = null
                    failedAtMs = SystemClock.elapsedRealtime()
                }
                deferred.complete(null)
            }
        }
    }

    private fun onInit(status: Int, tts: TextToSpeech?, deferred: CompletableDeferred<TextToSpeech?>) {
        if (status == TextToSpeech.SUCCESS && tts != null) {
            tts.setOnUtteranceProgressListener(progressListener)
            synchronized(lock) {
                engine = tts
                pendingInit = null
            }
            deferred.complete(tts)
        } else {
            Log.w(TAG, "system tts init failed: status=$status")
            tts?.let { runCatching { it.shutdown() } }
            synchronized(lock) {
                pendingInit = null
                failedAtMs = SystemClock.elapsedRealtime()
            }
            deferred.complete(null)
        }
    }

    /** The exact tag, else the bare language: engines often ship zh without zh-CN (or vice versa). */
    private fun selectLanguage(tts: TextToSpeech, language: VoiceLanguage, locale: Locale): Boolean =
        tts.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE ||
            tts.setLanguage(Locale(language.code)) >= TextToSpeech.LANG_AVAILABLE

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            utteranceId?.let { pendingSynth.remove(it)?.complete(Unit) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            utteranceId?.let { pendingSynth.remove(it)?.completeExceptionally(IOException("System TTS: synthesis failed")) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            utteranceId?.let {
                pendingSynth.remove(it)?.completeExceptionally(IOException("System TTS: synthesis failed ($errorCode)"))
            }
        }
    }

    private companion object {
        private const val TAG = "AndroidSystemTts"
        private const val INIT_TIMEOUT_MS = 5_000L
        private const val SYNTH_TIMEOUT_MS = 15_000L
        private const val RETRY_BACKOFF_MS = 30_000L
        private val NEVER = Long.MIN_VALUE / 2
    }
}

/** BCP 47 tag of [language] for the platform engine. */
internal fun localeFor(language: VoiceLanguage): Locale = Locale.forLanguageTag(
    when (language) {
        VoiceLanguage.RU -> "ru-RU"
        VoiceLanguage.EN -> "en-US"
        VoiceLanguage.ES -> "es-ES"
        VoiceLanguage.ZH -> "zh-CN"
        VoiceLanguage.PL -> "pl-PL"
        VoiceLanguage.RO -> "ro-RO"
        VoiceLanguage.UK -> "uk-UA"
        VoiceLanguage.KK -> "kk-KZ"
        VoiceLanguage.UZ -> "uz-UZ"
        VoiceLanguage.AR -> "ar-SA"
        VoiceLanguage.DE -> "de-DE"
        VoiceLanguage.TR -> "tr-TR"
    },
)
