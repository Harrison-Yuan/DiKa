package com.dika.app.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the app's baseline profile from a real device or emulator:
 * `./gradlew :app:generateBaselineProfile` (API 33+ device or rooted older unit).
 * The generated rules cover cold start (MainActivity + Compose first frame) and are also
 * included in the startup profile for dex layout optimization.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(
        packageName = "com.dika.app",
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
        // Let the Compose first frame and the initial dashboard data binding settle.
        Thread.sleep(3_000)
    }
}
