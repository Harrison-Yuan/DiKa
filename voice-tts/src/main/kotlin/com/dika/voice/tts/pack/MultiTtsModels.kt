package com.dika.voice.tts.pack

/** `engines.yaml` 中的一个引擎声明。 */
data class MultiTtsEngine(
    val code: String,
    val name: String = code,
    val type: String? = null,
    val url: String? = null,
)

/** `config.yaml` 中的一个 Speaker（MultiTTS 音色）。 */
data class MultiTtsSpeaker(
    val code: String,
    val name: String,
    val group: String,
    val gender: Int = 0,
    val locale: String? = null,
    val param: String? = null,
    val extendUI: String? = null,
    val desc: String? = null,
    val avatar: String? = null,
    val sampleRate: Int = 0,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val pitch: Float = 1f,
    val note: String? = null,
    val type: Int = 0,
)
