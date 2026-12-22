package com.dika.app.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dika.app.R
import com.dika.app.ui.theme.BydTheme

/**
 * Settings -> Help & About:
 * App version (with 7-tap hidden Smart Home unlock), update check, built-in release notes & user guide,
 * and diagnostic resets.
 */
@Composable
internal fun HelpAboutSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    showUpdateBadge: Boolean = false,
    onOpenChangelog: () -> Unit = {},
    onOpenUserGuide: () -> Unit = {},
    onOpenYearInReview: () -> Unit = {},
) {
    val colors = BydTheme.colors
    val context = LocalContext.current

    SectionHeader(text = stringResource(R.string.settings_update_dialog_title))
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingToggleRow(
                title = stringResource(R.string.settings_update_check_toggle_label),
                traceId = "update_check",
                description = stringResource(R.string.settings_update_check_toggle_description),
                checked = state.autoCheckUpdates,
                onCheckedChange = { viewModel.setAutoCheckUpdates(it) },
            )
            SettingDivider()
            SettingActionRow(
                title = stringResource(R.string.settings_update_check_button),
                buttonLabel = stringResource(R.string.settings_update_check_button),
                onClick = { viewModel.showUpdateDialog() },
            )
        }
    }

    SectionHeader(text = stringResource(R.string.settings_help_guides_header))
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_help_guides_desc),
                color = colors.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            HelpDocsActionRow(
                title = stringResource(R.string.docs_changelog_title),
                subtitle = stringResource(R.string.docs_changelog_subtitle),
                icon = Icons.Outlined.NewReleases,
                badge = if (showUpdateBadge) stringResource(R.string.docs_badge_new) else null,
                onClick = onOpenChangelog,
            )
            HelpDocsActionRow(
                title = stringResource(R.string.docs_guide_title),
                subtitle = stringResource(R.string.docs_guide_subtitle),
                icon = Icons.AutoMirrored.Outlined.MenuBook,
                badge = null,
                onClick = onOpenUserGuide,
            )
            HelpDocsActionRow(
                title = stringResource(R.string.yir_settings_title),
                subtitle = stringResource(R.string.yir_settings_subtitle),
                icon = Icons.Outlined.AcUnit,
                badge = null,
                onClick = onOpenYearInReview,
            )
        }
    }

    SectionHeader(text = stringResource(R.string.settings_about_header))
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_about_version_label),
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "v${state.appVersion}",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                )
            }
            SettingDivider()
            Text(
                text = stringResource(R.string.settings_copyright),
                color = colors.textSecondary,
                fontSize = 14.sp,
            )
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Harrison-Yuan/DiKa")),
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "github.com/Harrison-Yuan/DiKa",
                    color = colors.accentBlue,
                    fontSize = 14.sp,
                    textDecoration = TextDecoration.Underline,
                )
            }
            Text(
                text = stringResource(R.string.settings_weather_attribution),
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
    }

    DiagnosticResetsCard(viewModel = viewModel)
}

@Composable
private fun HelpDocsActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badge: String?,
    onClick: () -> Unit,
) {
    val colors = BydTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Surface(
        shape = shape,
        color = colors.cardSurface,
        border = BorderStroke(1.dp, if (badge != null) colors.brandBorder else colors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(22.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!badge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colors.brandBg,
                    border = BorderStroke(1.dp, colors.brandBorder),
                ) {
                    Text(
                        text = badge,
                        color = colors.brand,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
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
