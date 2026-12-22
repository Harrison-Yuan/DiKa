package com.dika.app.ui.navigation

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import com.dika.app.R
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.dika.app.data.docs.ChangelogBadgePolicy
import com.dika.app.data.local.LocalePreferences
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.service.UpdateChecker
import com.dika.app.ui.automation.AutomationScreen
import com.dika.app.ui.components.BydModalHeader
import com.dika.app.ui.docs.ChangelogScreen
import com.dika.app.ui.docs.DocsNavigationTarget
import com.dika.app.ui.docs.UserGuideScreen
import com.dika.app.ui.settings.AssistantTabScreen
import com.dika.app.ui.settings.SettingsDestination
import com.dika.app.ui.settings.SettingsScreen
import com.dika.app.ui.settings.SettingsSearchIndex
import com.dika.app.ui.settings.SettingsSection
import com.dika.app.ui.settings.UpdateDialog
import com.dika.app.ui.settings.UpdateState
import com.dika.app.ui.theme.BydTheme
import com.dika.app.ui.theme.ScaledDialogContent
import com.dika.app.ui.yearinreview.YearInReviewScreen

// M3 NavigationBar only sets a default minimum of 80 dp, so an explicit height lowers it; each
// item centres its 32 dp indicator and label in that height, keeping at least 4 dp above and below.
private val NavBarHeight = 64.dp
private val NavRailWidth = 88.dp

// Indicator (24 dp icon + 2 x 4 dp), 4 dp to the label, 2 x 4 dp minimum item padding.
private val NavBarItemChrome = 40.dp
private const val ROUTE_INAPP_CHANGELOG = "inapp_changelog"
private const val ROUTE_INAPP_GUIDE = "inapp_guide"
private const val ROUTE_YEAR_IN_REVIEW = "year_in_review_2026"

/**
 * The three entries the app has. DiKa is the replacement for the car's own voice assistant, so
 * what a driver opens is the assistant, what they taught it, and configuration — not a second
 * instrument cluster: the head unit already shows state, trips and charging, and those readings reach
 * the driver through the assistant's query tools instead.
 */
enum class Screen(val route: String, val labelRes: Int, val icon: ImageVector) {
    Assistant("assistant", R.string.settings_section_assistant_title, Icons.Outlined.Mic),
    Automation("automation", R.string.nav_tab_automation, Icons.Outlined.Bolt),
    Settings("settings", R.string.nav_tab_settings, Icons.Outlined.Settings)
}

/** Bottom navigation entries; all three are tabs. */
private val NavTabs = Screen.entries

@Composable
fun AppNavigation(
    updateChecker: UpdateChecker
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // No first-run wizard: an install opens straight on the assistant, configured from Region
    // defaults, and DiKaApp marks the flag the old wizard used to own.
    val startDestination = Screen.Assistant.route

    // Автоматическая проверка обновлений при запуске приложения.
    // UpdateChecker сам throttle-ит запросы (10 мин между реальными походами в GitHub).
    val autoCheckContext = LocalContext.current
    val autoCheckScope = rememberCoroutineScope()
    var autoUpdateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var autoUpdateState by remember { mutableStateOf<UpdateState?>(null) }
    var autoUpdateDownloadJob by remember { mutableStateOf<Job?>(null) }

    val packageInfo = remember {
        runCatching {
            autoCheckContext.packageManager.getPackageInfo(autoCheckContext.packageName, 0)
        }.getOrNull()
    }
    val currentAppVersion = packageInfo?.versionName ?: "?"
    val isUpgradeInstall = remember(packageInfo, autoCheckContext) {
        (packageInfo != null && packageInfo.lastUpdateTime > packageInfo.firstInstallTime) ||
            UpdateChecker.getLastSeenVersion(autoCheckContext) != null
    }
    val localePrefs = remember(autoCheckContext) { LocalePreferences(autoCheckContext) }
    var showUpdateBadge by remember { mutableStateOf(false) }
    LaunchedEffect(currentAppVersion, isUpgradeInstall) {
        showUpdateBadge = ChangelogBadgePolicy.evaluateAndSeedIfCleanInstall(
            localePrefs = localePrefs,
            currentVersion = currentAppVersion,
            isUpgrade = isUpgradeInstall,
        )
    }
    val markChangelogSeen: () -> Unit = {
        localePrefs.setLastSeenChangelogVersion(currentAppVersion)
        showUpdateBadge = false
    }
    LaunchedEffect(Unit) {
        if (!UpdateChecker.isAutoCheckEnabled(autoCheckContext)) return@LaunchedEffect
        try {
            val info = updateChecker.checkForUpdate(autoCheckContext, forceCheck = false)
            if (info != null) {
                autoUpdateInfo = info
                autoUpdateState = UpdateState.Available(version = info.version, notes = info.releaseNotes)
            }
        } catch (_: Exception) {
            // тихо игнорируем — оффлайн, rate-limit и т.п.
        }
    }
    val updateDownloadFailedText = stringResource(R.string.settings_update_download_failed)
    autoUpdateState?.let { dialogState ->
        UpdateDialog(
            currentVersion = currentAppVersion,
            state = dialogState,
            onCheck = {
                val info = autoUpdateInfo ?: return@UpdateDialog
                autoUpdateState = UpdateState.Downloading(info.version, autoCheckContext.getString(R.string.update_downloading_start))
                autoUpdateDownloadJob = autoCheckScope.launch {
                    try {
                        updateChecker.downloadAndInstall(autoCheckContext, info) { progress ->
                            // Игнорируем поздний прогресс после отмены (нажат Закрыть),
                            // иначе закрытый диалог «воскресает» в Downloading.
                            if (isActive) {
                                autoUpdateState = UpdateState.Downloading(info.version, progress)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e // кооперативная отмена из onDismiss, не ошибка
                    } catch (e: Exception) {
                        autoUpdateState = UpdateState.Error(e.message ?: updateDownloadFailedText)
                    }
                }
            },
            onDismiss = {
                autoUpdateDownloadJob?.cancel()
                autoUpdateDownloadJob = null
                autoUpdateState = null
                autoUpdateInfo = null
            }
        )
    }

    // Post-install reminder: первый запуск новой версии → напомнить про Disable background Apps.
    var showPostInstallReminder by remember {
        mutableStateOf(UpdateChecker.getLastSeenVersion(autoCheckContext) != currentAppVersion)
    }
    if (showPostInstallReminder) {
        PostInstallReminderDialog(
            version = currentAppVersion,
            onDismiss = {
                UpdateChecker.setLastSeenVersion(autoCheckContext, currentAppVersion)
                showPostInstallReminder = false
            }
        )
    }

    val hideBottomBar = currentDestination?.route == ROUTE_INAPP_CHANGELOG ||
        currentDestination?.route == ROUTE_INAPP_GUIDE ||
        currentDestination?.route == ROUTE_YEAR_IN_REVIEW
    val useRail = useVerticalNavRail(LocalConfiguration.current.screenWidthDp)
    // Assistant is the start destination, so popping up to it is exactly what findStartDestination()
    // would return; naming it keeps a tab switch from stacking duplicates when a full-screen route
    // (the guide, the changelog) is on top.
    val switchTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(Screen.Assistant.route) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }
    var pendingSettingsDestination by remember { mutableStateOf<SettingsDestination?>(null) }
    // A phrase the assistant got wrong, handed from the console to Automation to turn into a rule.
    var pendingVoicePhrase by remember { mutableStateOf<String?>(null) }

    val colors = BydTheme.colors
    if (useRail) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.navyDark)
                .systemBarsPadding()
        ) {
            if (!hideBottomBar) {
                AppNavigationRail(
                    currentDestination = currentDestination,
                    showSettingsBadge = showUpdateBadge,
                    onSelect = { screen ->
                        Trace.event(TraceArea.USER, "tab", "to" to screen.route)
                        switchTab(screen.route)
                    },
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                AppNavHost(
                    navController = navController,
                    startDestination = startDestination!!,
                    switchTab = switchTab,
                    pendingSettingsDestination = pendingSettingsDestination,
                    onSetPendingSettingsDestination = { pendingSettingsDestination = it },
                    pendingVoicePhrase = pendingVoicePhrase,
                    onSetPendingVoicePhrase = { pendingVoicePhrase = it },
                    showUpdateBadge = showUpdateBadge,
                    onMarkChangelogSeen = markChangelogSeen,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    } else {
        // Grows past NavBarHeight only once a large text size makes the label too tall for it.
        // The bar pads itself by its bottom window inset inside this height, so the inset is added on top.
        val density = LocalDensity.current
        val navBarHeight = maxOf(
            NavBarHeight,
            with(density) { MaterialTheme.typography.labelMedium.lineHeight.toDp() } + NavBarItemChrome,
        ) + with(density) { NavigationBarDefaults.windowInsets.getBottom(density).toDp() }

        Scaffold(
            containerColor = colors.navyDark,
            bottomBar = {
                if (!hideBottomBar) {
                    Column {
                        // 官网 header 的细描边分隔线，让底栏像毛玻璃导航一样浮在内容之上
                        HorizontalDivider(color = colors.divider)
                        NavigationBar(
                            modifier = Modifier.height(navBarHeight),
                            containerColor = colors.navBarBackground
                        ) {
                            NavTabs.forEach { screen ->
                                NavigationBarItem(
                                    icon = {
                                        NavTabIconBox(
                                            icon = screen.icon,
                                            contentDescription = stringResource(screen.labelRes),
                                            showDot = showUpdateBadge && screen == Screen.Settings,
                                        )
                                    },
                                    label = {
                                        Text(
                                            stringResource(screen.labelRes),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    selected = currentDestination?.hierarchy?.any { it.route == screen.route } == true,
                                    onClick = {
                                        Trace.event(TraceArea.USER, "tab", "to" to screen.route)
                                        switchTab(screen.route)
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = colors.brand,
                                        selectedTextColor = colors.brand,
                                        unselectedIconColor = colors.navInactive,
                                        unselectedTextColor = colors.navInactive,
                                        indicatorColor = colors.navIndicator
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { paddingValues ->
            AppNavHost(
                navController = navController,
                startDestination = startDestination!!,
                switchTab = switchTab,
                pendingSettingsDestination = pendingSettingsDestination,
                onSetPendingSettingsDestination = { pendingSettingsDestination = it },
                pendingVoicePhrase = pendingVoicePhrase,
                onSetPendingVoicePhrase = { pendingVoicePhrase = it },
                showUpdateBadge = showUpdateBadge,
                onMarkChangelogSeen = markChangelogSeen,
                modifier = Modifier.padding(paddingValues),
            )
        }
    }
}

@Composable
private fun AppNavigationRail(
    currentDestination: NavDestination?,
    showSettingsBadge: Boolean,
    onSelect: (Screen) -> Unit,
) {
    val colors = BydTheme.colors
    val renderRailItem: @Composable (Screen, Modifier) -> Unit = { screen, itemModifier ->
        val isSelected = currentDestination?.hierarchy?.any { it.route == screen.route } == true
        val contentColor = if (isSelected) colors.brand else colors.navInactive
        Column(
            modifier = itemModifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .semantics { selected = isSelected }
                .clickable(role = Role.Tab, onClick = { onSelect(screen) }),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 52.dp, height = 32.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (isSelected) colors.navIndicator else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                NavTabIconBox(
                    icon = screen.icon,
                    contentDescription = null,
                    showDot = showSettingsBadge && screen == Screen.Settings,
                    tint = contentColor,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(screen.labelRes),
                color = contentColor,
                fontSize = 11.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Row(
        modifier = Modifier
            .width(NavRailWidth)
            .fillMaxHeight()
            .background(colors.navBarBackground)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(vertical = 8.dp, horizontal = 4.dp),
        ) {
            if (maxHeight < 360.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    NavTabs.forEach { screen ->
                        renderRailItem(screen, Modifier.heightIn(min = 56.dp))
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    NavTabs.forEach { screen ->
                        renderRailItem(screen, Modifier.weight(1f))
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(colors.cardBorder)
        )
    }
}

@Composable
private fun NavTabIconBox(
    icon: ImageVector,
    contentDescription: String?,
    showDot: Boolean,
    tint: Color? = null,
) {
    val colors = BydTheme.colors
    Box(
        modifier = Modifier.size(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (tint != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(24.dp),
            )
        }
        if (showDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.brand),
            )
        }
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    startDestination: String,
    switchTab: (String) -> Unit,
    pendingSettingsDestination: SettingsDestination?,
    onSetPendingSettingsDestination: (SettingsDestination?) -> Unit,
    pendingVoicePhrase: String?,
    onSetPendingVoicePhrase: (String?) -> Unit,
    showUpdateBadge: Boolean,
    onMarkChangelogSeen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier
    ) {
        composable(Screen.Assistant.route) {
            AssistantTabScreen(
                onNavigateToAgentChat = { navController.navigate("agent_chat") },
                onNavigateToVoiceJournal = { navController.navigate("voice_journal") },
                // "Teach this phrase": jump to Automation with the heard phrase prefilled into a new
                // voice-trigger rule. This is the correction loop -- the alternative today is finding
                // the phrase in the journal, then building the rule from scratch.
                onTeach = { phrase ->
                    onSetPendingVoicePhrase(phrase)
                    switchTab(Screen.Automation.route)
                },
            )
        }
        composable(Screen.Automation.route) {
            AutomationScreen(
                pendingVoicePhrase = pendingVoicePhrase,
                onConsumePendingVoicePhrase = { onSetPendingVoicePhrase(null) },
            )
        }
        composable(Screen.Settings.route) {
            SettingsScreen(
                onNavigateToAgentChat = { navController.navigate("agent_chat") },
                onNavigateToVoiceJournal = { navController.navigate("voice_journal") },
                onNavigateToTariffPeriods = { navController.navigate("tariff_periods") },
                onOpenAssistantTab = { switchTab(Screen.Assistant.route) },
                pendingDestination = pendingSettingsDestination,
                onConsumePendingDestination = { onSetPendingSettingsDestination(null) },
                showUpdateBadge = showUpdateBadge,
                onDismissUpdateBadge = onMarkChangelogSeen,
                onOpenChangelog = {
                    navController.navigate(ROUTE_INAPP_CHANGELOG) { launchSingleTop = true }
                },
                onOpenUserGuide = {
                    navController.navigate(ROUTE_INAPP_GUIDE) { launchSingleTop = true }
                },
                onOpenYearInReview = {
                    navController.navigate(ROUTE_YEAR_IN_REVIEW) { launchSingleTop = true }
                },
            )
        }
        composable(ROUTE_INAPP_CHANGELOG) {
            ChangelogScreen(
                onBack = { navController.popBackStack() },
                onMarkSeen = onMarkChangelogSeen,
            )
        }
        composable(ROUTE_INAPP_GUIDE) {
            UserGuideScreen(
                onBack = { navController.popBackStack() },
                onNavigateTarget = { target ->
                    when (target) {
                        is DocsNavigationTarget.OpenTab -> {
                            navController.popBackStack()
                            switchTab(target.route)
                        }
                        is DocsNavigationTarget.OpenSettings -> {
                            navController.popBackStack()
                            onSetPendingSettingsDestination(target.destination)
                            switchTab(Screen.Settings.route)
                        }
                        DocsNavigationTarget.OpenTariffPeriods -> {
                            if (runCatching { navController.getBackStackEntry(Screen.Settings.route) }.isFailure) {
                                switchTab(Screen.Settings.route)
                            }
                            navController.navigate("tariff_periods") { launchSingleTop = true }
                        }
                    }
                },
            )
        }
        composable(ROUTE_YEAR_IN_REVIEW) {
            YearInReviewScreen(onBack = { navController.popBackStack() })
        }
        composable("tariff_periods") { entry ->
            // The settings entry's own view model: the periods list, the recalc status and
            // the summary line under the «Открыть» button all live in that one instance.
            val settingsEntry = remember(entry) { navController.getBackStackEntry(Screen.Settings.route) }
            com.dika.app.ui.settings.TariffPeriodsScreen(
                onBack = { navController.popBackStack() },
                viewModel = hiltViewModel(settingsEntry),
            )
        }
        composable("agent_chat") {
            com.dika.app.ui.debug.AgentChatScreen(onBack = { navController.popBackStack() })
        }
        composable("voice_journal") {
            com.dika.app.ui.debug.VoiceJournalScreen(onBack = { navController.popBackStack() })
        }
    }
}

@Composable
private fun PostInstallReminderDialog(version: String, onDismiss: () -> Unit) {
    val colors = BydTheme.colors
    val context = LocalContext.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        ScaledDialogContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ) { /* absorb */ }
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BydModalHeader(
                            title = stringResource(R.string.nav_autostart_dialog_title, version),
                            onClose = onDismiss,
                        )
                        Text(
                            stringResource(R.string.nav_autostart_dialog_body),
                            color = colors.textSecondary,
                            fontSize = 14.sp,
                        )
                        Button(
                            onClick = {
                                com.dika.app.util.AutostartScreen.open(context)
                                onDismiss()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.brandStrong,
                                contentColor = colors.onBrand,
                            ),
                        ) {
                            Text(
                                stringResource(R.string.nav_autostart_dialog_button),
                                color = colors.onBrand,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}
