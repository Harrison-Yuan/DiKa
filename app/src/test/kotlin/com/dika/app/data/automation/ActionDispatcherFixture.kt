package com.dika.app.data.automation

import android.content.Context
import com.dika.app.car.AppCarProfileSource
import com.dika.app.cluster.ClusterVoiceControl
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.VehicleApi
import com.dika.app.split.SplitSessionManager
import com.dika.app.util.AppStrings
import com.dika.car.CarProfileSource
import com.dika.voice.input.MediaDuck
import com.dika.app.voice.VoiceAutomationActions
import io.mockk.mockk
import com.dika.voice.input.AudioCapture

/**
 * Builds [ActionDispatcher] for tests: every collaborator defaults to a relaxed mock,
 * a test passes by name only the ones it stubs, verifies or wants real or strict.
 * One parameter per constructor argument of [ActionDispatcher], hence the long list;
 * the two `dagger.Lazy` arguments are taken as plain objects and wrapped here.
 */
@Suppress("LongParameterList")
fun testDispatcher(
    vehicleApi: VehicleApi = mockk(relaxed = true),
    helper: HelperClient = mockk(relaxed = true),
    context: Context = mockk(relaxed = true),
    voiceActions: VoiceAutomationActions = mockk(relaxed = true),
    clusterVoiceControl: ClusterVoiceControl = mockk(relaxed = true),
    mediaDuck: MediaDuck = mockk(relaxed = true),
    splitSessionManager: SplitSessionManager = mockk(relaxed = true),
    appStrings: AppStrings = mockk(relaxed = true),
    carProfile: CarProfileSource = AppCarProfileSource(),
) = ActionDispatcher(
    vehicleApi, helper, context, dagger.Lazy { voiceActions }, clusterVoiceControl,
    mediaDuck, splitSessionManager, appStrings, carProfile,
)
