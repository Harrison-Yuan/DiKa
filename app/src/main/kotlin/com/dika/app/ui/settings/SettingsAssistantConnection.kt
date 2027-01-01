package com.dika.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.dika.app.R
import com.dika.app.agent.CheckStatus
import com.dika.voice.agent.LlmAgentBackend
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.keypage.KeySlot
import com.dika.app.ui.setup.KeyEntryPanel
import com.dika.app.ui.setup.KeyEntryViewModel
import com.dika.app.ui.setup.SetupGhostButton
import com.dika.app.ui.setup.SetupSecondaryButton
import com.dika.app.ui.setup.maskApiKey
import com.dika.app.ui.theme.BydTheme
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos

private enum class ConnectionForm { OPENROUTER_KEY, CUSTOM_FORM }

@Composable
internal fun AssistantConnectionPage(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    startWithKeyForm: Boolean = false,
    keyEntryVm: KeyEntryViewModel = hiltViewModel(),
) {
    var chosenProvider by remember {
        mutableStateOf(if (startWithKeyForm) LlmConnectionResolver.ID_OPENROUTER else null)
    }
    var openForm by remember {
        mutableStateOf(if (startWithKeyForm) ConnectionForm.OPENROUTER_KEY else null)
    }
    var promoteOnStore by remember {
        mutableStateOf(if (startWithKeyForm) LlmConnectionResolver.ID_OPENROUTER else null)
    }
    LaunchedEffect(Unit) {
        if (startWithKeyForm) {
            Trace.event(TraceArea.USER, "settings_conn_panel", "panel" to ConnectionForm.OPENROUTER_KEY.name, "open" to true)
        }
    }

    val providerId = chosenProvider ?: defaultProvider(state)
    val activePreset = CUSTOM_PRESETS.firstOrNull { it.name == state.customName }

    fun formFor(id: String): ConnectionForm =
        if (id == LlmConnectionResolver.ID_OPENROUTER) ConnectionForm.OPENROUTER_KEY else ConnectionForm.CUSTOM_FORM

    fun closeForm() {
        openForm = null
        promoteOnStore = null
    }

    fun openFormFor(id: String) {
        val form = formFor(id)
        Trace.event(TraceArea.USER, "settings_conn_panel", "panel" to form.name, "open" to true)
        chosenProvider = id
        promoteOnStore = id
        openForm = form
    }

    fun toggleForm(id: String) {
        val form = formFor(id)
        val next = if (openForm == form) null else form
        Trace.event(TraceArea.USER, "settings_conn_panel", "panel" to form.name, "open" to (next != null))
        chosenProvider = id
        openForm = next
        if (next == null) promoteOnStore = null
    }

    fun selectProvider(id: String, preset: CustomPreset? = null) {
        Trace.event(TraceArea.USER, "settings_conn_provider", "id" to id, "preset" to (preset?.name ?: ""))
        chosenProvider = id
        if (preset != null) {
            viewModel.applyCustomPreset(preset.name, preset.baseUrl, preset.model)
            openForm = ConnectionForm.CUSTOM_FORM
            promoteOnStore = id
            return
        }
        val configured = if (id == LlmConnectionResolver.ID_OPENROUTER) state.openRouterConfigured else state.customConfigured
        if (configured) {
            closeForm()
        } else {
            openFormFor(id)
        }
    }

    LaunchedEffect(state.customConfigured, promoteOnStore) {
        if (state.customConfigured && promoteOnStore == LlmConnectionResolver.ID_CUSTOM) {
            Trace.event(TraceArea.USER, "settings_conn_primary", "id" to LlmConnectionResolver.ID_CUSTOM)
            viewModel.selectPrimaryConn(LlmConnectionResolver.ID_CUSTOM)
            promoteOnStore = null
        }
    }

    AssistantBackRow(onBack = onBack)
    SectionHeader(text = stringResource(R.string.setup_step_connection))

    ConnectionProviderChips(
        providerId = providerId,
        activePreset = activePreset,
        onSelectProvider = { selectProvider(it) },
        onSelectPreset = { selectProvider(LlmConnectionResolver.ID_CUSTOM, it) },
    )

    val primaryId = state.primaryConn.ifBlank { LlmConnectionResolver.ID_OPENROUTER }

    if (providerId == LlmConnectionResolver.ID_OPENROUTER) {
        val hasKey = state.openRouterApiKey.isNotBlank()
        val (checkText, checkColor) = connCheckSummary(state.connChecks[LlmConnectionResolver.ID_OPENROUTER])
        ConnectionSlotCard(
            title = "DeepSeek",
            statusText = if (hasKey) {
                "${maskApiKey(state.openRouterApiKey)} · $checkText"
            } else {
                stringResource(R.string.settings_conn_key_not_set)
            },
            statusColor = if (hasKey) checkColor else BydTheme.colors.textMuted,
            warningText = null,
            testResult = state.connTestResults[LlmConnectionResolver.ID_OPENROUTER],
            selected = primaryId == LlmConnectionResolver.ID_OPENROUTER,
            onSelect = {
                if (state.openRouterConfigured) {
                    Trace.event(TraceArea.USER, "settings_conn_primary", "id" to LlmConnectionResolver.ID_OPENROUTER)
                    viewModel.selectPrimaryConn(LlmConnectionResolver.ID_OPENROUTER)
                } else {
                    openFormFor(LlmConnectionResolver.ID_OPENROUTER)
                }
            },
            primaryButtonLabel = stringResource(
                if (hasKey) R.string.settings_conn_from_phone else R.string.settings_conn_enter_key,
            ),
            primaryButtonIcon = Icons.Outlined.QrCode2,
            onPrimaryAction = { toggleForm(LlmConnectionResolver.ID_OPENROUTER) },
            showCheckButton = state.openRouterConfigured,
            checking = state.connTestRunning == LlmConnectionResolver.ID_OPENROUTER,
            checkEnabled = state.connTestRunning == null,
            onCheck = {
                Trace.event(TraceArea.USER, "settings_conn_test", "id" to LlmConnectionResolver.ID_OPENROUTER)
                viewModel.testConnection(LlmConnectionResolver.ID_OPENROUTER)
            },
            onDeleteKey = if (hasKey) {
                {
                    Trace.event(TraceArea.USER, "settings_conn_delete_key", "slot" to LlmConnectionResolver.ID_OPENROUTER)
                    if (openForm == ConnectionForm.OPENROUTER_KEY) closeForm()
                    viewModel.deleteConnKey(LlmConnectionResolver.ID_OPENROUTER)
                }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
        SettingHint(stringResource(R.string.settings_conn_openrouter_hint))
    } else {
        val configured = state.customConfigured
        val (checkText, checkColor) = connCheckSummary(state.connChecks[LlmConnectionResolver.ID_CUSTOM])
        ConnectionSlotCard(
            title = state.customName.ifBlank { stringResource(R.string.settings_conn_custom_title) },
            statusText = if (configured) {
                "${maskApiKey(state.customApiKey)} · $checkText"
            } else {
                stringResource(R.string.settings_conn_custom_empty)
            },
            statusColor = if (configured) checkColor else BydTheme.colors.textMuted,
            warningText = null,
            testResult = state.connTestResults[LlmConnectionResolver.ID_CUSTOM],
            selected = primaryId == LlmConnectionResolver.ID_CUSTOM,
            onSelect = {
                if (configured) {
                    Trace.event(TraceArea.USER, "settings_conn_primary", "id" to LlmConnectionResolver.ID_CUSTOM)
                    viewModel.selectPrimaryConn(LlmConnectionResolver.ID_CUSTOM)
                } else {
                    openFormFor(LlmConnectionResolver.ID_CUSTOM)
                }
            },
            primaryButtonLabel = stringResource(R.string.settings_conn_configure),
            primaryButtonIcon = null,
            onPrimaryAction = { toggleForm(LlmConnectionResolver.ID_CUSTOM) },
            showCheckButton = configured,
            checking = state.connTestRunning == LlmConnectionResolver.ID_CUSTOM,
            checkEnabled = state.connTestRunning == null,
            onCheck = {
                Trace.event(TraceArea.USER, "settings_conn_test", "id" to LlmConnectionResolver.ID_CUSTOM)
                viewModel.testConnection(LlmConnectionResolver.ID_CUSTOM)
            },
            onDeleteKey = null,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    when (openForm) {
        ConnectionForm.OPENROUTER_KEY -> ExpandableKeyPanelCard(
            title = stringResource(R.string.setup_key_q_openrouter),
            slot = KeySlot.OPENROUTER,
            keyEntryVm = keyEntryVm,
            savedKey = state.openRouterApiKey,
            isConfigured = state.openRouterConfigured,
            savedModelLabel = state.openRouterModelName.ifBlank { state.openRouterModel },
            connTestRunning = state.connTestRunning == LlmConnectionResolver.ID_OPENROUTER,
            connTestResult = state.connTestResults[LlmConnectionResolver.ID_OPENROUTER],
            onTestSaved = {
                Trace.event(TraceArea.USER, "settings_conn_test", "id" to LlmConnectionResolver.ID_OPENROUTER)
                viewModel.testConnection(LlmConnectionResolver.ID_OPENROUTER)
            },
            onStored = {
                if (promoteOnStore == LlmConnectionResolver.ID_OPENROUTER || !state.openRouterConfigured) {
                    promoteOnStore = null
                    viewModel.reloadConnectionsAndSelectPrimary(LlmConnectionResolver.ID_OPENROUTER)
                } else {
                    viewModel.reloadConnections()
                }
            },
            onClose = { closeForm() },
        )
        ConnectionForm.CUSTOM_FORM -> CustomConnectionFormCard(
            state = state,
            viewModel = viewModel,
            hintRes = activePreset?.hintRes ?: R.string.settings_custom_hint,
            onClose = { closeForm() },
        )
        null -> Unit
    }

    SectionHeader(text = stringResource(R.string.settings_conn_model_section))
    ModelSelectionCard(state = state, viewModel = viewModel)

    if (state.showModelPicker) {
        ModelPickerDialog(
            models = state.availableModels,
            loading = state.modelsLoading,
            selectedId = state.openRouterModel,
            onSelect = { viewModel.selectModel(it) },
            onDismiss = { viewModel.hideModelPicker() },
        )
    }

    if (state.showCustomModelPicker) {
        CustomModelPickerDialog(
            models = state.customModelList,
            loading = state.customModelsLoading,
            selectedId = state.customModel,
            onSelect = { id ->
                viewModel.saveCustomModel(id)
                viewModel.hideCustomModelPickerDialog()
            },
            onDismiss = { viewModel.hideCustomModelPickerDialog() },
        )
    }
}

/** Opens on whichever connection the driver is already using; DeepSeek wins ties. */
private fun defaultProvider(state: SettingsUiState): String = when {
    state.primaryConn == LlmConnectionResolver.ID_CUSTOM && state.customConfigured -> LlmConnectionResolver.ID_CUSTOM
    !state.openRouterConfigured && state.customConfigured -> LlmConnectionResolver.ID_CUSTOM
    else -> LlmConnectionResolver.ID_OPENROUTER
}

/** One row of provider choices; presets fill the custom slot instead of competing for their own card. */
@Composable
private fun ConnectionProviderChips(
    providerId: String,
    activePreset: CustomPreset?,
    onSelectProvider: (String) -> Unit,
    onSelectPreset: (CustomPreset) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        UnitChip(
            label = "DeepSeek",
            selected = providerId == LlmConnectionResolver.ID_OPENROUTER,
            onClick = { onSelectProvider(LlmConnectionResolver.ID_OPENROUTER) },
        )
        CUSTOM_PRESETS.forEach { preset ->
            UnitChip(
                label = preset.name,
                selected = providerId == LlmConnectionResolver.ID_CUSTOM && activePreset?.name == preset.name,
                onClick = { onSelectPreset(preset) },
            )
        }
        UnitChip(
            label = stringResource(R.string.settings_conn_custom_title),
            selected = providerId == LlmConnectionResolver.ID_CUSTOM && activePreset == null,
            onClick = { onSelectProvider(LlmConnectionResolver.ID_CUSTOM) },
        )
    }
}

@Composable
private fun connCheckSummary(status: CheckStatus?): Pair<String, Color> {
    val colors = BydTheme.colors
    val locale = activeLocale()
    return when (val line = KeyCheckLine.of(status ?: CheckStatus.Unchecked, locale = locale)) {
        is KeyCheckLine.Today -> stringResource(R.string.settings_conn_status_ok_today, line.time) to colors.accentGreen
        is KeyCheckLine.OnDate -> stringResource(R.string.settings_conn_status_ok_date, line.date) to colors.accentGreen
        KeyCheckLine.Failed -> stringResource(R.string.settings_conn_status_failed) to colors.socYellow
        KeyCheckLine.Unchecked -> stringResource(R.string.settings_conn_status_unchecked) to colors.textSecondary
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionSlotCard(
    title: String,
    statusText: String,
    statusColor: Color,
    warningText: String?,
    testResult: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    primaryButtonLabel: String,
    primaryButtonIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    onPrimaryAction: () -> Unit,
    showCheckButton: Boolean,
    checking: Boolean,
    checkEnabled: Boolean,
    onCheck: () -> Unit,
    onDeleteKey: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    val borderColor = if (selected) colors.brand else colors.cardBorder
    val bgColor = if (selected) colors.brand.copy(alpha = 0.07f) else colors.navyMid
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onSelect),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .border(
                            width = if (selected) 6.dp else 2.dp,
                            color = if (selected) colors.brand else colors.textMuted,
                            shape = CircleShape,
                        ),
                )
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = statusText,
                color = statusColor,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            if (!warningText.isNullOrBlank()) {
                Text(
                    text = warningText,
                    color = colors.socYellow,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
            if (!testResult.isNullOrBlank()) {
                Text(
                    text = testResult,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SetupSecondaryButton(
                    text = primaryButtonLabel,
                    icon = primaryButtonIcon,
                    onClick = onPrimaryAction,
                )
                if (showCheckButton) {
                    SetupGhostButton(
                        text = stringResource(
                            if (checking) R.string.settings_conn_checking else R.string.settings_conn_check,
                        ),
                        enabled = checkEnabled,
                        onClick = onCheck,
                    )
                }
                if (onDeleteKey != null) {
                    SetupGhostButton(
                        text = stringResource(R.string.settings_conn_delete_key),
                        onClick = onDeleteKey,
                    )
                }
            }
        }
    }
}

/**
 * Scrolls a panel into view right after it opens: with the connection cards stacked at large
 * text, a panel opened below them would otherwise appear off screen and the tap would look dead.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.revealWhenOpened(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) {
        withFrameNanos { } // let the panel get its first layout before asking to show it
        requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
}

@Composable
internal fun ExpandableKeyPanelCard(
    title: String,
    slot: KeySlot,
    keyEntryVm: KeyEntryViewModel,
    savedKey: String,
    isConfigured: Boolean,
    savedModelLabel: String?,
    onStored: () -> Unit,
    onClose: () -> Unit,
    connTestRunning: Boolean = false,
    connTestResult: String? = null,
    onTestSaved: (() -> Unit)? = null,
) {
    val colors = BydTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardSurfaceElevated,
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier.fillMaxWidth().revealWhenOpened(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.setup_close_cd),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            KeyEntryPanel(
                slot = slot,
                keyEntryVm = keyEntryVm,
                savedKey = savedKey,
                isConfigured = isConfigured,
                savedModelLabel = savedModelLabel,
                connTestRunning = connTestRunning,
                connTestResult = connTestResult,
                onTestSaved = onTestSaved,
                onStored = onStored,
            )
        }
    }
}

@Composable
private fun CustomConnectionFormCard(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    hintRes: Int,
    onClose: () -> Unit,
) {
    val colors = BydTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardSurfaceElevated,
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier.fillMaxWidth().revealWhenOpened(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_conn_custom_title),
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.setup_close_cd),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            SettingHint(stringResource(hintRes))
            SettingsTextField(
                label = stringResource(R.string.settings_conn_name_label),
                value = state.customName,
                onValueChange = { viewModel.saveCustomName(it) },
                keyboardType = KeyboardType.Text,
            )
            SettingsTextField(
                label = stringResource(R.string.settings_conn_base_url_label),
                value = state.customBaseUrl,
                onValueChange = { viewModel.saveCustomBaseUrl(it) },
                keyboardType = KeyboardType.Uri,
            )
            SettingsTextField(
                label = stringResource(R.string.settings_conn_api_key_label),
                value = state.customApiKey,
                onValueChange = { viewModel.saveCustomApiKey(it) },
                keyboardType = KeyboardType.Password,
                secret = true,
            )
            SettingsTextField(
                label = stringResource(R.string.settings_conn_model_label),
                value = state.customModel,
                onValueChange = { viewModel.saveCustomModel(it) },
                keyboardType = KeyboardType.Text,
            )
            SettingActionRow(
                title = stringResource(R.string.settings_custom_list_models),
                buttonLabel = stringResource(R.string.settings_custom_list_models),
                onClick = { viewModel.loadCustomModels() },
                enabled = state.customBaseUrl.isNotBlank() && state.customApiKey.isNotBlank(),
            )
            state.customModelsError?.let {
                Text(it, color = colors.socRed, fontSize = 12.sp, lineHeight = 16.sp)
            }
            SettingsTextField(
                label = stringResource(R.string.settings_custom_extra_json_label),
                value = state.customExtraJson,
                onValueChange = { viewModel.saveCustomExtraJson(it) },
                keyboardType = KeyboardType.Text,
                singleLine = false,
            )
            SettingHint(stringResource(R.string.settings_custom_extra_json_hint))
            if (state.customExtraJson.isNotBlank() &&
                LlmAgentBackend.parseExtraJson(state.customExtraJson) == null
            ) {
                Text(
                    stringResource(R.string.settings_custom_extra_json_invalid),
                    color = colors.socRed,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}

