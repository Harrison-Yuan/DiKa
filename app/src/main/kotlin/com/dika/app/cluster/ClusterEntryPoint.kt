package com.dika.app.cluster

import com.dika.app.data.autoservice.AdbRestoreManager
import com.dika.app.data.autoservice.CloudOverWifiManager
import com.dika.app.data.camera.CameraStateMonitor
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.hud.HudCheck
import com.dika.app.hud.HudController
import com.dika.app.split.SplitPreferences
import com.dika.voice.session.VoiceController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Bridges the @Singleton HelperClient/HelperBootstrap/VoiceController/HudController/SplitPreferences/AdbRestoreManager
 * into SteeringWheelKeyService and SettingsScreen composables (framework-instantiated, not Hilt).
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ClusterEntryPoint {
    fun helperClient(): HelperClient
    fun helperBootstrap(): HelperBootstrap
    fun voiceController(): VoiceController
    fun hudController(): HudController
    fun splitPreferences(): SplitPreferences
    fun adbRestoreManager(): AdbRestoreManager
    fun cloudOverWifiManager(): CloudOverWifiManager
    fun cameraStateMonitor(): CameraStateMonitor
    fun hudCheck(): HudCheck
}
