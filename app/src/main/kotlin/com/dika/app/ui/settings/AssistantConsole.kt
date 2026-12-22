package com.dika.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import com.dika.app.R
import com.dika.app.ui.theme.BydTheme
import com.dika.voice.session.VoiceJournalEntry
import com.dika.voice.core.VoiceState

/**
 * The readiness block of the assistant console: one line saying whether the voice loop works, and
 * the prerequisites in the order a steering-wheel key press travels through them.
 *
 * This is the answer to "I pressed the button and nothing happened". Before it, the nine things that
 * decision depends on were readable from five different screens, and one of them — whether the stock
 * BYD assistant is actually still installed and enabled — was only in the exported diagnostic dump.
 */
@Composable
internal fun VoiceReadinessPanel(
    readiness: VoiceReadiness,
    onFix: (ReadinessItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReadinessHeadline(readiness)
        TrafficCardGrid(readiness.rows.map { row ->
            val texts = gateTexts(row.item)
            TrafficCardSpec(
                title = stringResource(texts.titleRes),
                statusText = stringResource(
                    if (row.status == ReadinessStatus.READY) texts.okRes else texts.badRes,
                ),
                tone = toneOf(row.status),
                actionLabel = if (row.status == ReadinessStatus.READY) {
                    null
                } else {
                    stringResource(texts.actionRes)
                },
                onClick = if (row.status == ReadinessStatus.READY) null else {
                    { onFix(row.item) }
                },
            )
        })
    }
}

@Composable
private fun ReadinessHeadline(readiness: VoiceReadiness) {
    val colors = BydTheme.colors
    val blocker = readiness.blocker
    val (text, tint) = when {
        blocker != null -> stringResource(
            R.string.assistant_console_blocked,
            stringResource(gateTexts(blocker.item).titleRes),
        ) to colors.socRed
        readiness.pending.isNotEmpty() ->
            stringResource(R.string.assistant_console_pending) to colors.textSecondary
        readiness.degraded.isNotEmpty() -> stringResource(
            R.string.assistant_console_degraded,
            readiness.degraded.size,
        ) to colors.accentOrange
        else -> stringResource(R.string.assistant_console_ready) to colors.accentGreen
    }
    val dot = when {
        blocker != null -> colors.socRed
        readiness.degraded.isNotEmpty() || readiness.pending.isNotEmpty() -> colors.accentOrange
        else -> colors.accentGreen
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.navyMid)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            color = tint,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 21.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun toneOf(status: ReadinessStatus): TrafficTone = when (status) {
    ReadinessStatus.READY -> TrafficTone.OK
    ReadinessStatus.PENDING -> TrafficTone.WARN
    ReadinessStatus.DEGRADED -> TrafficTone.WARN
    ReadinessStatus.BLOCKING -> TrafficTone.BLOCKED
}

private data class GateTexts(
    @StringRes val titleRes: Int,
    @StringRes val okRes: Int,
    @StringRes val badRes: Int,
    @StringRes val actionRes: Int,
)

/**
 * Per-item wording. Verbs match what the tile actually does: [R.string.settings_status_action_repair]
 * re-asserts a framework binding, [R.string.settings_lang_action_download] pulls a model, and
 * [R.string.settings_status_action_allow] opens a system grant screen — a single generic "fix" verb
 * would hide which of those the driver is about to hit.
 */
private fun gateTexts(item: ReadinessItem): GateTexts = when (item) {
    ReadinessItem.SERVICE -> GateTexts(
        R.string.settings_status_srv_tracking,
        R.string.settings_status_on,
        R.string.settings_status_off,
        R.string.settings_status_action_start,
    )
    ReadinessItem.ADB_CHANNEL -> GateTexts(
        R.string.settings_status_srv_adb,
        R.string.settings_status_connected,
        R.string.settings_status_off,
        R.string.settings_status_action_check,
    )
    ReadinessItem.KEY_INTERCEPTOR -> GateTexts(
        R.string.assistant_gate_key,
        R.string.assistant_gate_st_live,
        R.string.assistant_gate_st_dead,
        R.string.settings_status_action_repair,
    )
    ReadinessItem.NATIVE_ASSISTANT -> GateTexts(
        R.string.assistant_gate_native,
        R.string.assistant_gate_st_off,
        R.string.assistant_gate_st_still_on,
        R.string.assistant_gate_action_open,
    )
    ReadinessItem.MICROPHONE -> GateTexts(
        R.string.assistant_gate_mic,
        R.string.assistant_gate_st_granted,
        R.string.settings_status_needs_permission,
        R.string.settings_status_action_allow,
    )
    ReadinessItem.OVERLAY -> GateTexts(
        R.string.settings_status_srv_widget,
        R.string.assistant_gate_st_granted,
        R.string.settings_status_needs_permission,
        R.string.settings_status_action_allow,
    )
    ReadinessItem.RECOGNITION -> GateTexts(
        R.string.assistant_gate_asr,
        R.string.assistant_gate_st_downloaded,
        R.string.assistant_gate_st_missing,
        R.string.settings_lang_action_download,
    )
    ReadinessItem.SPEECH -> GateTexts(
        R.string.assistant_gate_tts,
        R.string.assistant_gate_st_downloaded,
        R.string.assistant_gate_st_missing,
        R.string.settings_lang_action_download,
    )
    ReadinessItem.AGENT -> GateTexts(
        R.string.assistant_gate_agent,
        R.string.assistant_gate_st_configured,
        R.string.assistant_gate_st_no_key,
        R.string.settings_status_action_configure,
    )
}

/**
 * The last round, and what the loop is doing right now.
 *
 * [VoiceController] has published each utterance's terminal verdict all along, but nothing on screen
 * ever read it: the floating widget subscribes to the session-open flag alone. So "did it understand
 * me" was answerable only by listening for a beep or by digging through the journal screen. This card
 * is where that state finally lands, and it doubles as the entrance to teaching the assistant a
 * phrase it got wrong.
 */
@Composable
internal fun RecentRoundCard(
    live: VoiceState,
    lastRound: VoiceJournalEntry?,
    onTeach: (String) -> Unit,
    onOpenJournal: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    val liveLabel = when (live) {
        VoiceState.Listening -> stringResource(R.string.voice_listening)
        VoiceState.Thinking -> stringResource(R.string.voice_thinking)
        else -> null
    }
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.assistant_round_title),
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (liveLabel != null) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(colors.accentGreen),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = liveLabel,
                        color = colors.accentGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            val entry = lastRound
            if (entry == null || entry.transcript.isBlank()) {
                Text(
                    text = stringResource(R.string.assistant_round_none),
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            } else {
                RoundLine(stringResource(R.string.assistant_round_heard), entry.transcript)
                val outcome = entry.outcome
                RoundLine(
                    stringResource(R.string.assistant_round_result),
                    stringResource(
                        when (outcome) {
                            VoiceJournalEntry.Outcome.OK -> R.string.assistant_round_ok
                            VoiceJournalEntry.Outcome.BLOCKED -> R.string.assistant_round_blocked
                            VoiceJournalEntry.Outcome.NOT_UNDERSTOOD -> R.string.assistant_round_not_understood
                            VoiceJournalEntry.Outcome.ERROR -> R.string.assistant_round_error
                        },
                    ) + " · " + stringResource(routeLabelRes(entry.route)),
                )
                entry.answer?.takeIf { it.isNotBlank() }?.let {
                    RoundLine(stringResource(R.string.assistant_round_answer), it)
                }
                if (outcome != VoiceJournalEntry.Outcome.OK) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { onTeach(entry.transcript) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.assistant_round_teach),
                                color = colors.brand,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (onOpenJournal != null) {
                            TextButton(
                                onClick = onOpenJournal,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    stringResource(R.string.settings_voice_journal_entry_title),
                                    color = colors.textSecondary,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundLine(label: String, value: String) {
    val colors = BydTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = colors.textMuted,
            fontSize = 13.sp,
            modifier = Modifier.width(56.dp),
        )
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@StringRes
private fun routeLabelRes(route: VoiceJournalEntry.Route): Int = when (route) {
    VoiceJournalEntry.Route.NLU -> R.string.assistant_round_route_nlu
    VoiceJournalEntry.Route.AUTOMATION -> R.string.assistant_round_route_automation
    VoiceJournalEntry.Route.AGENT -> R.string.assistant_round_route_agent
    VoiceJournalEntry.Route.REFUSED -> R.string.assistant_round_route_refused
}
