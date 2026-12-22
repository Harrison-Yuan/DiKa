package com.dika.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dika.app.R
import com.dika.app.ui.components.BydBackButton
import com.dika.app.ui.components.BydPrimaryButton
import com.dika.app.ui.theme.BydTheme
import com.dika.app.ui.theme.bydScreenBackground
import com.dika.app.ui.widget.WidgetController

private const val TWO_PANE_MIN_WIDTH_DP = 840

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    onNavigateToAgentChat: () -> Unit = {},
    onNavigateToVoiceJournal: () -> Unit = {},
    onNavigateToTariffPeriods: () -> Unit = {},
    onOpenAssistantTab: () -> Unit = {},
    pendingDestination: SettingsDestination? = null,
    onConsumePendingDestination: () -> Unit = {},
    showUpdateBadge: Boolean = false,
    onDismissUpdateBadge: () -> Unit = {},
    onOpenChangelog: () -> Unit = {},
    onOpenUserGuide: () -> Unit = {},
    onOpenYearInReview: () -> Unit = {},
) {
    val colors = BydTheme.colors
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // The fid recorder runs in the daemon, so its switch is re-read every time the screen opens.
    LaunchedEffect(Unit) { viewModel.refreshFidRecorder() }

    if (state.showManualRangeTableDialog) {
        ManualRangeTableDialog(
            currentTable = state.manualRangeTable,
            onDismiss = { viewModel.hideManualRangeTableDialog() },
            onSave = { viewModel.saveManualRangeTable(it) },
            onReset = { viewModel.resetManualRangeTable() },
        )
    }

    if (state.showUpdateDialog) {
        UpdateDialog(
            currentVersion = state.appVersion,
            state = state.updateDialogState,
            onCheck = {
                when (state.updateDialogState) {
                    is UpdateState.Available -> viewModel.downloadUpdate()
                    else -> viewModel.checkForUpdate()
                }
            },
            onDismiss = { viewModel.hideUpdateDialog() },
        )
    }

    val previewContext = LocalContext.current
    val previewLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(previewLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                WidgetController.setPreviewMode(previewContext, false)
            }
        }
        previewLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            previewLifecycleOwner.lifecycle.removeObserver(observer)
            WidgetController.setPreviewMode(previewContext, false)
        }
    }

    var selected by rememberSaveable { mutableStateOf(SettingsSection.STATUS) }
    var activeSubpage by rememberSaveable { mutableStateOf<String?>(null) }
    var singlePaneDetailOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val navigateToDestination: (SettingsDestination) -> Unit = { dest ->
        selected = dest.section
        searchQuery = ""
        when {
            dest.section == SettingsSection.HELP_ABOUT && dest.subpage == SettingsSearchIndex.SUBPAGE_CHANGELOG -> {
                activeSubpage = null
                onOpenChangelog()
            }
            dest.section == SettingsSection.HELP_ABOUT && dest.subpage == SettingsSearchIndex.SUBPAGE_GUIDE -> {
                activeSubpage = null
                onOpenUserGuide()
            }
            dest.section == SettingsSection.HELP_ABOUT && dest.subpage == SettingsSearchIndex.SUBPAGE_YEAR_IN_REVIEW -> {
                activeSubpage = null
                onOpenYearInReview()
            }
            dest.section == SettingsSection.ASSISTANT -> {
                activeSubpage = null
                onOpenAssistantTab()
            }
            else -> {
                activeSubpage = dest.subpage
                singlePaneDetailOpen = true
            }
        }
    }

    LaunchedEffect(pendingDestination) {
        if (pendingDestination != null) {
            val dest = pendingDestination
            onConsumePendingDestination()
            navigateToDestination(dest)
        }
    }

    val config = LocalConfiguration.current
    val isTwoPane = config.screenWidthDp >= TWO_PANE_MIN_WIDTH_DP

    BackHandler(enabled = searchQuery.isNotBlank()) {
        searchQuery = ""
    }
    BackHandler(enabled = !isTwoPane && searchQuery.isBlank() && singlePaneDetailOpen && activeSubpage == null) {
        singlePaneDetailOpen = false
    }

    val paneScrollState = rememberScrollState()
    LaunchedEffect(selected, activeSubpage) {
        paneScrollState.scrollTo(0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bydScreenBackground()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (!isTwoPane) {
            SettingsTopBar(
                showSinglePaneBack = singlePaneDetailOpen && searchQuery.isBlank(),
                title = if (singlePaneDetailOpen && searchQuery.isBlank()) {
                    stringResource(selected.labelRes)
                } else {
                    stringResource(R.string.settings_title)
                },
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
                onBack = {
                    if (activeSubpage != null) activeSubpage = null else singlePaneDetailOpen = false
                },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (showUpdateBadge) {
            SettingsUpdateBanner(
                appVersion = state.appVersion,
                onOpenChangelog = onOpenChangelog,
                onDismiss = onDismissUpdateBadge,
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (isTwoPane) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SettingsRail(
                    selected = selected,
                    showUpdateBadge = showUpdateBadge,
                    appVersion = state.appVersion,
                    searchQuery = searchQuery,
                    onSearchChange = { searchQuery = it },
                    showSearch = true,
                    onSelect = { section ->
                        selected = section
                        activeSubpage = null
                        searchQuery = ""
                        singlePaneDetailOpen = true
                    },
                    modifier = Modifier
                        .width(264.dp)
                        .fillMaxHeight(),
                )
                if (searchQuery.isNotBlank()) {
                    val results = remember(searchQuery) { SettingsSearchIndex.search(searchQuery) }
                    SettingsSearchResultsPane(
                        results = results,
                        onPick = navigateToDestination,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                } else {
                    SettingsDetailCard(
                        selected = selected,
                        activeSubpage = activeSubpage,
                        onSelectSubpage = { activeSubpage = it },
                        onNavigateDestination = navigateToDestination,
                        state = state,
                        viewModel = viewModel,
                        paneScrollState = paneScrollState,
                        showUpdateBadge = showUpdateBadge,
                        onNavigateToAgentChat = onNavigateToAgentChat,
                        onNavigateToVoiceJournal = onNavigateToVoiceJournal,
                        onNavigateToTariffPeriods = onNavigateToTariffPeriods,
                        onOpenAssistantTab = onOpenAssistantTab,
                        onOpenChangelog = onOpenChangelog,
                        onOpenUserGuide = onOpenUserGuide,
                        onOpenYearInReview = onOpenYearInReview,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
        } else if (searchQuery.isNotBlank()) {
            val results = remember(searchQuery) { SettingsSearchIndex.search(searchQuery) }
            SettingsSearchResultsPane(
                results = results,
                onPick = navigateToDestination,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else if (!singlePaneDetailOpen) {
            SettingsRail(
                selected = selected,
                showUpdateBadge = showUpdateBadge,
                appVersion = state.appVersion,
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
                showSearch = false,
                onSelect = { section ->
                    selected = section
                    activeSubpage = null
                    singlePaneDetailOpen = true
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            SettingsDetailCard(
                selected = selected,
                activeSubpage = activeSubpage,
                onSelectSubpage = { activeSubpage = it },
                onNavigateDestination = navigateToDestination,
                state = state,
                viewModel = viewModel,
                paneScrollState = paneScrollState,
                showUpdateBadge = showUpdateBadge,
                onNavigateToAgentChat = onNavigateToAgentChat,
                onNavigateToVoiceJournal = onNavigateToVoiceJournal,
                onNavigateToTariffPeriods = onNavigateToTariffPeriods,
                onOpenAssistantTab = onOpenAssistantTab,
                onOpenChangelog = onOpenChangelog,
                onOpenUserGuide = onOpenUserGuide,
                onOpenYearInReview = onOpenYearInReview,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SettingsTopBar(
    showSinglePaneBack: Boolean,
    title: String,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = BydTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showSinglePaneBack) {
            BydBackButton(onClick = onBack)
        }
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = {
                Text(
                    text = stringResource(R.string.settings_search_placeholder),
                    color = colors.textMuted,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { onSearchChange("") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.settings_search_clear),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedBorderColor = colors.brand,
                unfocusedBorderColor = colors.cardBorder,
                cursorColor = colors.brand,
                focusedContainerColor = colors.cardSurface,
                unfocusedContainerColor = colors.cardSurface,
            ),
            modifier = Modifier
                .widthIn(min = 220.dp, max = 340.dp)
                .heightIn(min = 48.dp),
        )
    }
}

@Composable
private fun SettingsSearchResultsPane(
    results: List<SettingsSearchEntry>,
    onPick: (SettingsDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        modifier = modifier,
    ) {
        if (results.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.settings_search_empty),
                    color = colors.textSecondary,
                    fontSize = 15.sp,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                results.forEach { entry ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = colors.cardSurfaceElevated,
                        border = BorderStroke(1.dp, colors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .semantics(mergeDescendants = true) { role = Role.Button }
                            .clickable(role = Role.Button) { onPick(entry.destination) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = entry.destination.section.icon,
                                contentDescription = null,
                                tint = colors.brand,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(entry.titleRes),
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(entry.destination.section.labelRes),
                                    color = colors.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsUpdateBanner(
    appVersion: String,
    onOpenChangelog: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = BydTheme.colors
    val shape = RoundedCornerShape(18.dp)
    Surface(
        shape = shape,
        color = colors.brandBg,
        border = BorderStroke(1.dp, colors.brandBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .clickable(role = Role.Button, onClick = onOpenChangelog)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colors.brand),
                )
                Text(
                    text = stringResource(R.string.docs_update_banner_text, appVersion),
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.brand,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.docs_update_banner_dismiss),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsDetailCard(
    selected: SettingsSection,
    activeSubpage: String?,
    onSelectSubpage: (String?) -> Unit,
    onNavigateDestination: (SettingsDestination) -> Unit,
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    paneScrollState: ScrollState,
    showUpdateBadge: Boolean,
    onNavigateToAgentChat: () -> Unit,
    onNavigateToVoiceJournal: () -> Unit,
    onNavigateToTariffPeriods: () -> Unit,
    onOpenAssistantTab: () -> Unit,
    onOpenChangelog: () -> Unit,
    onOpenUserGuide: () -> Unit,
    onOpenYearInReview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .verticalScroll(paneScrollState),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            when (selected) {
                SettingsSection.STATUS -> StatusMonitorSection(
                    state = state,
                    viewModel = viewModel,
                    onOpenWidgetSettings = {
                        onNavigateDestination(
                            SettingsDestination(SettingsSection.SCREENS_WIDGET, SettingsSearchIndex.SUBPAGE_WIDGET),
                        )
                    },
                )
                SettingsSection.APPEARANCE -> AppearanceSection(
                    state = state,
                    viewModel = viewModel,
                )
                SettingsSection.CAR_TARIFFS -> BatterySection(
                    state = state,
                    viewModel = viewModel,
                    onOpenTariffPeriods = onNavigateToTariffPeriods,
                )
                SettingsSection.ASSISTANT -> AssistantSectionPointer(onOpenAssistantTab = onOpenAssistantTab)
                SettingsSection.SCREENS_WIDGET -> ScreensWidgetSection(
                    viewModel = viewModel,
                    activeSubpage = activeSubpage,
                    onSelectSubpage = onSelectSubpage,
                )
                SettingsSection.DATA_SERVICES -> DataServicesSection(
                    state = state,
                    viewModel = viewModel,
                    activeSubpage = activeSubpage,
                    onSelectSubpage = onSelectSubpage,
                )
                SettingsSection.HELP_ABOUT -> HelpAboutSection(
                    state = state,
                    viewModel = viewModel,
                    showUpdateBadge = showUpdateBadge,
                    onOpenChangelog = onOpenChangelog,
                    onOpenUserGuide = onOpenUserGuide,
                    onOpenYearInReview = onOpenYearInReview,
                )
            }
        }
    }
}

/**
 * The assistant no longer has a copy of itself inside Settings. It was the same composable rendered
 * from two tabs, so the two drifted apart in what a driver expected to find where, and the readiness
 * state a press of the voice key depends on belonged to neither. This only forwards.
 */
@Composable
private fun AssistantSectionPointer(onOpenAssistantTab: () -> Unit) {
    val colors = BydTheme.colors
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.assistant_section_pointer_title),
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.assistant_section_pointer_body),
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            BydPrimaryButton(
                text = stringResource(R.string.assistant_section_pointer_action),
                onClick = onOpenAssistantTab,
            )
        }
    }
}

@Composable
private fun SettingsRail(
    selected: SettingsSection,
    showUpdateBadge: Boolean,
    appVersion: String,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    showSearch: Boolean,
    onSelect: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 10.dp)) {
            if (showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.settings_search_placeholder),
                            color = colors.textMuted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { onSearchChange("") },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.settings_search_clear),
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedBorderColor = colors.brand,
                        unfocusedBorderColor = colors.cardBorder,
                        cursorColor = colors.brand,
                        focusedContainerColor = colors.cardSurfaceElevated,
                        unfocusedContainerColor = colors.cardSurfaceElevated,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp)
                        .heightIn(min = 48.dp),
                )
                Spacer(modifier = Modifier.height(6.dp))
            }

            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                SettingsSection.entries.forEach { section ->
                    RailItem(
                        section = section,
                        isActive = section == selected && searchQuery.isBlank(),
                        showUpdateDot = showUpdateBadge && section == SettingsSection.HELP_ABOUT,
                        onClick = { onSelect(section) },
                    )
                }
            }

            HorizontalDivider(color = colors.cardBorder, modifier = Modifier.padding(vertical = 4.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "v$appVersion",
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun RailItem(
    section: SettingsSection,
    isActive: Boolean,
    showUpdateDot: Boolean,
    onClick: () -> Unit,
) {
    val colors = BydTheme.colors
    val activeColor = colors.brand
    val bg = if (isActive) activeColor.copy(alpha = 0.12f) else Color.Transparent
    val fg = when {
        isActive -> activeColor
        else -> colors.textSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 1.dp)
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg, shape = RoundedCornerShape(14.dp))
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                selected = isActive
            }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = section.icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = stringResource(section.labelRes),
            color = fg,
            fontSize = 14.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (showUpdateDot) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.brand),
            )
        }
    }
}

@Composable
internal fun SectionHeader(text: String, onHelp: (() -> Unit)? = null) {
    val colors = BydTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = colors.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (onHelp != null) SettingHelpBadge(onHelp)
    }
}

@Composable
internal fun SettingsTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    secret: Boolean = false,
    singleLine: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = BydTheme.colors
    var revealed by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        trailingIcon = if (secret) {
            {
                IconButton(onClick = { revealed = !revealed }) {
                    Icon(
                        imageVector = if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = stringResource(
                            if (revealed) R.string.settings_secret_hide else R.string.settings_secret_show,
                        ),
                        tint = colors.textSecondary,
                    )
                }
            }
        } else null,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.textPrimary,
            unfocusedTextColor = colors.textPrimary,
            focusedBorderColor = colors.brand,
            unfocusedBorderColor = colors.cardBorder,
            focusedLabelColor = colors.brand,
            unfocusedLabelColor = colors.textSecondary,
            cursorColor = colors.brand,
        ),
    )
}
