package com.dika.app.ui

import androidx.annotation.StringRes
import com.dika.app.R
import com.dika.voice.tts.online.OnlineVoiceCatalog

/** Presentation of an online TTS source: the descriptor adding a backend to the picker needs. */
data class OnlineSourceUi(
    val source: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
)

/** Online sources shown in the voice picker, in display order. */
val ONLINE_SOURCE_UI: List<OnlineSourceUi> = listOf(
    OnlineSourceUi(OnlineVoiceCatalog.MINIMAX, R.string.setup_voice_minimax_title, R.string.setup_voice_minimax_meta),
    OnlineSourceUi(OnlineVoiceCatalog.EDGE, R.string.setup_voice_edge_title, R.string.setup_voice_edge_meta),
    OnlineSourceUi(OnlineVoiceCatalog.SYSTEM, R.string.setup_voice_system_title, R.string.setup_voice_system_meta),
)

fun onlineSourceUi(source: String): OnlineSourceUi? =
    ONLINE_SOURCE_UI.firstOrNull { it.source == source }
