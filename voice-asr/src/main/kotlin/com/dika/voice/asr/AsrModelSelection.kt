package com.dika.voice.asr

import com.dika.voice.core.VoiceLanguage
/**
 * True when the on-device recognition files needed for [language] are ready on disk:
 * the language's ASR model plus shared VAD for offline languages, or just the shared VAD
 * for online-only languages.
 */
fun recognitionReadyFor(language: VoiceLanguage, models: AsrModels): Boolean {
    val spec = models.runnableSpec(language)
    return if (spec != null) models.manager(spec).isReady() else models.vadManager().isVadReady()
}

/**
 * Downloads the on-device recognition files needed for [language]: the language's ASR archive
 * plus shared VAD for offline languages, or only the shared VAD for online-only languages.
 */
suspend fun downloadRecognitionFor(
    language: VoiceLanguage,
    models: AsrModels,
    onProgress: (AsrModelManager.Phase, Int) -> Unit,
): Result<Unit> {
    val spec = AsrModelSpec.forLanguage(language)
    return if (spec != null) {
        models.manager(spec).download(onProgress)
    } else {
        models.vadManager().downloadVad { pct -> onProgress(AsrModelManager.Phase.VAD, pct) }
    }
}
