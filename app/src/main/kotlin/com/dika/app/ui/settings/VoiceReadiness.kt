package com.dika.app.ui.settings

import android.content.ComponentName
import android.content.Context
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import com.dika.app.data.autoservice.AdbVerdict
import com.dika.app.helper.HelperBinderProtocol
import com.dika.app.cluster.SteeringWheelKeyService

/**
 * One prerequisite of the voice loop, listed in the order a press of the steering-wheel key
 * travels through them: the service has to be up, the ADB channel has to answer for any vehicle
 * read or write to work, the accessibility service has to see the key at all, the microphone has
 * to be granted, a model has to be on disk to turn audio into text, and so on.
 *
 * Until now each of these reported from a different screen — ADB from Settings/Service, the
 * overlay grant from the widget page, the models from Assistant -> More, and the native-assistant
 * package state only from the exported diagnostic dump. The assistant tab needs to answer
 * "I pressed the key and nothing happened, why" on one screen, so they are folded into one
 * ordered verdict here.
 */
enum class ReadinessItem {
    SERVICE,
    ADB_CHANNEL,
    KEY_INTERCEPTOR,
    NATIVE_ASSISTANT,
    MICROPHONE,
    OVERLAY,
    RECOGNITION,
    SPEECH,
    AGENT,
}

/**
 * How far [ReadinessItem] is from working.
 *
 * [BLOCKING] stops the loop on that item; the panel names the first one as the reason a press
 * does nothing. [DEGRADED] leaves the loop usable but visibly worse — the distinction matters
 * because a user should not be told "broken" when only the spoken reply is missing. [PENDING]
 * means a probe is still running, so the row must not be read as a failure yet.
 */
enum class ReadinessStatus { READY, PENDING, DEGRADED, BLOCKING }

data class ReadinessRow(val item: ReadinessItem, val status: ReadinessStatus)

/**
 * The aggregated verdict. [blocker] is deliberately the first one in loop order rather than the
 * most recently flipped: a driver reading the panel wants the earliest thing in the chain that
 * breaks, which is also the only one worth fixing first.
 */
data class VoiceReadiness(val rows: List<ReadinessRow>) {
    val blocker: ReadinessRow? get() = rows.firstOrNull { it.status == ReadinessStatus.BLOCKING }
    val pending: List<ReadinessRow> get() = rows.filter { it.status == ReadinessStatus.PENDING }
    val degraded: List<ReadinessRow> get() = rows.filter { it.status == ReadinessStatus.DEGRADED }
}

/** Primitive-only inputs, so the verdict is a pure function [voiceReadiness] that unit tests can pin. */
data class ReadinessInput(
    val serviceRunning: Boolean,
    val adbVerdict: AdbVerdict?,
    val adbChecking: Boolean,
    /** The monitor is still inside its start gate, so a null [adbVerdict] means "not yet", not "broken". */
    val adbGating: Boolean,
    val keyInterceptorLive: Boolean,
    val microphoneGranted: Boolean,
    val overlayGranted: Boolean,
    val nativeAssistantOff: Boolean,
    val recognitionModelMissing: Boolean,
    val speechDetectorMissing: Boolean,
    val ttsVoiceMissing: Boolean,
    val agentConnConfigured: Boolean,
)

/**
 * Folds [input] into the ordered readiness rows.
 *
 * Two judgements are worth their rationale, because both were wrong in earlier drafts:
 *
 * The accessibility service [ReadinessItem.KEY_INTERCEPTOR] is blocking, not degraded. There is
 * no wake word and no on-screen start button, so a key the app never sees means a session that can
 * never begin — the loop has no second entrance.
 *
 * The stock BYD assistant [ReadinessItem.NATIVE_ASSISTANT] is degraded, not blocking. DiKa
 * swallows both edges of the voice keycode, so its own session starts even while the stock
 * assistant is still installed; leaving it on only risks the two answering on the paths DiKa
 * does not claim.
 */
fun voiceReadiness(input: ReadinessInput): VoiceReadiness {
    val rows = mutableListOf<ReadinessRow>()
    // Named rather than an infix `to`: the stdlib pair builder of that name is equally applicable and
    // would win, silently turning the list into List<Any>.
    fun add(item: ReadinessItem, status: ReadinessStatus) { rows += ReadinessRow(item, status) }

    add(ReadinessItem.SERVICE, if (input.serviceRunning) ReadinessStatus.READY else ReadinessStatus.BLOCKING)

    // No verdict yet: a check is in flight, or the monitor is still inside its start gate. Both are
    // PENDING, not BLOCKING — the gate exists precisely because every verdict inside it would be a
    // false alarm, and a driver who just opened the app has done nothing wrong. Only a null verdict
    // with neither signal means the service is stopped, which genuinely blocks the loop.
    add(
        ReadinessItem.ADB_CHANNEL,
        when {
            input.adbVerdict == AdbVerdict.OK -> ReadinessStatus.READY
            input.adbVerdict == null ->
                if (input.adbChecking || input.adbGating) ReadinessStatus.PENDING
                else ReadinessStatus.BLOCKING
            else -> ReadinessStatus.BLOCKING
        },
    )

    add(
        ReadinessItem.KEY_INTERCEPTOR,
        if (input.keyInterceptorLive) ReadinessStatus.READY else ReadinessStatus.BLOCKING,
    )

    add(
        ReadinessItem.NATIVE_ASSISTANT,
        if (input.nativeAssistantOff) ReadinessStatus.READY else ReadinessStatus.DEGRADED,
    )

    add(
        ReadinessItem.MICROPHONE,
        if (input.microphoneGranted) ReadinessStatus.READY else ReadinessStatus.BLOCKING,
    )

    add(
        ReadinessItem.OVERLAY,
        if (input.overlayGranted) ReadinessStatus.READY else ReadinessStatus.DEGRADED,
    )

    // A missing recognizer or VAD means nothing to transcribe with: the phrase table is matched
    // against a transcript, so even an offline language is stuck until the model arrives.
    add(
        ReadinessItem.RECOGNITION,
        if (input.recognitionModelMissing || input.speechDetectorMissing) {
            ReadinessStatus.BLOCKING
        } else {
            ReadinessStatus.READY
        },
    )

    // An offline voice on disk is the fallback of an online reply, not the reply itself: with the
    // online source selected a missing pack costs the no-network case only, so it degrades, never blocks.
    add(
        ReadinessItem.SPEECH,
        if (input.ttsVoiceMissing) ReadinessStatus.DEGRADED else ReadinessStatus.READY,
    )

    // There is no agent switch to be off: the loop is degraded until a key is filled in, and the
    // offline phrase table still drives the car the whole time, so a missing key is never blocking.
    add(
        ReadinessItem.AGENT,
        if (input.agentConnConfigured) ReadinessStatus.READY else ReadinessStatus.DEGRADED,
    )

    return VoiceReadiness(rows)
}

/**
 * True when the steering-wheel key can reach DiKa: our service reports itself connected, or the
 * framework lists it among the bound accessibility services. Either signal counts, mirroring
 * TrackingService.starServiceRunning() — the connected flag alone goes stale across the firmware's
 * force-stop on Android 10, and the framework list alone misses a service that bound but died.
 */
fun keyInterceptorLive(context: Context): Boolean {
    if (SteeringWheelKeyService.isConnected) return true
    return runCatching {
        val ours = ComponentName.unflattenFromString(
            HelperBinderProtocol.ACCESSIBILITY_SERVICE_COMPONENT,
        ) ?: return@runCatching false
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
            as? AccessibilityManager ?: return@runCatching false
        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { ComponentName.unflattenFromString(it.id ?: "") == ours }
    }.getOrDefault(false)
}
