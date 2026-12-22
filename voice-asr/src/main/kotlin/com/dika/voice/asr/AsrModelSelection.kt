package com.dika.voice.asr

import com.dika.voice.core.VoiceLanguage

/** True when the on-device recognition files needed for [language] are ready on disk: the
 *  language's ASR model plus the shared VAD. */
fun recognitionReadyFor(language: VoiceLanguage, models: AsrModels): Boolean =
    models.manager(models.runnableSpec(language)).isReady()

/** Downloads the on-device recognition files needed for [language]: the language's ASR archive
 *  (which also fetches the shared VAD). */
suspend fun downloadRecognitionFor(
    language: VoiceLanguage,
    models: AsrModels,
    onProgress: (AsrModelManager.Phase, Int) -> Unit,
): Result<Unit> = models.manager(AsrModelSpec.forLanguage(language)).download(onProgress)
