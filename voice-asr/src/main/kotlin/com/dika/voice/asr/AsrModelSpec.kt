package com.dika.voice.asr

import com.dika.voice.core.VoiceLanguage

/**
 * Which sherpa-onnx offline recognizer family a model feeds: the config block the recognizer is
 * built with, and which files inside the unpacked archive have to be present.
 */
enum class AsrModelKind { SENSE_VOICE, PARAFORMER, WHISPER }

/**
 * On-device speech-recognition model descriptor (sherpa-onnx SenseVoice, Paraformer or Whisper
 * archive). Each spec unpacks into `filesDir/asr/<dirName>` and shares
 * `filesDir/asr/silero_vad.onnx`.
 *
 * The catalog holds Chinese/English archives plus one multilingual Whisper archive: the Chinese
 * pair serves zh/en, and Whisper transcribes the other ten languages on the head unit with no
 * cloud key and no network.
 */
@Suppress("LongParameterList")
data class AsrModelSpec(
    val id: String,
    val dirName: String,
    val url: String,
    val archiveBytes: Long,
    val archiveSha256: String?,
    val sizeMb: Int,
    val requiredFreeBytes: Long,
    val kind: AsrModelKind,
) {
    companion object {
        /**
         * Chinese recognition target: SenseVoice-Small int8. Chosen over Paraformer-large because
         * it reads Mandarin plus accents and road noise better at a comparable speed (official RTF
         * 0.10 on a Cortex-A76 core, 0.26 on an A55 pair), and because inverse text normalization
         * turns «二十二度» into "22 度" on the spot, which is what a phrase table and the number
         * slots need. The upstream archive is int8-only, so it is pulled from k2-fsa as it stands.
         * It covers English too, which is why it is also the English upgrade target.
         */
        val SENSEVOICE_ZH = AsrModelSpec(
            id = "sensevoice-zh",
            dirName = "sensevoice-zh",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
            archiveBytes = 163_002_883L,
            archiveSha256 = null,
            sizeMb = 155,
            requiredFreeBytes = 520L * 1024 * 1024,
            kind = AsrModelKind.SENSE_VOICE,
        )

        /**
         * Small bilingual Chinese + English archive (74 MB download), the default for both interface
         * languages: it is the tier that fits a head unit which cannot free the space SenseVoice
         * needs, so [runnableForLanguage] runs it until the better model arrives. Also covers
         * Sichuan / Tianjin / Henan accents.
         */
        val PARAFORMER_ZH_SMALL = AsrModelSpec(
            id = "paraformer-zh-small",
            dirName = "paraformer-zh-small",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
            archiveBytes = 77_920_048L,
            archiveSha256 = null,
            sizeMb = 74,
            requiredFreeBytes = 190L * 1024 * 1024,
            kind = AsrModelKind.PARAFORMER,
        )

        /**
         * Multilingual Whisper tiny (int8, ~103 MB of weights, 111 MB archive): the local
         * recogniser for the ten languages that have no Chinese/English sherpa archive. It runs
         * the encoder and decoder with the active assistant language code, so every language
         * outside zh/en is transcribed on the head unit without a cloud key.
         */
        val WHISPER_MULTILINGUAL = AsrModelSpec(
            id = "whisper-tiny",
            dirName = "whisper-tiny",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-whisper-tiny.tar.bz2",
            archiveBytes = 116_204_861L,
            archiveSha256 = null,
            sizeMb = 111,
            requiredFreeBytes = 350L * 1024 * 1024,
            kind = AsrModelKind.WHISPER,
        )

        val ALL: List<AsrModelSpec> = listOf(
            SENSEVOICE_ZH,
            PARAFORMER_ZH_SMALL,
            WHISPER_MULTILINGUAL,
        )

        fun byId(id: String?): AsrModelSpec? = ALL.firstOrNull { it.id == id }

        /**
         * Target recognition model for [language]. English gets the same bilingual Chinese + English
         * archive as Chinese: one 74 MB model serves both interface languages, which beats shipping
         * a second archive. Every other language uses the multilingual Whisper archive.
         */
        fun forLanguage(language: VoiceLanguage): AsrModelSpec = when (language) {
            VoiceLanguage.ZH, VoiceLanguage.EN -> PARAFORMER_ZH_SMALL
            else -> WHISPER_MULTILINGUAL
        }

        /**
         * The better recogniser for [language], offered as an upgrade rather than the default: it is
         * twice the download and needs twice the free space, which a head unit should not have to
         * give up before it can answer its first command. SenseVoice hears English as well, so the
         * English upgrade target is the same archive.
         */
        fun upgradeForLanguage(language: VoiceLanguage): AsrModelSpec? = when (language) {
            VoiceLanguage.ZH, VoiceLanguage.EN -> SENSEVOICE_ZH
            else -> null
        }

        /**
         * Recognition model to run for [language] given what is ready on disk: the upgrade archive
         * once it is on disk, the smaller target model until then.
         */
        fun runnableForLanguage(
            language: VoiceLanguage,
            isReady: (AsrModelSpec) -> Boolean,
        ): AsrModelSpec {
            val target = forLanguage(language)
            // The upgrade is probed first because it beats the default outright. Readiness checks
            // hit the disk, and callers poll them per session, so nothing further is probed once
            // one of the two answers.
            val upgrade = upgradeForLanguage(language)
            return if (upgrade != null && isReady(upgrade)) upgrade else target
        }
    }
}
