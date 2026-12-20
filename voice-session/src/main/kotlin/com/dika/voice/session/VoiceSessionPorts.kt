package com.dika.voice.session

import com.dika.voice.agent.AgentIdentity
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.nlu.VehicleReadings
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Runtime switches and vehicle readings the session needs; implemented in the app over settings/tracking. */
interface SessionGate {
    fun voiceEnabled(): Boolean
    fun ttsEnabled(): Boolean
    fun closeAfterCommand(): Boolean
    fun snapshotAgeMs(): Long?
    fun rangeKm(): Double?
    fun readings(): VehicleReadings?
    fun hasVehicleSnapshot(): Boolean
    fun speedUnknownReason(): String
    fun parkRequiredReason(): String
    fun wakeSuppressed(): Boolean = false
}

/** Whether TTS for [identity] runs offline (controls unit expansion in sanitized speech). */
fun interface SessionTtsPolicy {
    fun offlineTts(identity: AgentIdentity): Boolean
}

/** App-language text keys the session speaks or journals. */
enum class SessionText {
    MODEL_MISSING,
    CLOUD_STT_MISSING,
    THINKING,
    LISTENING,
    JOURNAL_NO_SEGMENT,
    JOURNAL_ECHO,
}

fun interface SessionStrings {
    fun get(text: SessionText): String
}

/** Orb/pill callbacks; implemented in the app over the listening overlay. */
interface SessionOverlay {
    suspend fun show(text: String)
    fun update(text: String)
    fun hide()
    fun showHeard(text: String)
    fun showPartial(text: String) = showHeard(text)
    fun showAnswer(text: String)
    fun clearDialog()

    companion object {
        val NONE = object : SessionOverlay {
            override suspend fun show(text: String) = Unit
            override fun update(text: String) = Unit
            override fun hide() = Unit
            override fun showHeard(text: String) = Unit
            override fun showAnswer(text: String) = Unit
            override fun clearDialog() = Unit
        }
    }
}

/** Trace sink for the session; implemented in the app over the trace journal. */
enum class VoiceTraceArea { USER, VOICE }

interface VoiceSessionTelemetry {
    fun event(
        area: VoiceTraceArea,
        what: String,
        fields: List<Pair<String, Any?>> = emptyList(),
        by: Long? = null,
    ): Long

    fun causedBy(id: Long): CoroutineContext

    companion object {
        val NONE = object : VoiceSessionTelemetry {
            override fun event(
                area: VoiceTraceArea,
                what: String,
                fields: List<Pair<String, Any?>>,
                by: Long?,
            ): Long = 0L

            override fun causedBy(id: Long): CoroutineContext = EmptyCoroutineContext
        }
    }
}

/** Non-spoken feedback cues; implemented in the app by the earcon. */
interface VoiceCues {
    fun ok()
    fun start()
    fun fail()
    fun busy()
    fun off()

    companion object {
        val NONE = object : VoiceCues {
            override fun ok() = Unit
            override fun start() = Unit
            override fun fail() = Unit
            override fun busy() = Unit
            override fun off() = Unit
        }
    }
}

/** One action handed to the vehicle command dispatcher. */
data class SessionAction(
    val command: String,
    val displayName: String,
    val kind: String,
    val payload: String? = null,
)

data class SessionCommandResult(val success: Boolean, val reason: String? = null)

/** Vehicle command dispatch; implemented in the app over ActionDispatcher. */
interface SessionCommands {
    suspend fun dispatch(action: SessionAction): SessionCommandResult
    fun isWindowOpenCommand(command: String): Boolean
    fun isSunroofOpenCommand(command: String): Boolean

    /** Readable journal label of dispatch strings (the protocol string never reaches the journal). */
    fun label(commands: List<String>): String
}

data class SessionAutomationMatch(val ruleId: Long, val ruleName: String)

enum class SessionFireResult { FIRED, CONFIRMING, PARK_REQUIRED, SPEED_UNKNOWN, NOT_FOUND }

/** Automation matching and firing; implemented in the app over the automation stack. */
interface SessionAutomation {
    suspend fun match(transcript: String): SessionAutomationMatch?
    suspend fun fire(ruleId: Long): SessionFireResult
}

data class SessionRouteResult(
    val placeName: String,
    val viaPlace: Boolean,
    val addressMissing: Boolean,
    val error: String?,
)

/** Home/Work routing and navigator discovery; implemented in the app over the agent navigation tools. */
interface SessionNavigation {
    suspend fun routeHomeWork(shortcut: String, go: Boolean): SessionRouteResult
    fun navigatorPackages(): List<String>
    fun hasLaunchEntry(packageName: String): Boolean

    companion object {
        val NONE = object : SessionNavigation {
            override suspend fun routeHomeWork(shortcut: String, go: Boolean) =
                SessionRouteResult("", false, false, "navigation unavailable")

            override fun navigatorPackages(): List<String> = emptyList()
            override fun hasLaunchEntry(packageName: String): Boolean = false
        }
    }
}

/** Side effects tied to model archives and voice samples; implemented in the app. */
interface SessionAssets {
    fun updateOutdatedTts()
    fun stopSamples()
    fun autoProvision(language: VoiceLanguage)

    companion object {
        val NONE = object : SessionAssets {
            override fun updateOutdatedTts() = Unit
            override fun stopSamples() = Unit
            override fun autoProvision(language: VoiceLanguage) = Unit
        }
    }
}
