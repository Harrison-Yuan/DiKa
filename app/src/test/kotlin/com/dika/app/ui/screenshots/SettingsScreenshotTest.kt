package com.dika.app.ui.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.dika.app.ui.settings.SettingActionRow
import com.dika.app.ui.theme.BydTheme
import com.dika.app.ui.theme.DiKaTheme
import com.dika.app.ui.theme.bydScreenBackground
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Roborazzi screenshot tests for the shared settings components. Goldens live under
 * `app/src/test/screenshots/`; record with `./gradlew :app:recordRoborazziDebug` and verify in CI
 * with `./gradlew :app:verifyRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `settings action row dark`() {
        compose.setContent {
            DiKaTheme(darkTheme = true) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .bydScreenBackground()
                        .padding(16.dp),
                ) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = BydTheme.colors.cardSurfaceElevated),
                    ) {
                        SettingActionRow(
                            title = "All files access",
                            description = "Save exports into Download, read energydata trips and export logs to USB.",
                            buttonLabel = "Allow",
                            onClick = {},
                        )
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/settings_action_row_dark.png")
    }
}
