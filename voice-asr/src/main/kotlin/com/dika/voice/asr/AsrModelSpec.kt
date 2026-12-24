package com.dika.voice.asr

/**
 * Which sherpa-onnx offline recognizer family a model feeds: the config block the recognizer is
 * built with, and which files inside the unpacked archive have to be present.
 */
enum class AsrModelKind { SENSE_VOICE, PARAFORMER }

/**
 * On-device speech-recognition model descriptor (sherpa-onnx SenseVoice or Paraformer archive).
 * Each spec unpacks into `filesDir/asr/<dirName>` and shares `filesDir/asr/silero_vad.onnx`.
 *
 * The catalog holds Chinese/English archives: the bilingual Paraformer is the default and
 * SenseVoice is the upgrade once installed on disk.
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
         * Small bilingual Chinese + English archive (74 MB download), the default: it is the tier
         * that fits a head unit which cannot free the space SenseVoice needs, so [runnable] runs
         * it until the better model arrives. Also covers Sichuan / Tianjin / Henan accents.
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

        val ALL: List<AsrModelSpec> = listOf(
            SENSEVOICE_ZH,
            PARAFORMER_ZH_SMALL,
        )

        /** Default recognition model: the bilingual Chinese + English Paraformer archive. */
        val DEFAULT: AsrModelSpec = PARAFORMER_ZH_SMALL

        /** Optional better recogniser, offered as an upgrade once on disk. */
        val UPGRADE: AsrModelSpec = SENSEVOICE_ZH

        fun byId(id: String?): AsrModelSpec? = ALL.firstOrNull { it.id == id }

        /**
         * Recognition model to run given what is ready on disk: the upgrade archive once it is on
         * disk, the smaller default model until then.
         */
        fun runnable(isReady: (AsrModelSpec) -> Boolean): AsrModelSpec =
            // The upgrade is probed first because it beats the default outright. Readiness checks
            // hit the disk, and callers poll them per session, so nothing further is probed once
            // it answers.
            if (isReady(UPGRADE)) UPGRADE else DEFAULT
    }
}
