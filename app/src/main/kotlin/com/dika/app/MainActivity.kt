package com.dika.app

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.resolveUiLanguage
import com.dika.app.data.settings.voiceSettingsOf
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.service.TrackingService
import com.dika.app.service.UpdateChecker
import com.dika.app.ui.components.ConsumptionThresholds
import com.dika.app.ui.components.LocalConsumptionThresholds
import com.dika.app.ui.navigation.AppNavigation
import com.dika.app.ui.restore.PostRestoreDialog
import com.dika.app.ui.restore.PostRestoreViewModel
import com.dika.app.ui.theme.DiKaTheme
import com.dika.app.ui.theme.ThemeModeController
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var updateChecker: UpdateChecker
    @Inject lateinit var themeModeController: ThemeModeController
    private val postRestoreViewModel: PostRestoreViewModel by viewModels()

    companion object {
        private const val TAG = "MainActivity"
        private const val PERMISSION_REQUEST_CODE = 1001
        private const val BACKGROUND_LOCATION_REQUEST_CODE = 1002
    }

    override fun attachBaseContext(newBase: Context) {
        // Cold-start: read stored language and wrap baseContext with a Configuration
        // that already has the right locale. Without this, initial layouts paint in
        // the system locale for one frame before AppCompat catches up.
        val lang = resolveUiLanguage(
            newBase.getSharedPreferences(LocalePreferences.FILE, Context.MODE_PRIVATE)
                .getString(LocalePreferences.KEY_LANG, null)
        )
        val locale = Locale.forLanguageTag(lang)
        Locale.setDefault(locale)
        val cfg = Configuration(newBase.resources.configuration).apply { setLocale(locale) }
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        themeModeController.onAndroidUiModeChanged(resources.configuration.uiMode)
        enableEdgeToEdge()
        requestPermissionsIfNeeded()

        setContent { MainContent() }
    }

    @Composable
    private fun MainContent() {
        val thresholds by produceState(initialValue = ConsumptionThresholds.Default) {
            settingsRepository.observeConsumptionThresholds().collect { (good, bad) ->
                value = ConsumptionThresholds(good = good, bad = bad)
            }
        }

        // Runtime locale switch: listen to LocalePreferences via SharedPreferences, keep the
        // Activity's own Resources in sync (applyAppLanguage already asked AppCompat for the new
        // locale, but this Activity handles locale in configChanges so nothing rebuilds it) and
        // bump `lang`, which re-provides LocalConfiguration below.
        val prefs = remember {
            applicationContext.getSharedPreferences(
                LocalePreferences.FILE, Context.MODE_PRIVATE
            )
        }
        var lang by remember {
            mutableStateOf(resolveUiLanguage(prefs.getString(LocalePreferences.KEY_LANG, null)))
        }
        var fontScale by remember { mutableStateOf(LocalePreferences.readFontScale(prefs)) }
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, changedKey ->
                if (changedKey == LocalePreferences.KEY_FONT_SCALE) {
                    fontScale = LocalePreferences.readFontScale(p)
                }
                if (changedKey == LocalePreferences.KEY_LANG) {
                    val newLang = resolveUiLanguage(p.getString(changedKey, null))
                    if (newLang != lang) {
                        val locale = Locale.forLanguageTag(newLang)
                        Locale.setDefault(locale)
                        val res = resources
                        val cfg = Configuration(res.configuration).apply { setLocale(locale) }
                        @Suppress("DEPRECATION")
                        res.updateConfiguration(cfg, res.displayMetrics)
                        lang = newLang
                    }
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

        val baseConfig = LocalConfiguration.current
        val localizedConfig = remember(lang, baseConfig) {
            Configuration(baseConfig).apply {
                setLocale(Locale.forLanguageTag(lang))
            }
        }
        val isDark by themeModeController.isDark.collectAsState()

        DiKaTheme(darkTheme = isDark, fontScale = fontScale) {
            // Hot switch, no rebuild: stringResource() consumes LocalConfiguration together with
            // LocalContext, so a Configuration that differs only by locale invalidates every text
            // node in place and they re-read the reconfigured Activity resources. Nothing is
            // disposed here, so scroll position, open dialogs and field state survive the switch.
            CompositionLocalProvider(
                LocalConfiguration provides localizedConfig,
                LocalConsumptionThresholds provides thresholds,
            ) {
                AppNavigation(
                    updateChecker = updateChecker,
                )
                PostRestoreDialog(postRestoreViewModel)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        themeModeController.onAndroidUiModeChanged(newConfig.uiMode)
    }

    private fun requestPermissionsIfNeeded() {
        val permissions = mutableListOf<String>()
        // The assistant is on from the first launch, so the microphone is the one thing that actually
        // blocks it. Asking here rather than waiting for the readiness panel's fix button is the
        // difference between "install it and press the wheel key" and "install it and go hunting".
        if (voiceSettingsOf(this).read().voiceEnabled &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }

        if (permissions.isNotEmpty()) {
            Log.d(TAG, "Requesting permissions: $permissions")
            ActivityCompat.requestPermissions(this, permissions.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            // Base permissions granted, check background location
            requestBackgroundLocationIfNeeded()
            startTrackingService()
        }
    }

    /**
     * On Android 10+ (API 29+), ACCESS_BACKGROUND_LOCATION must be requested
     * SEPARATELY after ACCESS_FINE_LOCATION is granted. Without it, the
     * foreground service GPS does not work when the activity is not visible.
     */
    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "Requesting ACCESS_BACKGROUND_LOCATION separately")
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                BACKGROUND_LOCATION_REQUEST_CODE
            )
        }
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            PERMISSION_REQUEST_CODE -> {
                val denied = mutableListOf<String>()
                permissions.forEachIndexed { index, permission ->
                    if (grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED) {
                        Log.i(TAG, "Permission granted: $permission")
                    } else {
                        Log.w(TAG, "Permission denied: $permission")
                        denied.add(permission)
                    }
                }
                if (denied.isNotEmpty()) {
                    Log.w(TAG, "Starting TrackingService with denied permissions: $denied")
                }
                // Now request background location (must be after fine location)
                requestBackgroundLocationIfNeeded()
                startTrackingService()
            }
            BACKGROUND_LOCATION_REQUEST_CODE -> {
                val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Log.i(TAG, "Background location granted — GPS will work in background")
                } else {
                    Log.w(TAG, "Background location denied — GPS may not work when app is hidden")
                }
            }
        }
    }

    private fun startTrackingService() {
        TrackingService.start(this, com.dika.app.service.AutostartTrace.TRIGGER_ACTIVITY)
    }
}
