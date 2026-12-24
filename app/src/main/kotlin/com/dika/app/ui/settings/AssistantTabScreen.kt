package com.dika.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dika.app.R
import com.dika.app.diagnostics.DeviceCode
import com.dika.app.ui.theme.BydTheme
import com.dika.app.ui.theme.bydScreenBackground

/**
 * Standalone tab wrapper around the voice assistant.
 *
 * It is the console of the product, not a settings page: the screen opens on whether the voice loop
 * works and what the last round did, and the configuration lives behind them.
 */
@Composable
fun AssistantTabScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    console: AssistantConsoleViewModel = hiltViewModel(),
    onNavigateToAgentChat: () -> Unit = {},
    onNavigateToVoiceJournal: () -> Unit = {},
    onTeach: (String) -> Unit = {},
) {
    val colors = BydTheme.colors
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()

    // The three framework queries (key binding, overlay grant, microphone permission) have no
    // observable to subscribe to, and two of them change by leaving this screen: granting the overlay
    // opens a system page, and the accessibility binding is what the firmware force-stops on Android
    // 10. Re-read them on every resume so returning from a grant always shows the new truth.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) console.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bydScreenBackground()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_section_assistant_title),
                color = colors.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            VehicleCodePill(code = DeviceCode.get(context))
        }
        VoiceSettingsContent(
            state = state,
            viewModel = viewModel,
            console = console,
            onNavigateToVoiceJournal = onNavigateToVoiceJournal,
            onNavigateToAgentChat = onNavigateToAgentChat,
            onTeach = onTeach,
            paneScrollState = scrollState,
        )
    }
}

/** Home-page unit code: tap copies it so a bug report can name this car without digging in Settings. */
@Composable
private fun VehicleCodePill(code: String, modifier: Modifier = Modifier) {
    val colors = BydTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val copied = stringResource(R.string.assistant_vehicle_code_copied)
    val description = stringResource(R.string.assistant_vehicle_code_desc, code)
    val shape = RoundedCornerShape(999.dp)
    Surface(
        shape = shape,
        color = colors.brandBg,
        border = BorderStroke(1.dp, colors.brandBorder),
        modifier = modifier
            .clip(shape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
            }
            .clickable(role = Role.Button) {
                clipboard.setText(AnnotatedString(code))
                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(
                text = stringResource(R.string.assistant_vehicle_code_label),
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = code,
                color = colors.brand,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.2.sp,
            )
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
