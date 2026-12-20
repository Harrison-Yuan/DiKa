package com.dika.app.agent

import android.content.Context
import android.content.SharedPreferences
import com.dika.app.cluster.ClusterVoiceControl
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.RuleDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.remote.InsightsManager
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.repository.PlaceRepository
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.domain.battery.BatteryStateRepository
import com.dika.app.domain.calculator.RangeCalculator
import com.dika.app.voice.VoiceGate
import com.dika.voice.core.VoiceLanguage
import io.mockk.every
import io.mockk.mockk

/**
 * A context whose assistant speaks Russian: these fixtures quote localized confirmations, geocoding
 * queries and weather wording in Russian, while a head unit with no stored preference now defaults
 * to Chinese.
 */
fun russianVoiceContext(): Context {
    val prefs = mockk<SharedPreferences>(relaxed = true) {
        every { getString(VoiceLanguage.PREF_KEY, null) } returns VoiceLanguage.RU.code
    }
    return mockk<Context>(relaxed = true) {
        every { getSharedPreferences("voice", Context.MODE_PRIVATE) } returns prefs
    }
}

/** A context whose assistant speaks Chinese: the default language of this China-targeted build. */
fun chineseVoiceContext(): Context {
    val prefs = mockk<SharedPreferences>(relaxed = true) {
        every { getString(VoiceLanguage.PREF_KEY, null) } returns VoiceLanguage.ZH.code
    }
    return mockk<Context>(relaxed = true) {
        every { getSharedPreferences("voice", Context.MODE_PRIVATE) } returns prefs
    }
}

/**
 * Builds [AgentTools] for tests: every dependency defaults to a relaxed mock,
 * a test passes by name only the mocks it configures (or wants strict).
 * One parameter per constructor argument of [AgentTools], hence the long list.
 */
@Suppress("LongParameterList")
fun agentTools(
    gate: VoiceGate = mockk(relaxed = true),
    batteryStateRepository: BatteryStateRepository = mockk(relaxed = true),
    rangeCalculator: RangeCalculator = mockk(relaxed = true),
    tripDao: TripDao = mockk(relaxed = true),
    chargeDao: ChargeDao = mockk(relaxed = true),
    actionDispatcher: ActionDispatcher = mockk(relaxed = true),
    ruleDao: RuleDao = mockk(relaxed = true),
    automationEngine: AutomationEngine = mockk(relaxed = true),
    placeRepository: PlaceRepository = mockk(relaxed = true),
    weatherClient: WeatherClient = mockk(relaxed = true),
    openRouterClient: OpenRouterClient = mockk(relaxed = true),
    settingsRepository: SettingsRepository = mockk(relaxed = true),
    context: Context = russianVoiceContext(),
    clusterVoiceControl: ClusterVoiceControl = mockk(relaxed = true),
    chargerSearchClient: ChargerSearchClient = mockk(relaxed = true),
    insightsManager: InsightsManager = mockk(relaxed = true),
    llmConnections: LlmConnectionResolver = mockk(relaxed = true),
): AgentTools = AgentTools(
    gate, batteryStateRepository, rangeCalculator, tripDao, chargeDao, actionDispatcher, ruleDao,
    automationEngine, placeRepository, weatherClient, openRouterClient,
    settingsRepository, context, clusterVoiceControl, chargerSearchClient,
    insightsManager, llmConnections,
)
