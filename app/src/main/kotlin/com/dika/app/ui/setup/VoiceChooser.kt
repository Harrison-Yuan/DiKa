package com.dika.app.ui.setup

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dika.app.R
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.ui.onlineSourceUi
import com.dika.app.ui.theme.BydTheme

import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.displayLanguages
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import com.dika.voice.tts.pack.VendorVoicePack
import com.dika.voice.core.VoiceGender

/** TTS source tiles available for [language], in VoiceChooser display order. */
fun ttsSourcesFor(language: VoiceLanguage): List<String> = buildList {
    if (TtsVoiceCatalog.ALL.any { it.speaks(language) }) {
        add(TtsRouter.OFFLINE)
    }
    OnlineVoiceCatalog.ALL.filter { OnlineVoiceCatalog.supports(it, language) }.forEach { add(it) }
}

/**
 * Whether the preview listen button for an online TTS [source] can play audio right now:
 * a key-backed source needs its key (MiniMax); keyless sources (Edge) only need support for
 * the language.
 */
fun onlinePreviewAvailable(
    source: String,
    language: VoiceLanguage,
    minimaxKeySet: Boolean,
): Boolean = OnlineVoiceCatalog.supports(source, language) &&
    (!OnlineVoiceCatalog.requiresKey(source) || minimaxKeySet)

/**
 * Reusable voice picker shared between the setup wizard's VOICE step and the manual Voice settings
 * page. Lists every local voice pack and every online source the assistant language supports;
 * the picked row itself decides the voice (local rows carry their own speaker gender).
 */
@Composable
fun VoiceChooser(
    selectedVoiceId: String,
    selectedSource: String,
    readyVoices: Set<String>,
    downloadProgress: Map<String, Int>,
    downloadFailed: Set<String>,
    minimaxKeySet: Boolean,
    onSelectOffline: (String) -> Unit,
    onSelectOnline: (String) -> Unit,
    onListenOffline: (String) -> Unit,
    onListenOnline: (String) -> Unit,
    modifier: Modifier = Modifier,
    voiceLanguage: VoiceLanguage = VoiceLanguage.RU,
    // Settings pass this so a downloaded local voice can be removed; the wizard leaves it null.
    onDeleteOffline: ((String) -> Unit)? = null,
    // Wizard in OFFLINE mode hides the online column so the user stays on local voices.
    showOnline: Boolean = true,
    // False when the head unit has no Android TTS engine: the system-voice row is shown but
    // disabled with the reason, instead of silently falling back after selection.
    systemTtsAvailable: Boolean = true,
    // 已导入的外部语音包音色：它们和离线音色并列可选，回复时由厂商内核出声。
    vendorVoices: List<VendorVoicePack> = emptyList(),
    onSelectVendor: (String) -> Unit = {},
    onListenVendor: (String) -> Unit = {},
    onDeleteVendor: (String) -> Unit = {},
) {
    val colors = BydTheme.colors
    val availableSources = ttsSourcesFor(voiceLanguage)
    // 556: the offline column is the full language-pack list — packs installed on the car first
    // (read from disk via readyVoices), then the rest of the catalog so a missing pack can still be
    // downloaded. Not filtered by the assistant language or speaker gender any more.
    val localVoices = TtsVoiceCatalog.ALL.filter { it.id in readyVoices }
    val remoteVoices = TtsVoiceCatalog.ALL.filter { it.id !in readyVoices }
    val offlineVoices = localVoices + remoteVoices
    val showOfflineCol = offlineVoices.isNotEmpty() || vendorVoices.isNotEmpty()
    val onlineSources = availableSources.filter { it != TtsRouter.OFFLINE }
    val showOnlineCol = showOnline && onlineSources.isNotEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (showOfflineCol) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SetupSectionCaption(stringResource(R.string.setup_voice_offline_heading))
                    offlineVoices.forEach { voice ->
                        val ready = voice.id in readyVoices
                        val progress = downloadProgress[voice.id]
                        val failed = voice.id in downloadFailed
                        val voiceGenderWord = stringResource(
                            if (voice.gender == VoiceGender.FEMALE) R.string.setup_voice_gender_word_female
                            else R.string.setup_voice_gender_word_male,
                        )
                        SetupOptionCard(
                            title = stringResource(voice.labelRes, voice.speakerId),
                            description = stringResource(
                                R.string.setup_voice_local_meta_lang,
                                voice.displayLanguages(),
                                voiceGenderWord,
                                voice.sizeMb,
                            ),
                            selected = selectedSource == TtsRouter.OFFLINE && selectedVoiceId == voice.id,
                            centerVertically = true,
                            onClick = {
                                Trace.event(TraceArea.USER, "setup_voice_select", "id" to voice.id)
                                onSelectOffline(voice.id)
                            },
                            extraContent = if (progress != null || failed) {
                                {
                                    if (progress != null) {
                                        LinearProgressIndicator(
                                            progress = { (progress / 100f).coerceIn(0f, 1f) },
                                            color = colors.brand,
                                            trackColor = colors.cardSurface,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 6.dp)
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                        )
                                        Text(
                                            text = stringResource(R.string.settings_voice_model_downloading, progress),
                                            color = colors.textSecondary,
                                            fontSize = 12.sp,
                                        )
                                    } else if (failed) {
                                        Text(
                                            text = stringResource(R.string.setup_voice_download_failed),
                                            color = colors.socRed,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                            } else null,
                            trailing = {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    VoicePlayButton(
                                        enabled = true,
                                        onClick = {
                                            Trace.event(TraceArea.USER, "setup_voice_listen", "id" to voice.id)
                                            onListenOffline(voice.id)
                                        },
                                    )
                                    if (ready && onDeleteOffline != null) {
                                        VoiceDeleteButton(
                                            onClick = {
                                                Trace.event(TraceArea.USER, "settings_voice_delete", "id" to voice.id)
                                                onDeleteOffline(voice.id)
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    }
                    // 导入的外部语音包与离线音色并列：选中即由该包的内核朗读回复。
                    if (vendorVoices.isNotEmpty()) {
                        SetupSectionCaption(stringResource(R.string.setup_voice_vendor_heading))
                        vendorVoices.forEach { voice ->
                            SetupOptionCard(
                                title = voice.displayName,
                                description = stringResource(
                                    R.string.setup_voice_vendor_meta,
                                    voice.engine,
                                    voice.sampleRate / 1000,
                                ),
                                selected = selectedSource == TtsRouter.OFFLINE && selectedVoiceId == voice.id,
                                centerVertically = true,
                                onClick = {
                                    Trace.event(TraceArea.USER, "setup_voice_select", "id" to voice.id)
                                    onSelectVendor(voice.id)
                                },
                                trailing = {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        VoicePlayButton(
                                        enabled = true,
                                        onClick = {
                                            Trace.event(TraceArea.USER, "setup_voice_listen", "id" to voice.id)
                                            onListenVendor(voice.id)
                                        },
                                    )
                                    VoiceDeleteButton(
                                            onClick = {
                                                Trace.event(TraceArea.USER, "settings_vendor_tts_delete", "id" to voice.id)
                                                onDeleteVendor(voice.id)
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (showOnlineCol) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SetupSectionCaption(stringResource(R.string.setup_voice_online_heading))
                    onlineSources.forEach { source ->
                        val ui = onlineSourceUi(source) ?: return@forEach
                        val available = source != OnlineVoiceCatalog.SYSTEM || systemTtsAvailable
                        val configured = available && (!OnlineVoiceCatalog.requiresKey(source) || minimaxKeySet)
                        val preview = available && onlinePreviewAvailable(source, voiceLanguage, minimaxKeySet)
                        SetupOptionCard(
                            title = stringResource(ui.titleRes),
                            description = stringResource(
                                if (available) ui.descriptionRes else R.string.setup_voice_system_unavailable,
                            ),
                            selected = selectedSource == source,
                            enabled = configured,
                            centerVertically = true,
                            onClick = {
                                Trace.event(TraceArea.USER, "setup_voice_select", "id" to source)
                                onSelectOnline(source)
                            },
                            trailing = {
                                VoicePlayButton(
                                    enabled = preview,
                                    onClick = {
                                        Trace.event(TraceArea.USER, "setup_voice_listen", "id" to source)
                                        onListenOnline(source)
                                    },
                                )
                            },
                        )
                    }
                    if (showOfflineCol) {
                        Text(
                            text = stringResource(R.string.setup_voice_offline_fallback),
                            color = colors.textSecondary,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceDeleteButton(onClick: () -> Unit) {
    val colors = BydTheme.colors
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .border(1.dp, colors.cardBorder, CircleShape),
    ) {
        Icon(
            imageVector = Icons.Outlined.Delete,
            contentDescription = stringResource(R.string.setup_voice_delete_cd),
            tint = colors.socRed,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun VoicePlayButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = BydTheme.colors
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .border(1.dp, if (enabled) colors.cardBorder else colors.cardBorder.copy(alpha = 0.4f), CircleShape),
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = stringResource(R.string.setup_voice_listen_cd),
            tint = if (enabled) colors.brand else colors.textMuted,
            modifier = Modifier.size(24.dp),
        )
    }
}
