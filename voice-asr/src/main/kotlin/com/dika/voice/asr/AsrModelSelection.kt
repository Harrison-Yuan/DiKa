package com.dika.voice.asr

/** True when the on-device recognition files are ready on disk: the running ASR model plus the
 *  shared VAD. */
fun recognitionReadyFor(models: AsrModels): Boolean =
    models.manager(models.runnableSpec()).isReady()

/** Downloads the on-device recognition files: the default ASR archive (which also fetches the
 *  shared VAD). */
suspend fun downloadRecognitionFor(
    models: AsrModels,
    onProgress: (AsrModelManager.Phase, Int) -> Unit,
): Result<Unit> = models.manager(AsrModelSpec.DEFAULT).download(onProgress)
