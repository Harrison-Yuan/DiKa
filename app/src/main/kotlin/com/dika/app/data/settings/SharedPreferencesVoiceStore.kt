package com.dika.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.dika.voice.core.VoiceKeyValueStore
import com.dika.voice.core.VoiceSettings
import com.dika.voice.core.VoiceSettingsKeys
import com.dika.voice.core.VoiceSettingsRepository

/** SharedPreferences("voice") 适配器：voice-core 不依赖 Android 存储实现。 */
class SharedPreferencesVoiceStore(private val prefs: SharedPreferences) : VoiceKeyValueStore {

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)

    override fun getFloat(key: String, default: Float): Float = prefs.getFloat(key, default)

    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)

    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()

    override fun putFloat(key: String, value: Float) = prefs.edit().putFloat(key, value).apply()

    override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()

    override fun putRaw(key: String, value: Any) {
        val editor = prefs.edit()
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            else -> editor.putString(key, value.toString())
        }
        editor.apply()
    }

    override fun observe(onChange: () -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

fun voiceSettingsStore(context: Context): SharedPreferencesVoiceStore =
    SharedPreferencesVoiceStore(
        context.getSharedPreferences(VoiceSettingsKeys.PREFS_NAME, Context.MODE_PRIVATE),
    )

/** 同步读取门面，供无障碍服务、诊断与服务生命周期等非 Hilt 路径使用。 */
fun voiceSettingsOf(context: Context): VoiceSettings = VoiceSettings(voiceSettingsStore(context))

/** 测试/非单例场景直接构造响应式仓库；生产环境使用 Hilt 单例。 */
fun voiceSettingsRepositoryOf(context: Context): VoiceSettingsRepository =
    VoiceSettingsRepository(voiceSettingsStore(context))
