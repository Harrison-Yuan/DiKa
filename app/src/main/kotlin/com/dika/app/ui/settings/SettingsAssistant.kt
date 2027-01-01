@file:Suppress("TooManyFunctions") // the assistant console and its cards

package com.dika.app.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dika.app.R
import com.dika.app.agent.CheckStatus
import com.dika.voice.agent.DriverMemory
import com.dika.app.agent.LlmConnectionResolver
import com.dika.voice.input.DEFAULT_VOICE_KEYCODE
import com.dika.app.cluster.SteeringWheelKeyService
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.service.TrackingService
import com.dika.app.ui.openOverlayPermissionOrToast
import com.dika.app.ui.components.AppAlertDialog
import com.dika.app.ui.components.BydModalHeader
import com.dika.app.ui.components.BydPrimaryButton
import com.dika.app.ui.components.BydSecondaryButton
import com.dika.app.ui.components.BydSegmentedChip
import com.dika.app.ui.components.bydSwitchColors
import com.dika.app.ui.theme.BydTheme
import com.dika.voice.agent.AgentPersona

import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.core.VoiceLanguage
import com.dika.app.ui.onlineSourceUi
import com.dika.voice.core.VoiceGender

private enum class AssistantPage { MAIN, LANGUAGE, CONNECTION, VOICE, BUTTON, NATIVE }

private const val ASSISTANT_INTRO_PREFS = "assistant_setup"
private const val KEY_DEEPSEEK_INTRO_DISMISSED = "deepseek_intro_dismissed"

internal fun isDeepSeekIntroDismissed(context: Context): Boolean =
    context.getSharedPreferences(ASSISTANT_INTRO_PREFS, Context.MODE_PRIVATE)
        .getBoolean(KEY_DEEPSEEK_INTRO_DISMISSED, false)

internal fun dismissDeepSeekIntro(context: Context) {
    context.getSharedPreferences(ASSISTANT_INTRO_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(KEY_DEEPSEEK_INTRO_DISMISSED, true).apply()
}

internal fun shouldShowDeepSeekIntro(agentConnConfigured: Boolean, dismissed: Boolean): Boolean =
    !agentConnConfigured && !dismissed

private data class KeyPillSpec(
    val icon: ImageVector,
    val iconTint: Color,
    val text: String,
    val textColor: Color,
)

private fun primaryKeyBlank(state: SettingsUiState, primaryId: String): Boolean = when (primaryId) {
    LlmConnectionResolver.ID_CUSTOM -> state.customApiKey.isBlank()
    else -> state.openRouterApiKey.isBlank()
}

@Composable
internal fun VoiceSettingsContent(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    console: AssistantConsoleViewModel,
    onNavigateToVoiceJournal: () -> Unit,
    onNavigateToAgentChat: () -> Unit,
    onTeach: (String) -> Unit = {},
    paneScrollState: ScrollState? = null,
) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(AssistantPage.MAIN) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    var deepSeekIntroDismissed by remember { mutableStateOf(isDeepSeekIntroDismissed(context)) }
    var connectionKeyRequest by remember { mutableStateOf(false) }

    val openPage: (AssistantPage) -> Unit = { target ->
        if (target != AssistantPage.CONNECTION) connectionKeyRequest = false
        if (page != target) {
            Trace.event(TraceArea.USER, "assistant_page", "page" to target.name)
            page = target
        }
    }

    LaunchedEffect(page) {
        paneScrollState?.scrollTo(0)
    }

    BackHandler(enabled = page != AssistantPage.MAIN) {
        openPage(AssistantPage.MAIN)
    }

    // RECORD_AUDIO permission flow for the main assistant switch.
    var pendingVoiceEnable by remember { mutableStateOf(false) }
    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && pendingVoiceEnable) {
            viewModel.setVoiceEnabled(true)
        }
        pendingVoiceEnable = false
        console.refresh()
    }

    val toggleAssistant: (Boolean) -> Unit = { on ->
        Trace.event(TraceArea.USER, "assistant_switch", "on" to on)
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (on && !hasPerm) {
            pendingVoiceEnable = true
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            viewModel.setVoiceEnabled(on)
        }
    }

    // The console's inputs are collected here rather than read inside the view model, so that the
    // panel recomposes the moment a service comes up or a verdict lands.
    val serviceRunning by TrackingService.isRunning.collectAsStateWithLifecycle()
    val adbVerdict by console.adbVerdict.collectAsStateWithLifecycle()
    val adbChecking by console.adbChecking.collectAsStateWithLifecycle()
    val adbGating by console.adbGating.collectAsStateWithLifecycle()
    val probes by console.probes.collectAsStateWithLifecycle()
    val a11yConnected by SteeringWheelKeyService.connected.collectAsStateWithLifecycle()
    val voiceUi by console.voiceState.collectAsStateWithLifecycle()
    val lastRound by console.lastRound.collectAsStateWithLifecycle()
    val keyLive = a11yConnected || probes.keyInterceptorLive
    val readiness = console.readinessOf(
        state = state,
        serviceRunning = serviceRunning,
        adb = AdbProbe(
            verdict = adbVerdict,
            checking = adbChecking,
            gating = adbGating,
        ),
        keyInterceptorLive = keyLive,
        probes = probes,
    )

    when (page) {
        AssistantPage.MAIN -> {
            if (shouldShowDeepSeekIntro(state.agentConnConfigured, deepSeekIntroDismissed)) {
                DeepSeekIntroCard(
                    onConnect = {
                        Trace.event(TraceArea.USER, "assistant_deepseek_intro", "action" to "connect")
                        dismissDeepSeekIntro(context)
                        deepSeekIntroDismissed = true
                        connectionKeyRequest = true
                        openPage(AssistantPage.CONNECTION)
                    },
                    onLater = {
                        Trace.event(TraceArea.USER, "assistant_deepseek_intro", "action" to "later")
                        dismissDeepSeekIntro(context)
                        deepSeekIntroDismissed = true
                    },
                )
            }
            VoiceReadinessPanel(
                readiness = readiness,
                onFix = { item ->
                    when (item) {
                        ReadinessItem.SERVICE -> TrackingService.start(context, "assistant-console")
                        ReadinessItem.ADB_CHANNEL -> console.recheckAdb()
                        ReadinessItem.KEY_INTERCEPTOR -> console.repairKeyInterceptor()
                        ReadinessItem.NATIVE_ASSISTANT -> openPage(AssistantPage.NATIVE)
                        ReadinessItem.MICROPHONE ->
                            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        ReadinessItem.OVERLAY -> context.openOverlayPermissionOrToast()
                        ReadinessItem.RECOGNITION, ReadinessItem.SPEECH ->
                            openPage(AssistantPage.LANGUAGE)
                        ReadinessItem.AGENT -> openPage(AssistantPage.CONNECTION)
                    }
                },
            )
            AssistantStatusCard(
                state = state,
                onToggleAssistant = toggleAssistant,
                onOpenPage = openPage,
            )
            RecentRoundCard(
                live = voiceUi,
                lastRound = lastRound,
                onTeach = onTeach,
                onOpenJournal = if (state.engineeringToolsVisible) onNavigateToVoiceJournal else null,
            )
            AdvancedEntryRow(
                opened = advancedOpen,
                onToggle = { advancedOpen = !advancedOpen },
            )
            if (advancedOpen) {
                AssistantMoreContent(
                    state = state,
                    viewModel = viewModel,
                    onNavigateToVoiceJournal = onNavigateToVoiceJournal,
                    onNavigateToAgentChat = onNavigateToAgentChat,
                )
                SectionHeader(text = stringResource(R.string.settings_assistant_persona_header))
                AssistantPersonaAndMemory(state = state, viewModel = viewModel)
            }
        }
        AssistantPage.LANGUAGE -> AssistantLanguagePage(
            state = state,
            viewModel = viewModel,
            onBack = { openPage(AssistantPage.MAIN) },
            onOpenConnection = { openPage(AssistantPage.CONNECTION) },
        )
        AssistantPage.CONNECTION -> AssistantConnectionPage(
            state = state,
            viewModel = viewModel,
            startWithKeyForm = connectionKeyRequest,
            onBack = {
                connectionKeyRequest = false
                openPage(AssistantPage.MAIN)
            },
        )
        AssistantPage.VOICE -> AssistantVoicePage(
            state = state,
            viewModel = viewModel,
            onBack = { openPage(AssistantPage.MAIN) },
        )
        AssistantPage.BUTTON -> AssistantButtonPage(
            state = state,
            viewModel = viewModel,
            onBack = { openPage(AssistantPage.MAIN) },
        )
        AssistantPage.NATIVE -> NativeAssistantPage(
            state = state,
            viewModel = viewModel,
            onBack = { openPage(AssistantPage.MAIN) },
        )
    }
}

@Composable
private fun DeepSeekIntroCard(onConnect: () -> Unit, onLater: () -> Unit) {
    val colors = BydTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardSurfaceElevated,
        border = BorderStroke(1.5.dp, colors.brand.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.assistant_deepseek_intro_title),
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.assistant_deepseek_intro_body),
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            BydPrimaryButton(
                text = stringResource(R.string.assistant_deepseek_intro_connect),
                onClick = onConnect,
                modifier = Modifier.fillMaxWidth(),
            )
            BydSecondaryButton(
                text = stringResource(R.string.assistant_deepseek_intro_later),
                onClick = onLater,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The collapsed-by-default gate to everything that is configuration rather than operation: model
 * downloads, the spoken-voice picker, debugging, persona and memory. Left open across a visit to a
 * sub-page, so coming back from a model download does not fold the section the driver was reading.
 */
@Composable
private fun AdvancedEntryRow(opened: Boolean, onToggle: () -> Unit) {
    val colors = BydTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.cardSurfaceElevated)
            .clickable(onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.assistant_advanced_header),
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.assistant_advanced_hint),
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 17.sp,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier
                .size(24.dp)
                .rotate(if (opened) 90f else 0f),
        )
    }
}

@Composable
internal fun AssistantBackRow(onBack: () -> Unit) {
    val colors = BydTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onBack)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = stringResource(R.string.settings_section_voice_agent),
            color = colors.textSecondary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun AssistantStatusCard(
    state: SettingsUiState,
    onToggleAssistant: (Boolean) -> Unit,
    onOpenPage: (AssistantPage) -> Unit,
) {
    val colors = BydTheme.colors
    val borderColor = if (state.voiceEnabled) colors.brand.copy(alpha = 0.3f) else colors.cardBorder
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardSurfaceElevated,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onToggleAssistant(!state.voiceEnabled) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (state.voiceEnabled) colors.brand else colors.textMuted),
                )
                Text(
                    text = stringResource(
                        if (state.voiceEnabled) R.string.settings_assistant_status_on
                        else R.string.settings_assistant_status_off,
                    ),
                    color = colors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.voiceEnabled,
                    onCheckedChange = onToggleAssistant,
                    colors = bydSwitchColors(),
                )
            }

            AssistantKeyStatusPill(
                state = state,
                onClick = { onOpenPage(AssistantPage.CONNECTION) },
            )

            AssistantSummaryTiles(
                state = state,
                onOpenPage = onOpenPage,
            )
        }
    }
}

@Composable
private fun AssistantKeyStatusPill(
    state: SettingsUiState,
    onClick: () -> Unit,
) {
    val colors = BydTheme.colors
    val locale = activeLocale()
    val primaryId = state.primaryConn.ifBlank { LlmConnectionResolver.ID_OPENROUTER }
    val pill = if (!state.agentConnConfigured) {
        KeyPillSpec(
            icon = Icons.Outlined.CloudOff,
            iconTint = colors.textSecondary,
            text = stringResource(R.string.settings_assistant_works_offline),
            textColor = colors.textSecondary,
        )
    } else if (primaryKeyBlank(state, primaryId)) {
        // A skipped key step must not read as "not checked": there is nothing to check yet.
        KeyPillSpec(
            icon = Icons.Outlined.ErrorOutline,
            iconTint = colors.socYellow,
            text = stringResource(R.string.settings_conn_key_not_set),
            textColor = colors.socYellow,
        )
    } else {
        val status = state.connChecks[primaryId] ?: CheckStatus.Unchecked
        when (val line = KeyCheckLine.of(status, locale = locale)) {
            is KeyCheckLine.Today -> KeyPillSpec(
                icon = Icons.Outlined.CheckCircle,
                iconTint = colors.accentGreen,
                text = stringResource(R.string.settings_assistant_key_checked_today, line.time),
                textColor = colors.textSecondary,
            )
            is KeyCheckLine.OnDate -> KeyPillSpec(
                icon = Icons.Outlined.CheckCircle,
                iconTint = colors.accentGreen,
                text = stringResource(R.string.settings_assistant_key_checked_date, line.date),
                textColor = colors.textSecondary,
            )
            KeyCheckLine.Failed -> KeyPillSpec(
                icon = Icons.Outlined.ErrorOutline,
                iconTint = colors.socYellow,
                text = stringResource(R.string.settings_assistant_key_failed),
                textColor = colors.socYellow,
            )
            KeyCheckLine.Unchecked -> KeyPillSpec(
                icon = Icons.Outlined.Info,
                iconTint = colors.textMuted,
                text = stringResource(R.string.settings_assistant_key_unchecked),
                textColor = colors.textSecondary,
            )
        }
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = colors.navyMid,
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = pill.icon,
                contentDescription = null,
                tint = pill.iconTint,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = pill.text,
                color = pill.textColor,
                fontSize = 14.sp,
                lineHeight = 19.sp,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun AssistantSummaryTiles(
    state: SettingsUiState,
    onOpenPage: (AssistantPage) -> Unit,
) {
    val primaryId = state.primaryConn.ifBlank { LlmConnectionResolver.ID_OPENROUTER }
    val connValue = if (state.agentConnConfigured) {
        when (primaryId) {
            LlmConnectionResolver.ID_CUSTOM -> state.customName.ifBlank {
                stringResource(R.string.settings_conn_custom_title)
            }
            else -> "DeepSeek"
        }
    } else {
        stringResource(R.string.settings_assistant_tile_offline)
    }
    val connSecondLine = if (state.agentConnConfigured) {
        when (primaryId) {
            LlmConnectionResolver.ID_CUSTOM -> state.customModel.ifBlank { null }
            else -> state.openRouterModelName.ifBlank { state.openRouterModel }.ifBlank { null }
        }
    } else {
        null
    }

    val voiceLanguage = VoiceLanguage.fromCode(state.voiceLanguage)
    val langSecondLine = stringResource(R.string.settings_assistant_lang_offline_and_online)

    val (voiceValue, voiceSecondLine) = if (!state.ttsEnabled) {
        stringResource(R.string.settings_assistant_voice_off) to null
    } else {
        val online = onlineSourceUi(state.ttsSource)
        if (online != null) {
            stringResource(online.titleRes) to stringResource(R.string.settings_assistant_voice_online_sub)
        } else {
            val offlineVoice = TtsVoiceCatalog.byId(state.ttsVoice)
            stringResource(offlineVoice.labelRes, offlineVoice.speakerId) to
                stringResource(R.string.settings_assistant_voice_offline_sub)
        }
    }

    val buttonValue = steeringButtonLabel(
        if (state.voiceKeycode == 0) DEFAULT_VOICE_KEYCODE else state.voiceKeycode,
    )

    val langTile: @Composable (Modifier) -> Unit = { mod ->
        AssistantTile(
            label = stringResource(R.string.setup_step_language),
            value = voiceLanguage.nativeName,
            secondLine = langSecondLine,
            onClick = { onOpenPage(AssistantPage.LANGUAGE) },
            modifier = mod,
        )
    }
    val connTile: @Composable (Modifier) -> Unit = { mod ->
        AssistantTile(
            label = stringResource(R.string.setup_step_connection),
            value = connValue,
            secondLine = connSecondLine,
            onClick = { onOpenPage(AssistantPage.CONNECTION) },
            modifier = mod,
        )
    }
    val voiceTile: @Composable (Modifier) -> Unit = { mod ->
        AssistantTile(
            label = stringResource(R.string.setup_step_voice),
            value = voiceValue,
            secondLine = voiceSecondLine,
            onClick = { onOpenPage(AssistantPage.VOICE) },
            modifier = mod,
        )
    }
    val buttonTile: @Composable (Modifier) -> Unit = { mod ->
        AssistantTile(
            label = stringResource(R.string.setup_step_button),
            value = buttonValue,
            secondLine = null,
            onClick = { onOpenPage(AssistantPage.BUTTON) },
            modifier = mod,
        )
    }

    val wrapTiles = LocalDensity.current.fontScale >= 1.25f
    if (!wrapTiles) {
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            langTile(Modifier.weight(1f).fillMaxHeight())
            connTile(Modifier.weight(1f).fillMaxHeight())
            voiceTile(Modifier.weight(1f).fillMaxHeight())
            buttonTile(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                langTile(Modifier.weight(1f).fillMaxHeight())
                connTile(Modifier.weight(1f).fillMaxHeight())
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                voiceTile(Modifier.weight(1f).fillMaxHeight())
                buttonTile(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun AssistantTile(
    label: String,
    value: String,
    secondLine: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.navyMid,
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = modifier
            .heightIn(min = 88.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                color = colors.textMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!secondLine.isNullOrBlank()) {
                Text(
                    text = secondLine,
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.weight(1f, fill = true))
            Text(
                text = stringResource(R.string.settings_assistant_tile_change),
                color = colors.brand,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantPersonaAndMemory(state: SettingsUiState, viewModel: SettingsViewModel) {
    val colors = BydTheme.colors
    var memoryDialog by remember { mutableStateOf<DriverMemoryDialogState?>(null) }
    val hasMemory = state.agentMemorySlots.isNotEmpty() ||
        state.agentMemoryEntries.isNotEmpty() ||
        state.agentMemoryFacts.isNotEmpty()
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsTextField(
                label = stringResource(R.string.settings_agent_name_label),
                value = state.agentName,
                onValueChange = { viewModel.setAgentName(it) },
                keyboardType = KeyboardType.Text,
            )
            SettingHint(stringResource(R.string.settings_agent_name_hint))
            // 改名就是改唤醒词，所以这个输入框要说清楚当前生效的词，以及名字为什么没被采用。
            if (state.wakeWordModelReady) WakePhraseNote(state)
            SettingDivider()
            LaunchedEffect(Unit) { viewModel.refreshVoicePersonaState() }
            val visiblePersonas = com.dika.app.voice.SeasonalPersonaUnlock.visiblePersonas(
                unlocked = state.seasonalPersonasUnlocked,
                currentPersonaId = state.agentPersona,
            )
            val personaLabelRes = mapOf(
                AgentPersona.SNARKY to R.string.settings_persona_snarky,
                AgentPersona.NAVIGATOR to R.string.settings_persona_navigator,
                AgentPersona.ENGINEER to R.string.settings_persona_engineer,
                AgentPersona.BAD_SANTA to R.string.settings_persona_bad_santa,
                AgentPersona.KIND_REINDEER to R.string.settings_persona_kind_reindeer,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_agent_persona_label),
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    visiblePersonas.forEach { persona ->
                        UnitChip(
                            label = stringResource(personaLabelRes.getValue(persona)),
                            selected = state.agentPersona == persona.id,
                            onClick = { viewModel.setAgentPersona(persona.id) },
                        )
                    }
                }
            }
        }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Facts can appear or vanish while Settings is closed -- reload them on entry.
            LaunchedEffect(Unit) { viewModel.refreshAgentMemory() }
            SettingActionRow(
                title = stringResource(R.string.settings_agent_memory_title),
                description = stringResource(R.string.settings_agent_memory_hint),
                buttonLabel = stringResource(R.string.settings_agent_memory_add),
                onClick = { memoryDialog = DriverMemoryDialogState.Add() },
                enabled = true,
                secondButtonLabel = stringResource(R.string.settings_agent_memory_forget_all),
                onSecondClick = { viewModel.forgetAgentMemory() },
                secondButtonEnabled = hasMemory,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DriverMemory.Slot.entries.forEach { slot ->
                    val value = state.agentMemorySlots[slot]
                    val label = stringResource(DRIVER_MEMORY_SLOT_LABELS.getValue(slot))
                    val filled = !value.isNullOrBlank()
                    val chipShape = RoundedCornerShape(14.dp)
                    Surface(
                        shape = chipShape,
                        color = if (filled) colors.brandBg else colors.navyMid,
                        border = BorderStroke(1.dp, if (filled) colors.brandBorder else colors.cardBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(chipShape)
                            .clickable { memoryDialog = DriverMemoryDialogState.EditSlot(slot, value.orEmpty()) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (filled) "$label: $value" else label,
                                color = if (filled) colors.textPrimary else colors.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (filled) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (!hasMemory) {
                Text(
                    stringResource(R.string.settings_agent_memory_empty),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            } else {
                state.agentMemoryEntries.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { memoryDialog = DriverMemoryDialogState.EditFact(entry) }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                "\u2022 ${entry.text}",
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                        TextButton(
                            onClick = { memoryDialog = DriverMemoryDialogState.EditFact(entry) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.settings_agent_memory_edit),
                                color = colors.brand,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(
                            onClick = { viewModel.forgetAgentFactById(entry.id) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.settings_agent_memory_forget_one),
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    memoryDialog?.let { active ->
        DriverMemoryEditDialog(
            state = active,
            onDismiss = { memoryDialog = null },
            viewModel = viewModel,
        )
    }
}

private sealed interface DriverMemoryDialogState {
    data class Add(val initialSlot: DriverMemory.Slot? = null) : DriverMemoryDialogState
    data class EditSlot(val slot: DriverMemory.Slot, val currentValue: String) : DriverMemoryDialogState
    data class EditFact(val entry: DriverMemory.FactEntry) : DriverMemoryDialogState
}

private val DRIVER_MEMORY_SLOT_LABELS = mapOf(
    DriverMemory.Slot.NAME to R.string.settings_agent_memory_slot_name,
    DriverMemory.Slot.CLIMATE_PREF to R.string.settings_agent_memory_slot_climate,
    DriverMemory.Slot.SEAT_PREF to R.string.settings_agent_memory_slot_seat,
    DriverMemory.Slot.CHARGE_PREF to R.string.settings_agent_memory_slot_charge,
    DriverMemory.Slot.NAV_PREF to R.string.settings_agent_memory_slot_nav,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriverMemoryEditDialog(
    state: DriverMemoryDialogState,
    onDismiss: () -> Unit,
    viewModel: SettingsViewModel,
) {
    var selectedSlot by remember(state) {
        mutableStateOf(
            when (state) {
                is DriverMemoryDialogState.Add -> state.initialSlot
                is DriverMemoryDialogState.EditSlot -> state.slot
                is DriverMemoryDialogState.EditFact -> null
            },
        )
    }
    var value by remember(state) {
        mutableStateOf(
            when (state) {
                is DriverMemoryDialogState.Add -> ""
                is DriverMemoryDialogState.EditSlot -> state.currentValue
                is DriverMemoryDialogState.EditFact -> state.entry.text
            },
        )
    }
    val title = when (state) {
        is DriverMemoryDialogState.Add -> stringResource(R.string.settings_agent_memory_add_title)
        is DriverMemoryDialogState.EditSlot -> stringResource(DRIVER_MEMORY_SLOT_LABELS.getValue(state.slot))
        is DriverMemoryDialogState.EditFact -> stringResource(R.string.settings_agent_memory_edit_title)
    }
    val showClearAction = (state is DriverMemoryDialogState.EditSlot && state.currentValue.isNotBlank()) ||
        state is DriverMemoryDialogState.EditFact

    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { BydModalHeader(title = title, onClose = onDismiss) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state is DriverMemoryDialogState.Add) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BydSegmentedChip(
                            label = stringResource(R.string.settings_agent_memory_slot_free),
                            selected = selectedSlot == null,
                            onClick = { selectedSlot = null },
                        )
                        DriverMemory.Slot.entries.forEach { slot ->
                            BydSegmentedChip(
                                label = stringResource(DRIVER_MEMORY_SLOT_LABELS.getValue(slot)),
                                selected = selectedSlot == slot,
                                onClick = { selectedSlot = slot },
                            )
                        }
                    }
                }
                SettingsTextField(
                    label = stringResource(R.string.settings_agent_memory_field_label),
                    value = value,
                    onValueChange = { value = it },
                    keyboardType = KeyboardType.Text,
                    singleLine = false,
                )
            }
        },
        confirmButton = {
            BydPrimaryButton(
                text = stringResource(R.string.settings_agent_memory_save),
                enabled = value.trim().isNotEmpty(),
                onClick = {
                    val trimmed = value.trim()
                    when (state) {
                        is DriverMemoryDialogState.Add -> viewModel.addAgentFact(trimmed, selectedSlot)
                        is DriverMemoryDialogState.EditSlot -> viewModel.addAgentFact(trimmed, state.slot)
                        is DriverMemoryDialogState.EditFact -> viewModel.updateAgentFact(state.entry.id, trimmed)
                    }
                    onDismiss()
                },
            )
        },
        dismissButton = if (showClearAction) {
            {
                BydSecondaryButton(
                    text = stringResource(R.string.settings_agent_memory_forget_one),
                    onClick = {
                        when (state) {
                            is DriverMemoryDialogState.EditSlot -> viewModel.clearAgentSlot(state.slot)
                            is DriverMemoryDialogState.EditFact -> viewModel.forgetAgentFactById(state.entry.id)
                            is DriverMemoryDialogState.Add -> Unit
                        }
                        onDismiss()
                    },
                )
            }
        } else null,
    )
}
