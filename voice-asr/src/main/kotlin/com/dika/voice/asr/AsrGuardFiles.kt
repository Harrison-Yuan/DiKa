package com.dika.voice.asr

import com.dika.voice.models.ModelGuardRecovery
import com.dika.voice.models.ModelIntegrity

/** [ModelGuardRecovery.Files] for an ASR recognizer: the shared VAD is kept unless it is bad too. */
fun asrGuardFiles(manager: AsrModelManager): ModelGuardRecovery.Files = object : ModelGuardRecovery.Files {
    override suspend fun verifyIntegrity() = manager.verifyIntegrity()
    override fun unverifiedKeptBefore() = manager.unverifiedKeptBefore()
    override suspend fun markUnverifiedKept() = manager.markUnverifiedKept()
    override suspend fun delete() {
        // Keep the shared VAD intact for other languages when only the recognition model failed.
        val vadIntact = manager.verifyVadIntegrity() == ModelIntegrity.INTACT
        manager.delete()
        if (!vadIntact) manager.deleteVad()
    }
}

/** [ModelGuardRecovery.Files] for online voice languages that load only the shared silero VAD. */
fun asrVadGuardFiles(manager: AsrModelManager): ModelGuardRecovery.Files = object : ModelGuardRecovery.Files {
    override suspend fun verifyIntegrity() = manager.verifyVadIntegrity()
    override fun unverifiedKeptBefore() = manager.vadUnverifiedKeptBefore()
    override suspend fun markUnverifiedKept() = manager.markVadUnverifiedKept()
    override suspend fun delete() = manager.deleteVad()
}
