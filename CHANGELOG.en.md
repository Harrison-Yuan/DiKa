# Changelog

All notable changes to DiKa are listed here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/).

Full releases with APK builds: <https://github.com/Harrison-Yuan/DiKa/releases>.

## [Unreleased]

## [1.5.4] - 2027-01-01

### Added
- First-use DeepSeek guidance: when no key is configured, the assistant home shows a dismissible card explaining that offline commands (windows, climate, seats, volume and more) already work, and that connecting DeepSeek unlocks free-form questions, route planning, charger search and weather. "Connect DeepSeek" opens the connection page with the key panel already expanded (QR code or in-car input); "Not now" dismisses it for good.

### Changed
- The unconfigured status labels changed from "Works offline" / "Offline" to "Offline commands only" / "Offline only", and the missing-key prompt now points to Assistant → Connection in all 12 prompt languages.
- README gained an "接入 DeepSeek" section covering account sign-up, the API key, sending it from a phone by QR code and verification.

## [1.5.3] - 2027-01-01

### Fixed
- Fixed the crash when toggling password field visibility in settings: the Compose accessibility delegate reused a sealed `AccessibilityEvent` while switching password semantics, throwing `IllegalStateException: Cannot perform this action on a sealed instance` (located in the 1.5.2 owner log `TB54FE`). Toggling visibility or switching connection slots now recreates the field's semantics node to avoid the bug (still present in Compose 1.8/1.9, so upgrading does not help).

## [1.5.2] - 2026-12-29

### Fixed
- Fixed the process crash after enabling the wake word and the permanent wake disable after two crashes: the spotter config hard-coded `modelType = "zipformer"` while the bundled KWS model is `zipformer2`, so sherpa-onnx took the v1 loader and ended the process inside the native constructor because `attention_dims` metadata is absent (proven by the 1.5.1 owner logs: `prev_stage=spotter_build`, `mode=file`, all 4 files staged). The model type is no longer forced; sherpa-onnx reads it from the model's own metadata.
- Fixed the stall in fault-domain logcat capture: the snapshot used to dump the whole log buffer synchronously, taking 14–20 seconds on DiLink head units and blocking the spotter build and vehicle-write paths. It now reads only the last 400 lines with an 800 ms cap, keeping whatever was read on timeout; the boot report keeps its full window.

## [1.5.1] - 2026-12-28

### Added
- Wake spotter build observability: a dedicated 30-second spotter-build fault domain and a pre-build `logcat` snapshot; the previous process now stamps the `spotter_build` stage, the model route (`file` / `asset`) and the staged size, and the wake snapshot / diagnostic dump include the wake guard counters, `staged` and `prev_stage`. The next owner boot report will show `prev_stage=spotter_build` and `spotter_build: mode=...`, telling a native model-load crash apart from staging falling back to asset. `sherpa-onnx` and `WakeWord` are also added to the logcat fault-domain tags.

### Changed
- The default reply voice moved from the Microsoft Edge online voice to the local offline Chinese voice (AISHELL-3 number 1, `aishell3-1`). Edge, MiniMax and the head-unit system voice remain selectable on the voice page.

## [1.5.0] - 2026-12-24

### Fixed
- Fixed four report kinds (boot, wake, window, microphone probe) uploading vehicle data past the user's switch: BootScribe runs on a daemon thread while settings reads are suspending, so that gate was never wired. All four now go through one consent check, and an owner who turned uploading off is never silently re-enabled.
- Fixed online speech losing most of its audio: streaming the MP3 decode released the bulk of the samples during the feed phase, while the implementation only kept what `finish()` returned. The two phases are merged now, which is also what lets playback start early.
- Fixed a native exit in the middle of a long utterance being attributed to the wrong fault domain: the 12-second speech window had already expired by then, so `SHERPA_ONNX_EXIT` was recorded as BOOT or IDLE — the one piece of evidence that most belongs to the speech chain. An utterance now carries an explicit in-flight mark that is cleared only when it ends.

### Added
- Reports identify the head unit: vehicle brand, manufacturer, hardware platform, Android version and SDK, head-unit generation (DiLink 3-4 versus 5+, read from the SDK level) and a model key, all stored by the debug site. Before this, telling which car a report came from meant guessing from `X-Device-Model`.
- Fault-domain logcat captured at the moment of the anomaly: a confirmed failure runs one `logcat -d`, stores the slice in one small file, and lets it ride along inside the boot report that was going out anyway — no additional request. DiLink's logcat ring is only about 256 KB, so by the next boot the buffer holds the fresh process's start-up noise and the lines that explain a rejected window write are long gone; capturing at the anomaly is the only point where they still exist. The capture has its own throttle (20-minute cooldown, six a day) counted apart from the upload budget, because it costs a process and a few KB of flash, not bandwidth.
- The logcat filter window is three buckets instead of two (native fatal lines, then fault-domain lines, then this process). A vehicle write is handed to the helper daemon in another process, so neither the dead app's pid nor its package name ever matches the line where the BYD service refused it — reports could only ever show our own half of that conversation.
- The boot report states which activity phase this boot landed in (IDLE / SPEECH / VEHICLE_WRITE / BOOT) and counts which phases past anomalies happened in. The first decides whether a raw logcat window is worth arming; the second is the data that checks whether that decision was right.
- Log files in `Download` are deleted after 24 hours, keeping the newest of each family (up to seven days) so the one being read is not the one removed. A log that reached the server is deleted immediately instead of holding scarce head-unit flash until the next pass.

### Changed
- A car that works now sends nothing. A per-day budget (4 uploads / 6 MB / 512 KB on cellular / a three-hour cooldown per fault class) is persisted by UTC day, because the head unit restarts on every ignition and an in-memory counter resets itself. The window report and the microphone probe became local-only.
- MiniMax speech arrives as 64 kbps MP3 instead of raw PCM: a 40-character reply goes from roughly 420 KB to 35 KB, twelve times less of the owner's own data plan on a unit whose only link is its SIM. Edge stays at its 48 kbps MP3 — Opus arrives inside an Ogg container, which would mean writing a demuxer and paying more start-up latency to save a third.
- The phrase cache stores encoded bytes instead of decoded PCM16 (about eight times less flash for the same audio) and evicts on both file count (256) and bytes (8 MB) — on a head unit short of storage, a byte ceiling is the part that matters. The new `BTM2` layout still reads old `BTMP` entries, so an upgrade does not throw away the voices already downloaded.

### Removed
- Removed the "automatic log upload" switch from settings: reporting is on by default and budgets itself, so the owner is no longer asked to make a decision that no longer needs making. Devices that had it off stay off — the stored key is kept.

## [1.4.0] - 2026-12-24

### Fixed
- Fixed diagnostic upload noise and traffic: a historical CrashLog entry made every later boot upload the boot report again, so automatic upload now fires only on a fresh crash, early death or native speech death from this boot; the report carries the latest 40 Trace events and a wider logcat tail (80/16 lines). Log uploads are gzip-compressed, automatic uploads keep the first 64 KB diagnostic header plus the newest 4 MB and wait for Wi-Fi above 1 MB, while manual uploads stay complete.
- Fixed vehicle-code stability: concurrent generation is locked and an existing valid code is never regenerated; a fresh install derives it deterministically from `ANDROID_ID`, so clearing data or reinstalling on the same unit keeps the same code.
- Fixed the wake word still not listening on the car. Song Pro RAGJ76's log of 2026-12-23 shows three processes dying 1.5-2 s after `wake: spotter build start`, with neither `wake: started` nor `wake: start failed`, and the crash guard stuck at one interrupted load. Two causes:
  1. the spotter was the only engine in this app built through sherpa-onnx's **AssetManager** constructor, and that wrapper reports a refused config by returning a null pointer instead of throwing — the next native call takes the process with it. The four files under `assets/kws/` are now staged into `filesDir/kws-models/` and the spotter is built from absolute paths, exactly as ASR and TTS have always been.
  2. `ModelLoadGuard` was wiped at every process start: the "the phrase changed, so start over" test read `detectorWordId != word.id`, which is always true in a fresh process, so the evidence that the previous one died inside native code was erased, the guard could never reach its two-load threshold, and the app crash-looped instead of losing the wake word. Only a phrase switch observed **inside this process** now clears the marks (`phraseSwitch`); inherited counts survive, two interrupted loads retire the spotter, and the vehicle services stay up; a newly installed build gets its own allowance before that happens (`alignTo`), because an APK update keeps this prefs file.
- Fixed the wake word staying deaf in a parked car. The Song Pro DM-i reads `powerState=0` while it sits plugged in with the screen lit, and the wake gate called that ignition off — so a driver in his own car got no answer, with the snapshot saying `reason=ignition_off` (2026-12-23). An interactive head unit now counts as someone being there; a screen that is down (the car asleep) still leaves the microphone alone.
- Diagnostics: the recorded logcat now includes `sherpa-onnx` (the only place sherpa says why it refused a model), `libc:F` and `AndroidRuntime:E`, and the boot report's logcat tail became two windows — native crash lines first, then the dead process's own lines matched by its pid column. Our `WakeWord`/`SherpaTtsEngine` tags never name the package, so a restarted process flooded the single 40-line window and all three boot reports carried not one clue about the death.
- Fixed the crash that followed switching the wake word on: the keywords file was written with the phrase as text (`嗨迪卡 :2.0 #0.35 @嗨迪卡`), while none of the KWS model's 263 tokens is a Han character — sherpa-onnx answers an unknown token with `exit()`, so the process ended with no Java exception and no tombstone. The presets are now phoneme tokens (`h āi d í k ǎ`), and every phrase is checked token by token against tokens.txt before the spotter is built: an unspellable phrase is reported, never handed to native code.

- Fixed the offline Chinese voice mumbling: `noiseScale` and `noiseScaleW` shared one 0.2–0.8 curve, so the default "liveliness" of 33 sat at 0.398 on both and squeezed phoneme durations flat. The two curves are now calibrated apart, and the default lands on the values the VITS authors publish (0.675 / 0.775 ≈ 0.667 / 0.8); the slider's default position moved to 50, and installs that stored 33 get fuller durations from the new curve too.
- Fixed the 4-6 seconds the first voice press used to wait. Song Pro RAGJ76's log of 2026-12-23 shows `warm-wait ms=3939..6298`, all of it spent hashing 75-160 MB of models at start-up while recognition itself needed 93 ms (p50 of 67 samples). The hashes are now written together with a size+mtime sidecar (`ModelStamp`, a `.stamp` file next to each `sha256.txt`), and start-up asks only the cheap question: a sidecar that still agrees with the files on disk loads the model directly, while a mismatch — or an install old enough to have no sidecar — reads the hashes once and writes the sidecar. The guard's recovery path still verifies in full. A sidecar never claims a file is intact, that stays the hashes' job; it only says whether reading them has anything left to prove. This also added the attribution the single number could not give: `asr-prewarm stamp=… verify_ms=… load_ms=…` separates waiting on the disk from waiting on the native load.
- Fixed SenseVoice decoding English speech on the Mandarin branch. `OfflineSenseVoiceModelConfig.language` was hardcoded to `"zh"`, and this is exactly the archive the English interface upgrades to (`AsrModelSpec.upgradeForLanguage`), so an English driver was heard as Chinese. `zh` and `en` now pass their own value and anything else the archive does not speak is left empty for the model to decide, which is what the library recommends for an unset language. A language change rebuilds the recognizer for SenseVoice too, not only for Whisper: the routed engine cache is keyed by model spec, so the first language used to stick.
- Fixed a download that spent the owner's mobile data. When the recognition archive is not on disk, the session started by the steering-wheel key provisions it on the spot — so a driver never has to hunt for a download button — but that path handed the downloader `wifiAvailable = true` as a constant. On a car whose only link is its built-in SIM, one press therefore started a 74 MB transfer (111 MB for the ten Whisper languages) straight off the owner's plan. The README and `VoiceModelDownloads`' own documentation both described the gate; only the implementation was missing it. The network is now asked when the download would start, and re-asked every session. The test is "any attached or configured network is Wi-Fi", not "the default network is Wi-Fi": a head unit commonly keeps cellular as the default while the owner's hotspot is what actually carries the big files. The other silent transfer on the same path — re-fetching a voice whose archive moved on, some 30 MB a piece — goes through the same gate now; skipping it is invisible, the old archive keeps speaking and the next session on Wi-Fi updates it.

### Added
- The Assistant home header now shows a tappable six-letter unit code that copies to the clipboard, and the GitHub bug-report template asks for it.
- The debug site at debug.cosvast.com is now a read-only Vue 3 + Vite + Naive UI page: the home page clusters logs by vehicle code and opens paginated vehicle logs and raw content in dialogs. The server validates the unit code and head-unit model, rejects phone/emulator uploads, cleans unlabelled, duplicate and non-head-unit records, merges old test codes, accepts gzip uploads and keeps logs for 7 days.
- The wake word follows the agent's name: rename the agent in the same field and that name becomes what wakes it. The name field and the wake-word card both show the phrase that is live right now, and say why it fell back to a preset when the name cannot be spelled (letters of another script, a character the table lacks, a phrase too long). Chinese uses the common reading, polyphones get at most four readings; English names come from a CMUdict-derived table; digits read in Chinese («小3» listens for «小三»).
- `scripts/gen-wake-lexicon.py` regenerates the bundled `voice-input/src/main/assets/wake/` tables (Han→ppinyin, English→ARPAbet). Every entry is verified against the model's tokens.txt while it is generated, and a unit test re-checks the shipped data.

- The TTS engine now hands sherpa-onnx the jieba word dictionary (`dict/`) when the voice archive ships one. Without segmentation there is no tone sandhi for 一/不, no third-tone pairing and no pause placement — a sentence was read as separate characters. Rule FSTs are likewise listed only for files that really exist on disk: a missing FST is sherpa's `exit(-1)`, not an exception.
- Spoken Chinese text gets its units spoken as words: 22℃→22度, 15kWh→15度, 350km→350公里, 120 km/h→120公里每小时, 78%→百分之78, plus kPa/kW/h. Only a unit right after a number is rewritten, so "BMW" and "DM-i" stay intact.
- The offline Chinese voice list is a fresh pick: every one of the archive's **174 speakers** was rendered and listened to, and only **Voice 1, 6, 16, 32 and 69** survived. The number is the speakerId, which is how the voices are labeled in the app. All five share the one 30 MB AISHELL-3 archive and differ only in that id, so the download stays a single download. Genders are the measured fundamentals of the same render (258/267/258 Hz for 1/6/16 against 148/136 Hz for 32/69), so a male and a female assistant both still have an offline voice to choose.
- New online voice source "System voice": binds the head unit's built-in TTS engine (Android `TextToSpeech`), with no key and no network. The engine renders a sentence to a WAV file; the PCM then takes the same playback and fallback route as Edge/MiniMax. A unit without a TTS engine, or an engine that cannot speak the assistant language, reports not ready and the offline voice stays in use.
- A command is answered before the trailing silence runs out. `CommandEndpointer` ends a phrase after 350 ms of quiet once the words heard so far already are a complete command, instead of paying the VAD's 800 ms `minSilenceDuration` — which was chosen against mid-sentence splits and is charged to every phrase, including the «打开车窗» the driver finished half a second ago. On a car that recognizes in 93 ms, that tail is the wait between the driver and the car moving. Being wrong is cheap: every segment the session is handed still gets decoded, so a driver who continued with «…and close the sunroof» has his second command arrive as the next phrase, exactly as it does today when he pauses between two commands. The grammar is injected by the app layer (`NluParser.isCompleteCommand`), so voice-asr still knows nothing about NLU, and `vad-summary` carries an `early_ends` count that says whether the gate earns its risk on a given car.

### Changed
- The default TTS source is now **Microsoft Edge**: `DEFAULT_TTS_SOURCE` moved from `offline` to `edge`. A fresh install — and an old one still holding the removed `openai`/`gemini`/`seed` value — speaks with Microsoft's 24 kHz neural voices after the upgrade, **with no API key at all** (Chinese picks Xiaoxiao or Yunxi by the assistant's gender). Devices where the source was chosen by hand keep their choice, and a failed or timed-out online sentence still falls back to the offline voice. Edge ships 48 kbps MP3, so a 40-character reply costs ~54 KB — eight times less than MiniMax's current raw PCM (~420 KB).
- The voice-pack row in "what is still missing" became a fallback reminder: with an online source selected it keeps asking for the 30 MB offline pack until one is actually on disk (without it a network outage leaves only subtitles), and stops once any voice is installed.
- The offline synthesis speed is capped at 1.15x (online voices keep 1.4x): past that a small VITS checkpoint shortens vowels instead of pauses, and the rate slider's hint now says so.
- Choosing a preset wake word now turns name-following off in the same write, so the wake loop cannot read a "follow the name, but with the old preset id" half state.
- The wake path got its own `ModelLoadGuard` (separate `wake_load_guard` file, `interrupted_spotter_loads` counter): two deaths inside the spotter constructor stop further attempts and hand the car's own voice back. `BootScribe.noteStage` commits instead of applying, so a native `exit()` no longer loses the lifecycle breadcrumb.
- Recognition threads come from one budget instead of three hardcoded fours. `VoiceThreadBudget` decides per device: this fleet's trinket is 4 big + 4 little cores, so a recognizer gets 2 and the big cluster is not emptied under the always-on keyword spotter and the offline TTS. Four was a desktop number and is wrong in a car — the same process carries the wake word, synthesis and CAN traffic, the car's own assistant runs beside us under another uid, and recognition was never the bottleneck (93 ms p50, 204 ms p90). Over-threading buys scheduling contention, which shows up as a missed wake word, not as an earlier transcript.
- Live partial transcripts are rate limited. An offline model keeps no state between decodes, so every partial re-reads the whole phrase and a fixed 500 ms cadence makes the work grow with the square of how long the driver talks. The first three seconds of a phrase keep the plain cadence — a car command is spoken there, and the early end-of-phrase gate can only judge fresh text — after which each interval doubles (four base steps at most), and past 15 s, where the VAD closes a phrase anyway, partials stop and the phrase is decoded once at close. Decoding only a tail window was deliberately not done: it would make text that is already on the screen disappear, which confuses a driver more than a slower line.

### Removed
- The named offline Chinese voices Xiaochuan (sid 40) and Xiao'ai (sid 0) are gone, and the default offline voice is now Voice 1. An install that stored `tts_voice=aishell3-m` / `aishell3-f` falls back through the existing "unknown id returns the default" rule, so no migration code was needed; the model directory is unchanged and the downloaded 30 MB is reused.
- Removed the Piper (Xiao Ya / Chao Wen) offline voice line: the 22 kHz single-speaker archives load and synthesize 9–10x slower than AISHELL-3 on the head unit's CPU, which is unfit for a car. The pluggable model-family abstraction (`TtsModelKind`) stays; the catalog is back to the five AISHELL-3 voices.


## [1.3.0] - 2026-12-22

### Removed
- Removed "BYD cloud over Wi-Fi": it required a Chinese VPN for cars on the new BYD servers and is not usable in China. The setting, help and status strings, `CloudOverWifiManager`, its ADB command allowlist, diagnostic dump line, strings and tests are gone; `AdbOnDeviceClient` now only allows the fixed commands needed by the write barrier.
- Removed the widget "Hide over YouTube" toggle with its preference, detection, preset field and copy (YouTube is unavailable in China); legacy `hide_on_youtube` keys in preset files are ignored.
- Removed agent web search, which only worked when the primary connection was OpenRouter (the `web_search` tool, status card and hint strings).
- Removed the OpenRouter online voices (Gemini/Seed) and cloud speech-to-text, along with the voice preview assets, the failure "data policy" notice and related copy. Legacy `openai`/`gemini`/`seed` TTS sources migrate to the offline voice at startup. MiniMax is the only remaining online voice; it now uses the domestic endpoint `https://api.minimax.cn` and sends `language_boost` for the assistant language (all twelve languages; Kazakh and Uzbek use auto-detection).
- Removed the YouTube automation action and the agent `youtube` tool (they need a VPN and are unavailable in China): the `youtube` action kind, `ActionDispatcher.launchYoutube`, the "ютуб" app alias, related strings and tests are gone; imported shared rules that contain a `youtube` action are reported as containing a removed action.

### Changed
- The built-in assistant connection moved from OpenRouter to DeepSeek (directly reachable in China): default URL `https://api.deepseek.com/v1`, default model `deepseek-chat`, with `deepseek-chat` and `deepseek-reasoner` pinned at the top of the model picker; the connection presets are now Kimi, Qwen (Tongyi Qianwen) and Zhipu GLM. OpenRouter-only request extras and the prompt cache breakpoint are gone (DeepSeek caches prefixes automatically). A startup migration clears old `sk-or-` keys and OpenRouter model ids, so a DeepSeek key has to be entered after upgrading.
- Speech recognition is fully offline: Russian, Spanish, Polish, Romanian, Ukrainian, German, Turkish, Arabic, Kazakh and Uzbek now use the sherpa-onnx Whisper tiny multilingual model (~111 MB, downloaded on demand on the settings page) instead of an OpenRouter key and the network; Chinese and English keep Paraformer-small (74 MB, upgradable to SenseVoice at 155 MB) as the default.
- The "Yandex Music" automation action became the generic "Play music": it opens an installed NetEase Cloud Music, QQ Music or KuGou Music app, and play/search requests go through the media session or a search intent with no Yandex deep link. The agent's `play_music` tool and the "music" app alias likewise prefer the domestic music apps, and the copy no longer names Yandex.
- Settings medium-confidence cleanup:
  - The Assistant rail item opens the Assistant tab directly; the pointer page is gone.
  - Engineering entries (FID dump, window method channel toggle, voice journal and "Test & debug") are shown on debug / `-test` builds only.
  - Backup and preset entries are clearly separated: "Full backup / Restore from backup" and "Share preset / Apply shared preset", with a hint explaining the difference.
  - The update row no longer repeats the version already shown in About.
- The wake word switch no longer opens a confirm dialog: flipping it applies at once, while the "holds the built-in assistant off while listening" note stays in the row description.

## [1.2.3] - 2026-12-22

### Fixed
- Pinned the SHA-256 of the Linux `aapt2` artifact (`aapt2-8.7.3-12006047-linux.jar`): the metadata had been generated on macOS with only the osx variant, so Linux CI failed verification while configuring `:agent:androidApis` and the v1.2.2 tag produced no Release APK.

## [1.2.2] - 2026-12-22

### Changed
- Settings high-confidence cleanup:
  - Settings search index is fully localised: every result has a localised title and Chinese keywords, and the Russian fallback branch is gone; picking "voice assistant" opens the assistant page directly.
  - The widget left-tap split entry is consolidated: the Widget page is the only owner of left-tap zoning and its action (open app / split screen), while the Split page shows read-only state and jumps to the Widget page; the old snapshot/restore logic and replace confirmation dialog are removed.
  - Removed 4 unused strings (all locales) and 4 dead `SettingsUiState` fields (`homeTariff`/`dcTariff`/`logUploadUrl`/`loaded`).
  - The method-level window channel status is now a localised hint (unavailable / off / waiting for probe / daemon unavailable / available); raw probe telemetry stays in the diagnostic dump and logs.
  - Fixed stale copy: BYD cloud over Wi-Fi no longer mentions a Chinese VPN, the car-language note no longer only talks about Russian, TTS no longer claims offline operation, the web-search hint drops the Exa mention, the cluster music card no longer names Yandex/Spotify, and the accessibility hint no longer points at an old section; update-check errors and fallbacks are localised, and config restore shows "Restoring…".
  - Presets stop reading/writing legacy `widget.home_only` and drop it from the field list (61→60); old preset files are still migrated to `visibility_mode` on load.
- Dependency verification now also trusts the Google-repository `transform-api` artifacts (dual jar/pom hashes), fixing the v1.2.1 CI failure; detekt baseline updated.

## [1.2.1] - 2026-12-22

### Fixed
- Dependency verification fix-up: plugin marker POMs now trust both the Maven Central and Gradle Plugin Portal variants and the missing `.module` files are pinned, fixing dependency verification on a fresh CI environment (the v1.2.0 tag did not publish a Release).

### Changed
- Release and build engineering: dependency versions now live in a Version Catalog, Gradle parallel/build-cache/configuration-cache are on; CI and the release pipeline share one gate (architecture rules, full unit tests, Lint, detekt, coverage gate ≥73%, Roborazzi screenshot verification) that runs before any tagged release publishes; Renovate keeps dependencies current and Gradle dependency verification pins artifact SHA-256 digests.
- `targetSdk` is 34 and shared storage uses one model, All files access: Android 10 keeps the manifest legacy flag while Android 11+ gets `MANAGE_EXTERNAL_STORAGE` self-granted by the helper daemon, with a Settings fallback when it is missing; the Download exports, energydata trip import and USB log export paths stay the same. Added the Android 12+ Bluetooth permission, package-visibility queries, dynamic-receiver flags and the location foreground-service type.
- The wake-word assets are verified against pinned SHA-256 digests on every path (warm cache, extracted archive, pre-placed offline tree); release builds shrink resources; a `:baselineprofile` generator module and profileinstaller are wired in.

## [1.1.0] - 2026-12-22

### Fixed
- The method-level window channel no longer reports a command as done. What the Song Pro DM-i actually showed (RAGJ76, 2026-12-21) is `rc=0` on every write, glass standing still and `getWindowState` answering 65535 every time, while that path logged status=0 and returned success — so both the driver and the agent heard "opened". A dispatched method write is now reported honestly as sent-and-unconfirmable (`auto_err_not_confirmed`, audit row `window_method_unconfirmed`), and the two readings the car itself can give are pulled back into the report: `getWindowOpenPercent(area)` (the OEM reference implementations treat it as the position, so it is the only plausible read-back) and `getWindowPermitState()` (the window-lock / master-switch permission — "the passenger and rear panes are blind and even the physical switches emit no bus event" is exactly the shape of a withheld permit, and without reading it there is no way to tell a wrong state encoding from a car that simply refuses to move). The daemon's probe line gained `percent=`/`permit=` and so did the channel line in settings and the diagnostic dump; an old daemon or a firmware without those methods reports "no read-back", never a fabricated zero.
- A read-aloud that kills the app is no longer invisible. sherpa-onnx answers a request its own frontend rejects with `exit(-1)`: not a Java throwable, so the uncaught handler never runs and CrashLog stays empty, and because it happens well past the 120-second stability mark the early-death counter does not strike either — the field only knew "it closed", and the site had no evidence at all (`deaths=0`, no bootreport on RAGJ76). Handing text to the engine now stamps the character count, voice and time before the call and clears them after, so the next start that finds a stamp still standing prints `speech in flight at death: chars=… voice=… held=…s` into its boot report and uploads it exactly like a recorded crash.
- The wake-chain snapshot re-fires on a state change instead of once a day. The single snapshot was taken 120 s into the boot, but a car profile only applies once autoType and the powertrain verdict have arrived, so the site saw `profile=- windows=FID_POSITION` and `wake_pref=false` on a car that had long since applied `song-pro-dmi` with the switch flipped — which reads as "the block never matched" or "the switch never persisted" to whoever is looking. The service now re-posts on a profile publication, on a wake-switch change and every 60 s, with uploads deduped on the stable part of the state (the first post of a process always goes out; afterwards a change plus a five-minute gap). Both the wake-loop line and the microphone probe line gained a counter-free state key, so hit counts and frame energies are no longer mistaken for a state change.
- Window position writes now use the address THIS car's own fid catalog computes for the symbol. The SDK derives those numbers per platform at class-init time, and the window family comes out as small indices on DiLink 3.0 (the Song Plus catalog holds `BODYWORK_{LF,RF,LR,RR}_WINDOW_TARGET_POSITION_SET` as 367 / 558 / 371 / 566) while DiLink 4 and 5 use 12762194xx — the hardcoded table only ever carried the Leopard 3 numbers. On such a car every percent command for the passenger and rear panes was therefore addressed to a fid that does not exist there: the head unit answered status=1 and the glass stayed put, while the driver window kept working because its short-form switch address is the same on both generations, which is what made it look like "only the driver window is controllable". Both window families now follow the catalog for all four doors, and BYD's own "write 255 after 300 ms to release the request" lands on the same substituted address (a regression test pins the exact dev/fid/value the daemon receives). The compiled constant is kept whenever there is no catalog, no known symbol for that fid, the catalog lacks the symbol, its value is unusable or equal to what we hold, two doors resolve to one address (the aggregate shape behind "open all windows moved only the driver"), or this firmware puts bodywork on another device. Leopard 3 and DiLink 4 catalogs agree with the table entry for entry, so the live-validated paths are unchanged, and cars whose catalog has no such family (Yuan Plus) still take the CTRL fallback. The recording tag whitelist gained this verdict's tag, without which the field log never shows which address the write moved to.
- Root cause of the read-aloud crash: R8 renamed the JNI callback class `TtsSamplesCallback` in release builds (the keep rule still named the pre-split package `com.dika.app.voice` while the class lives in `com.dika.voice.tts`), the native `GetMethodID` failed and called `exit(-1)`, so every read-aloud died; the keep rule now names the real package. The uncleared in-flight speech stamp also now counts as an early-death strike — previously `prev_stage=tts_ready` was not a voice-startup stage, so the crash loop never armed the voice skip.
- The wake-snapshot gate and its stamp now sit in one critical section: the service posted from both the stability timer and the state collector, and the check-then-stamp race uploaded the same state three times in one second.
- The window state encoding is now a configuration-block strategy, `windowEncoding` (`DETENT` by default / `BINARY` = 1 open, 0 closed), and the `song-pro-dmi` block switches to `BINARY` for the next on-car test; BINARY has no half or vent code, so a mid target degrades to OPEN and the `family=` marker in reports says `binary`.

## [1.0.0] - 2026-12-21

From this version DiKa ships under its own brand: the version number restarts at 1.0.0 (5.x carried upstream BYDMate numbering), and both the release repository and the signing key belong to this project. `versionCode` keeps climbing, so a car on an older build installs this APK straight over it.

### Added
- Say it instead of pressing something. The steering-wheel key and push-to-talk both needed a press first, which was the most visible gap against the factory "Xiao Di"; the APK now ships a 5.3 MB sherpa-onnx keyword model (int8 trio plus tokens, unpacked into the package at build time by `downloadKwsAssets`, so it also installs offline). The default wake word is "Hai Dika", deliberately unlike "Xiao Di" so a car where takeover never landed does not answer twice. The 600 ms buffered before the hit is prepended to the session audio, because the spotter always reports late and the first syllable of "Hai Dika, open the window" would otherwise be lost. The loop is resident and re-reads the switch every 100 ms, so turning it off in settings stops it at once rather than at the end of the round, and the four reasons for not listening (no model, ignition off, assistant disabled, factory assistant not yielding) each report their own. The wake word defaults to off.
- Takeover runs over the head-unit assistant channel: `TX_KILL_NATIVE_ASSISTANT` force-stops the factory voice engine family (`pm disable-user` only decides the next start, while a running engine still holds the microphone and the steering-wheel key route) and `TX_ASSISTANT_GUARD` has the daemon `pm enable` the family back when the app's binder dies, so "quitting the app restores the assistant" no longer depends on an `onDestroy` that crashes and swipe-aways never reach. A driver who disabled the factory assistant himself gets no guard installed. Resident capture opens its own session that neither ducks audio nor steals focus, so media stays audible for the whole ignition cycle.
- The agent toolchain is fully localised for Chinese: tool schemas have their own Chinese table across the seven groups (vehicle, control, media, navigation, information, automation, place memory), Chinese replies carry Chinese errors and hints, and web tools unreachable in China are not offered in Chinese at all; persona text, session notes, time and movement tags and date blocks branch by language and format dates in Beijing time. Other languages keep the upstream Russian tables, so the evaluation corpora are unaffected.
- A field-diagnosis path per car: every head unit has a six-character device code sent as `X-Device-Code` on every upload and shown in settings; recordings upload automatically when they stop (can be turned off) and anything left behind retries at start; the debug site searches by car code and file name, so a whole car's logs come out without plugging in a USB stick. Wake-chain snapshots are reported too.
- Method-level window channel: on the Song Pro DM-i the passenger and rear window fids are blind (neither reads nor moves, and the physical switch emits no bus event), so the app now reflects the vehicle's own `setBodyWindowCtrlState` / `getWindowState`. Those numbers only turn on after a real-device dump resolves them, settings carries a three-language opt-in, and anything unresolved falls back honestly to the fid; the driver window and other models are untouched.
- The speech models page downloads everything the current language needs in one tap, and a missing model now starts provisioning by itself when push-to-talk hits it instead of only reporting a failure.
- Offline commands gained "cancel navigation" (four languages), which leaves the guidance but stays on the map page, and the conversation can call `close_app` to shut a playing music app over the helper channel.

### Changed
- The first-choice source for model archives is now the project's own object storage (a MinIO bucket, `https://img.cosvast.com/models/<file>`): the same bytes measured 483 KB/s from a Shenzhen desktop against 12 KB/s through the academic proxy, which did not finish 8 MB in 60 s, so the 74 MB default recognition model installs within one parked car. The order is own bucket → ModelScope → GitHub proxies → origin, with the origin always last. Only files the bucket really holds are sent there: the mirror table names the four Chinese archives one by one (Paraformer-small, SenseVoice, Silero VAD, AISHELL-3), every `content-length` matches the upstream release asset byte for byte, and the Silero VAD SHA-256 equals the digest already pinned against GitHub in the code, which is what shows the bucket is a verbatim copy rather than a re-pack. Adding a model to the bucket stays correct without a code change; naming it there is what makes it preferred.
- The interface now carries DiKa's own brand: near-black surfaces with an indigo accent (green steps back to being a semantic success colour), a new site-style gradient background laid over the screens, titles at weight 600 with tighter tracking, larger card radii, and launcher, Play and favicon assets redrawn per size by the new `scripts/gen_icon.py`. The ten screenshots in the README are re-shot on the new build.
- The voice pipeline is split into Gradle modules (`voice-core` / `voice-models` / `voice-input` / `voice-asr` / `voice-nlu` / `voice-tts` / `agent` / `voice-session`) with one-way dependencies, and everything app-side — telemetry, cloud connections, strings, the overlay, vehicle gating, commands, automations, navigation — arrives through injected ports; agent errors became typed codes and prompts moved into resources. The old voice implementation and its duplicate definitions are gone.
- Front-end voice settings read and write one source (`VoiceSettingsRepository`) instead of Room and prefs separately, which is where "the screen says it is on, the car disagrees" came from.
- A car whose factory assistant runs as a system uid (Song Pro DM-i) is no longer killed or hot-disabled: measured, that gets DiKa silently counter-killed within two or three seconds. Those cars now listen alongside it.
- The TTS model guard uses the shared SHA-256 manifest: a model whose digest matches is kept, only genuine corruption deletes it, so a killed process no longer takes voice packs down with it repeatedly. Java-side init failures and normal teardown release the in-flight counter.
- Skipping the wake chain now gates only automatic warm-up and wake detection; the steering-wheel key keeps working.
- Music category aliases cover NetEase Cloud Music and QQ Music, and the diagnostics header stopped reporting a car with a music app as having none.

### Fixed
- The steering-wheel key works on a fresh install. `voice_enabled` defaulted to on in Room but off in the prefs mirror, which was only ever written by one settings tap, so the assistant page claimed it was on while the service ignored the key; the readiness panel also stopped overstating readiness.
- Four defects a wake-word self-review turned up: the wake card lived only behind a readiness tile that stops offering an action once takeover succeeds, so switching it off made the switch unfindable (the card moved to the always-visible advanced section); the guard stopped being armed after a daemon restart (holding the takeover intent is not the same as the guard living in daemon memory, so the two are tracked apart and re-engaged); the exit hand-off was a coin toss (`TX_ASSISTANT_GUARD` gained GUARD_RELEASE, one binder call the daemon carries out, instead of reading Room and firing three `pm` commands in a dying process); and two audio streams could open the same input twice, now an atomic check-and-set under one lock.
- The crash-and-restart loop is closed: the boot record tells a Java crash from an early voice-phase death from the system stopping the service, a normal stop or an upgrade clears the strike count, two early deaths in a row skip the voice pipeline on the third boot, an abnormal start uploads the logcat tail on its own, and a new transaction grants background execution only for this app's own package, which is what idle-stopped services needed.
- The assistant no longer answers itself: microphone frames are dropped while text-to-speech is physically playing instead of trusting DiLink's platform echo cancellation, which only removes about half the echo, and the tail of a prompt no longer re-ignites the wake word.
- Windows no longer report falsely: the Chinese "not confirmed" reason is no longer swallowed by the CJK filter, an observed no-move after a write probes the window channel on the spot so UNKNOWN cannot permanently lock out the percent fallback, the driver window's dead ctrl family is remembered and its percent twin fid used from then on, and the confirm overlay returns whether it actually appeared.
- A car with no powered-tailgate feedback channel (Song Pro DM-i) no longer gets a fake "opened"; it is told the vehicle has no electric tailgate.
- DiLink never shows the runtime location permission dialog, so tracks and trips stayed empty: the helper channel now grants it and `TrackingService` retries registration afterwards, and diagnostics report the permission and fix age.

### Removed
- Telegram support is removed completely: configuration backups stay local in Download with no upload or retry and no bot binding; power-off reports, the "Send a Telegram report" automation action and its two templates, the "Send to Telegram" buttons for fault codes and ECU firmware, log auto-send and upload after recording, the Year-in-Review Telegram share, and the setup bot-token slot and secret collection are all gone. Logs are still shared through the system share sheet, and Year-in-Review still offers its two channels: local Wi-Fi QR and saving to Download. The first start after the upgrade cleans the leftover "Send a Telegram report" action out of saved rules, and a rule whose only action it was gets removed; importing an older share file that carries the action now says the action was removed in this version instead of blaming a newer one.

## [5.1.0] - 2026-12-18

### Added
- Simplified Chinese voice assistant. Speech is recognized on the head unit with Paraformer-small (74 MB), switching to SenseVoice (155 MB) once that larger model is on disk, so Chinese works with every LLM connection and needs no cloud transcription. Chinese has its own phrase list of vehicle commands and readings (windows and sunroof, seat heating and ventilation, steering wheel and mirrors, climate, fan, volume, locks, trunk and frunk, spoiler, wiper service position, lights, HUD, drive modes, navigation, and battery/range/temperature questions), Chinese overlay text written with CJK punctuation, and two offline voices that share one 30 MB AISHELL-3 archive (Xiaochuan and Xiaoai).
- Chinese is the default assistant language: after a fresh install the car commands run with no key and no internet (the other eleven languages are one tap under **Settings → Assistant → Language**, and free-form answers need nothing but a key for any of them).
- The built-in user guide now has a Chinese version, generated from the Chinese README: on a Chinese head unit the guide, its quick topics and the deep links into the screens it describes are all Chinese, and searching it in Chinese works.
- AMap (高德) is a route navigator the app can drive: search, a pin, a car route and the map's own saved Home/Work over deep links, with the package chosen on every launch from the AMap builds the unit actually has — BYD's own map first, then AMap Auto and its lite and pad variants — because the package name moves with the model year. BYD's stock Automap (`com.byd.automap`, confirmed on a DiLink unit 2026-12-16) answers only `bydautomap://`: search goes to `searchBase`, the pin to `viewMap`, the route to `route`, and Home/Work to `launch_go_home` / `launch_go_company`; standalone AMap Auto keeps `amapuri://` and `androidamap://`. The destination pair is converted to GCJ-02, so a pin handed to AMap lands where the GPS read it instead of 600 m beside it, and 出发 / 开始导航 now count as the start-guidance button on the route preview. A unit where no map answered a deep link fell back to Yandex Navigator and said so at the time; the foreign navigator deep links were removed later, and that case now goes to the system map, see the entries below.
- Model archives are fetched from domestic mirrors before GitHub: an academic GitHub-release CDN and, for the Chinese recognition model, ModelScope — the same bytes at roughly 5 MB/s against the roughly 28 KB/s GitHub gives a Chinese network, which is the difference between a model that installs and one the car's power-off always interrupts. The origin stays last, and a source that answers with an error page, a short body or a re-packed archive is refused (by SHA-256 where upstream publishes one, otherwise by the length the server declared) and the next source is tried, so a dead mirror costs a retry instead of a crash loop. The shared Silero VAD file is hash-pinned like the archives.
- The DiLink 5 steps for activating ADB are written out in Chinese (`docs/guides/dilink5-adb-activation-zh.md`): the community guide translated, the free DiLink 3/4 route put first, and a section on the risks of paying a stranger to unlock the engineering menu.
- This change log has a Chinese counterpart (`CHANGELOG.zh.md`), so the in-app What's New screen reads Chinese on a Chinese interface instead of falling back to English.

### Changed
- The assistant is now provisioned by itself, with nothing for the owner to do. The voice assistant and its spoken replies default to on (`voice_enabled` / `tts_enabled` flipped from false to true, an explicit "off" is still remembered), and once the head unit reaches a Wi-Fi network the service fills in whatever the active language lacks — the recognition model and the Silero speech detector (`VoiceModelDownloads.autoProvision`, never started on cellular so it cannot spend the owner's data plan). Chinese therefore downloads 74 MB of Paraformer-small instead of 155 MB of SenseVoice, which became an optional upgrade under **Settings → Assistant → Speech recognition**. The microphone grant joins the other system permissions asked for at first launch instead of waiting for the owner to tap a fix button on the readiness panel. All of these were things only the wizard used to do, so removing it without them would have locked new installs out.
- The agent has no switch any more: it is exactly as available as the key that is filled in. The `agent_enabled` store, its Settings row, `SettingsUiState.agentEnabled` / `agentLocked`, the "agent is off" state in the readiness list, the preset-import warning about a language change flipping the switch, and the agent line in the backup-restore report are all gone. With no key the offline phrase table still drives the car and only free questions point at the Connection page; with a key it works immediately, with nothing left to turn on.
- The default README is Chinese now: `README.md` holds the Chinese document, Russian moved to `README.ru.md`, and the language switcher, the docs links and the source of the built-in Russian guide follow the new names.
- A brand-new install opens in Simplified Chinese; an English head unit opens in English, and every other system locale — Russian, Polish, anything without a bundled translation — also lands on Chinese instead of on a folder that only holds the older entries. An install that already picked a language keeps it, and Settings overrides either way.
- User-visible text is maintained in Chinese and English only. The interface language picker offers the two, the Belarusian, Spanish, Polish and Portuguese folders are gone, and `MissingTranslation` stays off in the lint config while every new key still has to exist in the default `values/` folder, whose Russian strings are frozen as upstream history. The assistant's spoken language is untouched: still twelve of them. The rule is written down in `CONTRIBUTING.md`.
- A fresh install starts on Chinese defaults — renminbi, 0.5464 CNY per kWh at home and 1.60 on public DC, AMap map tiles, AMap for routes, and BYD's own map for the cluster projection and the widget's left button — and the whole set lives in one file (`Region.kt`) instead of four, because a Chinese interface beside a Yandex default navigator makes 导航回家 launch an app the car does not have. The other currencies and tariffs all stay selectable, and anything already stored wins over a default. (Written while the foreign navigators and the map-tile picker still existed: both were removed later, see the Removed entries below.)
- Where no map answers a deep link, navigation stops pretending a package exists: the link goes to the system default map as an unpinned `geo:` intent, and the agent reports the handoff as unverified instead of claiming a route was built. A Home/Work shortcut with no Automap to ask now opens the map at the car's position — the old `geo:0,0?q=0.0,0.0` searched for Null Island in the Gulf of Guinea, which is not "where I am".
- Voice assistant: the session state machine is split out, offline recognition emits incremental live partial transcripts, the platform echo canceller is used when available with the software fallback kept, and the agent eval now covers full multi-turn conversations.

### Fixed
- The "internet available" automation trigger probed Yandex DNS (77.88.8.8 / 77.88.8.1), which is not routable from a Chinese SIM: the TCP handshake always timed out, so every rule gated on that condition silently never fired no matter how good the connection was. The probe now uses AliDNS 223.5.5.5, DNSPod 119.29.29.29 and Quad9 9.9.9.9. 1.1.1.1 and 8.8.8.8 stay out on purpose — BYD's kernel allow-list answers those handshakes even with cellular data switched off, which is exactly how the false positives started.
- The currency fallback stopped assuming Belarus: `resolveCurrency()` returns the first entry for any code it does not recognise, and the list opened with BYN, so a unit reading Chinese and carrying a stale or unknown currency code priced its trips in Belarusian rubles. CNY leads the list now, and the test that pinned the old ordering asserts the fallback contract instead of the accident. The remaining BYN defaults — the car passport, the year in review and the settings state — are gone too, so a unit's first voice turn cannot quote a Chinese owner's costs in rubles.
- The DeepSeek setup preset placed its off-peak discount in Moscow time. It runs on Beijing time, 00:30-08:30.

### Removed
- The assistant's eight-step setup wizard is gone — mode, connection, key, voice, recognition, button and test, over 1200 lines of screen and state machine — together with its "Set up again" entry in **Settings → Assistant**. Every one of those steps already has a better home in Settings; the only thing with no equivalent was the end-to-end "say it and hear the answer" test panel, which existed to check the configuration and is pointless once there is none. The text-only model check stays under **Settings → Assistant → More**. 51 wizard-only `setup_*` strings (153 entries across the three folders) were deleted; the 17 the Settings pages share stayed.
- The first-run wizard — its four steps of language, battery and tariffs, ADB check and autostart — is gone. A fresh install opens on the assistant tab and runs entirely on the `Region.kt` China defaults: the language moves under **Settings → Appearance**, battery capacity and tariffs under **Settings → Car & Tariffs**, the ADB check lives in the ADB status line at the top of Settings (it has its own "Check" button), and the autostart guide is the autostart screen in Settings. The wizard's `welcome_*` strings, `AutostartTrace.TRIGGER_WELCOME` and the two places that gated on `setup_completed` (trip import and the What's New badge) went with it; the flag is still written once on first launch so old stores keep working.
- Google direct as an LLM connection is gone: `generativelanguage.googleapis.com` cannot be reached from a Chinese network, so an owner who picked it got a silently dead agent with nothing on screen to explain why — and for this market a choice that cannot work is not a choice. The connection layer is two slots now, OpenRouter and the custom one: OpenRouter serves the Gemini models under a `google/gemini-*` id and is reachable here, and a self-hosted OpenAI-compatible endpoint is what an owner with 智谱 or DeepSeek actually wants. `LlmAgentBackend.cachesStaticPrefix` keeps its `google/gemini` test, because that judgement is about the OpenRouter model id and dropping it would silently switch prompt caching off for everyone. A primary or fallback selection pointing at `google` is cleared rather than rewritten.
- ABRP live telemetry and the Alice bridge are gone. ABRP has no Chinese map or charger data and sends its telemetry to api.iternio.com; the Alice bridge polls a Yandex-side address. Neither can be made to work by an owner in China, so both were a settings page with a token field and a switch that could never produce a result. The custom webhook stays: the payload builder and the driving / charging / parked cadence (1 s / 8 s / 30 s) that ABRP shared moved to `TelemetrySnapshot` and `TelemetryCadence` instead of being deleted with the client, and the per-target GPS toggle and the flat 60 s failure cooldown are untouched. The car passport reads the model from the car-model setting now, so dropping ABRP does not quietly blank it.
- The donation entry is gone. Lava.top, ЮMoney and an EVM USDT address: none of the three can be paid from a car in China, so what was left was a dead card in Settings, a dead button in the rail and a dead line in the fault-code dialog. It is removed rather than hidden, because a Chinese owner finding it and failing to use it costs their trust for no benefit to anyone. The GitHub source link in About stays — that is where the releases live, and the in-app update check depends on the same channel.
- Exa bring-your-own-key search and MiniMax's two foreign relays are gone. api.exa.ai is out of reach, while web search already ran through the primary connection's own server-side tool (`openrouter:web_search`), so Exa was a second, unreachable alternative in front of it; a custom connection now reports the fixed "search unavailable" line instead of leaking an English HTTP exception into the model's context. MiniMax keeps its official transport only — the fal.ai and replicate relays existed to reach MiniMax from outside China, and from inside it they are two more blocked hosts.
- The two Belarusian charger feeds are gone: the BETA association map (live occupancy, power and price per connector) and Malanka's public gateway. Neither answers a Chinese SIM, and both sat ahead of Overpass in the search chain, so every "where can I charge" burned two dead timeouts before reaching the one source that works here. The chain is Overpass only, and `find_chargers` now decides whether it knows the car's connector from the answer rather than from the name of the server — Overpass lists stations without occupancy, and the model is told that plainly.
- The map-tile picker (OpenStreetMap or AMap) is gone. osmdroid stays — it still draws the trip route and the place editor — but only AMap's tiles are reachable and mapped well enough in China, so a choice between two options where one prints a blank grid is not a choice. The setting, its preset field, its label, its search keywords and its strings went; the place editor no longer branches on it and always converts WGS-84 to GCJ-02, which is the only reason tapped coordinates were ever right. An old preset naming `osm` loses the field silently at decode time.
- The foreign navigators are gone: Yandex Navigator, Yandex Maps, 2GIS and Waze — their deep-link dialects and packages, `wazeFavorite`, the three yandexmaps builders, the per-command `app="maps"` override, `navigateMaps`, the navigator selector itself (with the `SYSTEM_ROUTE_NAVIGATOR` preset field, so presets carry 61 now) and the `yandexnavi` intent filter. A Chinese head unit has one map: 高德, or BYD's rebrand of it, and those were four dialects of a language nobody on this fleet speaks. Legacy payloads that still name `app:"maps"` are ignored rather than rejected, so an old rule keeps routing to 高德 instead of failing.
- The Yandex guidance reader went with them. `NavPackages.GUIDANCE_SOURCES` held only Yandex's seven packages, which is why this build never produced a HUD turn arrow: there is no Yandex window on a Chinese unit, and AMap's view ids were never dumped. The accessibility extractor and pump, the notification mirror and the screen reader are removed, while the brand-neutral rest stays wired — `NavGuidanceHub`, the HUD push loop and the factory SOME/IP encoders, the cluster card, `NaviGoButton`, and the maneuver-to-Gaode icon table an AMap adapter would emit into. **The HUD turn arrow therefore has no data source today and waits on an AMap window adapter** (a real `uiautomator dump` from a head unit plus a navigation notification sample); `GUIDANCE_SOURCES` is deliberately empty and a test pins that so a half-done adapter cannot pass unnoticed. For the same reason "go home" no longer taps 出发 by itself — with the start button unreadable the app leaves the route preview on screen rather than tapping blind.

## [5.0.1] - 2026-12-13

### Added
- Tyre pressure sensor ID writing unlocked for six more verified BYD models: Yuan Plus 2025, Song Plus EV 2025, Sea Lion 05 EV 2025, SeaLion 06 EV, Denza N7, and Yuan Up 2025 (#461, #481, #514, #517, #524, #538).
- Smarter range estimate with no extra settings: the app auto-calibrates effective usable battery capacity from recent metered trips (accounting for battery SoH and winter LFP drop) and calculates baseline consumption over the last 150-200 km including idling and ambient temperature (#535).
- Offline voice commands for wiper service position in Russian, English, and Spanish ("raise wipers into service position", "park wipers", and variants) (#527).
- Added a short recommended aspect-ratio hint (1:1 or 4:5) next to the custom car photo picker in Settings.

### Fixed
- Tyre pressures: cars with PSI and bar clusters no longer show inflated readings because the primary tyre module is queried first; on DiLink 150, when a wheel reading becomes corrupted, the app surgically switches that wheel to the cluster reading (#539, #513).
- Helper status after ADB recovery: the "Helper failed to start" banner no longer sticks after the daemon comes back up, and cancelling a check no longer leaves a stale debugging prompt state (#544).
- Wiper service park: returning already raised wipers to rest now works on DiLink 3.0 firmwares where the support flag drops while the wipers are raised (#527).
- Door locks on Tang DM (DiLink 3.0): lock and unlock now use the address confirmed by the car's own firmware catalog (#531).
- Front trunk safety: opening now requires Park (P) at zero speed, with a final check right before sending the command to the car (the same last-instant check now protects rear trunk opening as well).
- Consumption, trip, and charge accounting: rolling consumption no longer clips in slow city traffic; trips with missing distance or energy no longer skew averages; resetting TRIP 1 or TRIP 2 mid-session across ACC pauses preserves post-reset distance, energy, and time; editing a saved charge's tariff or meter no longer overwrites car-measured kWh with a percent estimate (#535).
- Voice assistant: battery state and route range estimates no longer apply SoH twice and now account for outside temperature so voice answers match the screen.
- Home screen silhouette auto-detection: added confirmed codes for Song Plus, Yuan Plus, Yuan Up, and Tang DM, and removed mismatched silhouettes for Sea Lion 05 EV and Denza N7.
- Fixed an untranslated section label in the Belarusian localization.

## [5.0.0] - 2026-12-11

### Added
- Light and Dark themes with automatic Day/Night switching driven by car display settings and headlight signals (with smooth hysteresis so tunnels do not cause flicker). Every screen, dialog, floating widget, assistant pill, and overlay notification follows the active theme.
- Home screen car backdrop: 18 monochrome BYD silhouettes with automatic model detection, manual preset picker, or a custom car photo from local storage.
- Adaptive left vertical navigation rail with 6 tabs (Home, Car, Trips, Charges, Automations, Settings), live interactive Dashboard cards, and safer TRIP 1 / TRIP 2 counter reset.
- Reorganized Settings with 7 sections (Status & Monitor, Appearance, Car & Tariffs, Assistant, Screens & Widget, Data & Services, Help & About) and instant search across settings.
- Status & Monitor section: compact service readiness traffic light (tracking, vehicle data, ADB, autostart, widget, accessibility, and notifications), strictly read-only head-unit resource monitor (CPU, temperature, memory, storage space, and up to 40 processes sortable by tapping the CPU / RAM column headers, never stopping or killing apps), PII-free support summary copy, and one-time Wi-Fi QR download for the latest recorded log file.
- QR transfer from a phone for integration tokens and keys (Telegram bot, ABRP, telemetry webhook), matching the assistant key flow.
- Three floating widget visibility modes: Everywhere, Hide in selected (blacklist), or Only in selected (whitelist, with an optional Show on home screen toggle), plus live preview while configuring and inclusion in settings presets.
- Built-in offline User Guide and What's New reader inside Settings -> Help & About with full-text search, deep links into matching settings sections, and a quiet update badge after upgrading.
- Voice assistant: media playback control (play, pause, next, previous track, and what is currently playing).
- Voice assistant: extended vehicle state (charging power and status, HV voltage and current, remaining battery energy, front trunk state, tyre pressure in the user's chosen unit bar/psi, and lifetime fuel counter on hybrids).
- Voice assistant: strictly read-only car health summary (service interval countdown, cluster warnings, last saved module fault scan, TPMS sensor battery and signal state, HV insulation, full-charge and calibration ages, motor and inverter temperatures, and on-demand PM2.5 air quality). The assistant never starts scans, erases fault codes, or writes sensor IDs.
- Voice assistant: recent trips with hybrid fuel details, TRIP 1 / TRIP 2 counters, active tariff periods, local insight takeaways inside the stats summary, and last run status for each automation rule.
- Voice assistant: switch app theme (auto, dark, light), check app service status and read-only head-unit load, search the offline User Guide, and answer what changed in app versions on demand.
- Voice assistant: slotted driver memory and same-day conversation recall, push-to-talk barge-in to interrupt a reply, vehicle passport context, and full 11-language coverage.
- Thank you to everyone who drove through 2026 with DiKa! Wishing you happy upcoming holidays, Merry Christmas and a Happy New Year - good luck, good fortune and safe roads ahead. A small holiday gift is hidden inside this update - no spoilers, attentive drivers will spot it themselves, and the most active ones will find one more surprise inside )

### Changed
- Reduced voice assistant tool schema size by more than half for faster responses and lower token usage.
- Shortened the Russian sidebar label for the Automation tab from "Автоматизация" to "Сценарии" so all 6 tabs fit cleanly on screen, removed redundant top screen headers, and moved Settings search into the top of the left sidebar column.
- Made the Car tab more compact: help hints open by tapping anywhere on the row instead of separate icon boxes.
- By popular request, added a convenient way to support the project with international cards via Lava.top (worldwide $/€ cards, Apple Pay, PayPal, plus RU cards and SBP), with a dedicated Support item in Settings.
- Expanded diagnostic log headers with theme, backdrop, widget mode, and service readiness summaries for faster troubleshooting.

### Fixed
- Cold-boot ADB recovery on DiLink 5.0 (firmware 2606 and newer): write cooldown resets across cold reboots, bind and retry timers use monotonic clocks immune to NTP/GPS clock jumps, wireless debugging dialog auto-allow scans across all displays, and local offline Wi-Fi triggers recovery even without internet.
- Voice assistant: enabled 400 ms speech pre-roll on all Android versions so the first syllable is not clipped, hardened noise-flush handling to prevent recognition crashes, preserved coordinates across follow-up turns ("drive to the second one"), stabilized navigator launch from split screen, and fixed rapid double-press PTT lockups.
- Per-wheel tyre pressures now prefer the Instrument module on DiLink 150 firmwares that expose them to avoid corrupted shared readings, and short trip dates follow the selected app language order (PR #518, #513).
- Fixed Light/Dark theme switching in release builds and DiLink system bar insets across screens.
- Improved hybrid vehicle handling across voice tools and consistent 11-language voice prompts and safety confirmations.
- Hardened prompt prefix stability across turns and automation edits for reliable prompt caching.

## [4.7.1] - 2026-12-04

### Added
- Tyre sensors on cars where sensor ID writing is locked: added a "Check access" button. It asks the tyre module once whether it permits writing, without writing anything; works only in P. The answer appears on screen and is recorded in "Record logs", so we can determine whether writing can be unlocked on other models (#461, #465, #474, #481).
- Automation and voice assistant: "Wipers: service position" and "Wipers: return to rest". Raising the wipers works only in P while the car is stopped; on cars without this function the action reports that it is unavailable.
- Built-in rule template "Wipers on power-off" (disabled by default): when the car is turned off and the outside temperature is below 0 °C, the wipers move to the service position so they do not freeze to the windshield. Fires only in P. Enable it on the Automation tab.
- Live telemetry webhook: payload now includes the 12V battery voltage as `aux_voltage` in volts.

### Fixed
- Hybrids: when there were no electric trips during the week, the Dashboard advice card no longer shows "Consumption ▼100%" and "Average 0.0 kWh/100"; instead it states that weekly consumption has not been calculated (#511).
- Voice settings: the caption under online voices no longer starts with "No network:" and no longer reads as a connectivity error. It now says: "If there is no internet, the reply will be spoken with an offline voice."
- Restore ADB after reboot: if the accessibility service that automatically taps "Allow" on the wireless debugging prompt did not come back up after boot, the app now re-enables it itself instead of waiting for ADB to recover. Previously the dialog had to be confirmed manually on affected cars (#440).

## [4.7.0] - 2026-12-03

### Added
- Spanish interface language (PR #500, thanks to `@kolmant`).
- Offline Spanish support for the voice assistant (PR #499, thanks to `@kolmant`): the local Canary 180M speech recognition model downloads only when Spanish is selected, with a built-in dictionary of vehicle commands and questions, plus Mark and Sofia voices with bundled audio previews.
- Settings → Service & Data → "Settings preset": save and apply a safe `dika_setup_*.json` file from the Download folder. The preset covers 9 areas: appearance and units, battery and consumption thresholds, widget, cluster, HUD, blind-spot camera, split screen, vehicle system and navigator, and assistant behavior. Keys, tokens, places, trips, tariffs, battery capacity, steering-wheel key codes, and auto-backup settings are excluded. Before applying, the app shows a diff summary and warnings (missing apps, permissions, reboot required, or assistant language change).
- Telegram report: the Trip, TRIP 1, and TRIP 2 blocks now show the average outside temperature across recorded trips (including the current trip) when data is available (#392).
- Telegram report: added a "Sentry mode" field showing whether sentry mode is active (when the car exposes this flag; off by default, enabled in report settings and in the rule action).

### Fixed
- Voice assistant popup (command confirmation, "Running", refusal, "Didn't understand", and built-in error reasons) is now shown in the chosen assistant language for all 11 languages.
- Increased the read timeout when downloading speech recognition and TTS voice models to 60 seconds so large files fail less often on slow connections.
- Added an "Energy" category to the automation action picker: battery preheating on/off commands are now available directly in the picker.
- Test run of a single command in the rule editor (green arrow button) now blocks opening windows and the sunroof when vehicle speed data is unavailable.
- On cars where only the "Extended" cluster output mode works, turning cluster projection off now resets the system `enable_freeform_support` flag (when split screen is off), and also applies the reset on the next startup if the helper daemon was unavailable at toggle time.
- Fixed the "Check for updates" toggle description in all languages: the check runs immediately on open rather than after 30 seconds.

## [4.6.0] - 2026-11-29

### Added
- Assistant setup wizard: Settings → Assistant → "Set up again", plus a "Set up assistant" button at the end of the first-launch welcome flow. Walks step by step through mode (car commands offline or smart assistant), connection, API key, voice with preview, speech recognition, steering-wheel button, and a test phrase.
- Send API keys from a phone: scan the QR code while the phone is on the same Wi-Fi network to open a page and paste the key. In the car you can paste or type the key directly. Keys are verified before saving: if invalid, the reason is shown on both screens and the key is not saved; if verification cannot run (for example offline), the key is saved with the reason so you can re-check later. Exa and MiniMax keys are saved without verification.
- "Google direct" connection with a free daily quota. Availability depends on country: where Google blocks access, the key will not connect.
- Each connection now displays whether the key works and when it was last verified.
- Currency picker matching the automation style, plus "Custom currency" where you enter the display symbol. Also available in the welcome flow.
- Downloaded offline voices can now be deleted with a button next to "Preview".
- Saved OpenRouter and Google direct keys can be removed with a "Delete key" button, matching Exa and MiniMax.
- Seed online voice via OpenRouter: on the Voice page you can pick from Russian voices of the chosen gender and preview each one.
- Gemini online voice: on the Voice page all 30 voices of the chosen gender are available with preview; Charon and Kore remain the defaults.
- "Preview" plays a bundled voice sample immediately without internet and before downloading for all offline voices in their supported languages, and for Gemini and Seed in Russian. Other online voices synthesize the sample live and require internet and a key.
- The assistant speaks ten languages: Russian, English, Polish, Romanian, Ukrainian, Kazakh, Uzbek, Arabic, German, and Turkish. The language is chosen in the first wizard step or via the "Language" tile under Assistant (Russian by default), independent of the app UI language.
- Russian and English work offline: a single 153 MB recognition model handles both languages on the head unit, downloaded once. Frequent car commands in English also run offline via their own phrase list ("open the driver's window and close the sunroof").
- The other eight languages work online with an OpenRouter key: spoken phrases are transcribed via OpenRouter and handled by the same agent. Polish, Romanian, German, Turkish, and Arabic transcribe in about 1.5 seconds; Ukrainian, Kazakh, and Uzbek use a more accurate model taking about 3 seconds. No large recognition model is downloaded for these languages, only the 2 MB speech detector. If cloud transcription fails, an error tone plays and the conversation continues. For online languages the wizard selects Smart Assistant and OpenRouter automatically, the key step cannot be skipped, and Smart Assistant stays enabled in settings.
- Voices are filtered by the assistant language: Mark and Sofia speak all languages except Kazakh and Uzbek; Gemini voices speak all ten; Pavel and Olena (Seed) work across other languages; MiniMax is Russian-only. Switching language picks a matching voice automatically, and "Preview" plays a sample in that language.
- The "Assistant language" page shows what is missing for the selected language (recognition model, speech detector, OpenRouter key, or voice), with an action button for each item.
- The test phrase at the end of the wizard is shown in the chosen assistant language.
- "Track on the cluster" now displays album artwork when provided by the media player, with no internet required; tracks without cover art keep the stock note icon. Works under the same toggle; cars that do not support cover art keep showing title and artist as before (#425).

### Changed
- The "Voice Agent" settings section is now called "Assistant": a status card and Connection / Voice / Button tiles sit at the top, with personality, name, and memory below. LLM connections and the Exa key moved here from Integrations; advanced options (model test, debug chat, voice log, disable stock assistant) moved under "More".
- Voices are grouped by a "Male / Female" switch.
- Ruslan and Irina are labeled in Russian in Russian UI.
- Russian speech recognition now uses the new GigaAM v4 model shared with English: fewer errors on live commands and a smaller download (153 MB instead of 226 MB). Existing users download the new model automatically on the next assistant trigger while keeping the old model active until the download finishes, after which the old file is removed.
- Mark and Sofia speak Russian more clearly: text is passed directly without inserted stress marks.
- Updated the "Dmitri" offline voice to a newer build (21 MB), auto-downloaded on next assistant use while the previous voice continues speaking.
- Removed the z.ai connection. If a z.ai key was saved and "Custom connection" is empty, the key is migrated there automatically; if Custom connection is already configured, the old z.ai key is removed.
- Removed call-contact-by-name and contacts permission because DiLink head-unit contacts were never readable. Also removed "Custom command phrases" (use voice-phrase triggers in Automation instead).
- When no model is chosen for OpenRouter or Google direct, the assistant defaults to Gemini 3.5 Flash Lite. In the OpenRouter model picker, Gemini 3.5 Flash Lite (fast, default) and Gemini 4 Hydrogen (smarter) appear at the top. Custom connections specify the model manually.
- After completing a vehicle command, the assistant replies "Done" immediately without a second LLM round-trip, making responses faster. Questions still get full replies from the model.
- Custom voice phrases in Automation now match reliably across languages: Turkish dotted İ, apostrophes, Arabic diacritics, and Arabic-Indic digits no longer break matching.
- Removed interrupt-by-name: saying the agent's name no longer cuts off its reply, though a leading wake name is still stripped from commands. Press the steering-wheel button again to stop a reply.

### Fixed
- Parked cars with sentry mode enabled on Android 12 (DiLink 5.0): when sentry mode wakes the head unit while the car is locked, DiKa no longer mistakes it for the car starting. Rules using the "DiKa startup" trigger (such as "Winter start") no longer fire, and the app no longer keeps the head unit awake until the driver returns. The same applies after background head-unit reboots while parked. Genuine starts, including remote preheating, work as before (#493).
- In online assistant languages, the assistant now filters echo of its own voice reply just like in Russian and English, even when cloud transcription takes longer.

## [4.5.1] - 2026-11-27

### Added
- Automation: "Cruise control active" trigger in the Driving section. Fires when adaptive cruise or lane assist (ACC, ICC, NOA) is active. Verified on Tang L and Leopard 3 logs (#383).
- Automation and voice assistant: "Steering wheel heating: level" action. On cars with multi-step heating (3 or 5 levels) it turns heating on and sets the chosen level, and the editor displays the exact number of levels reported by the car. On cars without level selection the app reports that clearly (#408).
- Automation: "Bluetooth: device connected" and "Bluetooth: device disconnected" triggers. Pick a paired device (such as your phone) and fire a rule when it connects or disconnects. Uses standard Bluetooth permission granted at install time. When sharing a rule, the paired device is stripped so the recipient chooses their own (#486).
- Automation: "Media: play / pause" toggle action.
- Automation: steering-wheel button double-press trigger. In the "Steering-wheel button" trigger you can select double-press so one button can drive two rules. Buttons without a double-press rule behave with zero delay as before; when a double-press rule is configured, single-press waits under half a second to detect a second tap. Shared double-press rules require DiKa 4.5.1 or newer (#451).
- Currencies: Brazilian real (R$) and Indonesian rupiah (Rp) (#485).
- Tyre pressure on the Car screen and in the Tyre sensors window can now be displayed in psi: Settings → Units and currency → Tyre pressure.
- Live telemetry webhook: hybrid payload now includes fuel data (tank level, fuel range, litres, electric range, engine and battery mileage, engine RPM). ABRP payload is unchanged (#459).
- Telegram report: added an optional "Battery energy counter" field showing lifetime kWh throughput (off by default) (#450).
- Diagnostics on DiLink 3 and 4: on firmware using the legacy diagnostic service, "Scan", "ECU firmware", and reading tyre sensor IDs now work. Erasing fault codes and writing tyre sensor IDs remain disabled on those firmwares, and the UI notes read-only support. Yuan Plus body module codes are now labeled "Body" like on Leopard 3 (thanks to matiidenys, PR #475).
- Tyre sensors: ID writing is now enabled for Song L EV 2025 after confirming its tyre module response. Other models keep the same safety check and allow writing only when the module matches Leopard 3.

### Fixed
- Parked cars on Android 12 (DiLink 5.0): when the head unit reboots on its own while the car is locked, DiKa no longer starts while the screen is dark, and shuts down when the screen turns off if it started with the screen lit. Previously the app launched after every silent reboot and kept the head unit awake overnight.
- Automation: renamed "Auto AC" to "Turn climate on" to match what it actually does; automatic climate mode uses the separate "Climate: auto mode" action (#453).
- DiKa helper daemon now restarts automatically as soon as wireless debugging comes back up on its own, eliminating up to 2.5-minute delays (#491).
- Android 14 (UI7): DiKa helper now finds the app when installed under a secondary Android user and grants its permissions (#472).
- Projection to cluster on Android 13: fixed lookup of the required system call so cluster projection works again (#483).
- Projection to cluster: on cars whose cluster cannot display projected apps, DiKa now reports this instead of staying silent (#478).
- Car screen on Song Plus EV 2025 and similar models: battery power and current no longer stay at 0; the app now reads the alternate current encoding used by these firmwares (#429).
- Car screen: if a car has no rear motor, the app remembers this and stops showing bogus rear motor and inverter temperatures on every launch (#403).
- Automation: consecutive climate commands inside one rule are now spaced 0.15 s apart so the climate module does not drop commands such as temperature changes (#457).
- Two-level front seat heating (on cars using the fallback seat channel): level 3 now engages high heat instead of doing nothing, and toggle actions now read the actual heating state so they can turn it off (#441).
- Blind-spot cameras on a fresh install: the app now grants the "Display over other apps" permission automatically via the helper daemon, or opens the system permission screen if the helper is unavailable (#476).
- On firmwares lacking the "Display over other apps" system settings screen, tapping the permission button no longer crashes the app and shows a clear message instead (#454).
- Log recording: if a recorded log was already auto-sent to Telegram, the "Send to Telegram" button is no longer shown for that file so it is not sent twice (#417).
- Steering-wheel button learning: while the learning dialog is open, pressing a button no longer triggers an existing rule bound to it. For track skip buttons, the dialog now warns that stock track switching will still fire because firmware handles it first (#455).
- Hybrid trips: day and month summary rows containing petrol trips now show both kWh/100 and l/100 instead of dropping kWh/100 (#458).
- Tyre sensors window on firmware without a diagnostic service now reports unavailability clearly, matching "Scan", instead of asking to retry.
- Tyre sensors window: an unassigned wheel position now displays "sensor not registered" instead of ID FFFFFFFF with battery "OK" (#460).
- Tyre sensors window: the on-screen keyboard no longer covers the bottom sensor ID input field; the dialog now scrolls.
- Split screen on Android 10 (DiLink 3 and 4): when the BYD split command does not split the screen, the app falls back to native Android split screen via the helper daemon (based on PR #444, thanks to Dmitrijsmok) (#385).
- Blind-spot cameras: when the camera window remains black, "Record logs" now captures extra camera diagnostics to help trace the cause (#409).

## [4.5.0] - 2026-11-20

### Added
- Tyre sensors (experimental): tap the car graphic with tyre pressures on the Car screen. The window shows each sensor's ID, pressure, temperature, and sensor battery state. You can store two sets ("Winter" and "Summer") and write the chosen set into the car after swapping wheels without a service visit. Drag a wheel tile onto another after a rotation, or long-press a wheel to replace a single sensor. Writing works only in P, requires two confirmations, and provides a "Restore previous" button. Verified on Leopard 3; on other cars writing is enabled only when the tyre module responds identically. Thanks to Alexander ("Кит на море") and Vadim for making this possible.
- ECU firmware: new row in the Diagnostics card. Tapping "Check now" in P reads firmware versions and dates of all modules and highlights any that changed since the previous check. Read-only, with optional send to Telegram. After a head-unit update, the card shows a prompt to check module firmware.
- Module fault codes: scans 38 modules instead of 18, and erasing is supported on all of them. A full scan takes up to 3 minutes.
- Georgian lari (GEL, ₾) added to currencies: Settings → App → Units and currency.

### Fixed
- Telegram report: TRIP 1 and TRIP 2 now display distance with one decimal place, matching the widget (#452).

## [4.4.2] - 2026-11-19

### Added
- Record logs: now captures cruise control and lane-keeping signals (ADAS mode, cruise state, navigation pilot) to support adding an ICC active rule trigger (#383).
- Offline voice commands: "open front trunk" and "close front trunk". The front trunk opens only while the car is stopped; "open trunk" still opens the rear trunk.
- Automation: new "Back" and "Home" actions under System ("Back" triggers the system Back button; "Home" opens the car's home screen). The voice assistant can also trigger "Back" and add it to rules.
- Currency: added Azerbaijani manat (₼) in Settings and the first-launch wizard.
- Dashboard: TRIP 1 and TRIP 2 cards now show distance to one decimal place, matching the details dialog.
- Record logs: captures additional battery current signals to identify the right source on models where the Car screen reports 0 W battery power (#429).
- Record logs: captures blind-spot camera frame brightness one second after opening to diagnose black camera windows (#409, #397).

### Fixed
- Power-off Telegram report: the first line now includes the date (for example, "DiKa: car turned off 14.11 at 18:42") so delayed messages still show which day the car stopped (#413).
- Car screen, "Full cycles": the count no longer drops to 1 after the car sleeps; the app retains the last battery energy counter until the car reports a fresh reading. The Charges screen uses the same logic.
- Voice assistant: now knows how to raise, lower, and enable auto mode for the electric spoiler, and how to put those actions into rules (#383).
- Offline voice commands: added short phrases to raise, lower, and turn on auto mode for the spoiler (#383).
- Voice assistant: can now turn the rear logo light on and off, matching Automation.
- Automation: when a command was sent to the car but the result could not be read back, the step now reports "Car did not confirm the command" instead of "Command did not reach the car" (for steering-wheel and rear seat heating, HUD, battery preheating, and spoiler).
- Voice assistant: if an online voice fails to respond, the reply falls back to the local voice and displays the reason on screen instead of staying silent. If OpenRouter rejects the request due to account privacy settings, the message explains why and points to the settings URL. Failure reasons are also logged.
- Voice commands at highway speed: tire and wind noise no longer hold the microphone open indefinitely; in a noisy cabin the phrase ends once volume returns to the ambient floor, while quiet cabins behave as before (thanks to Dmitrijsmok, PR #436).
- Speech recognition model is no longer deleted and re-downloaded on its own when DiLink 3/4 restarts the app during initial model loading; files are removed only when genuinely corrupted, and pressing the voice button during loading no longer says "Voice model not loaded" (thanks to Dmitrijsmok, PR #436).
- Legacy firmwares where vehicle telemetry was missing (such as Yuan Pro 2022 on DiLink 3.0): the app now locates the right signals and displays SOC, mileage, speed, and other live values (#443).
- Car screen: a motor the car does not have now shows dashes instead of bogus temperatures (#426).

## [4.4.1] - 2026-11-14

### Added
- Automation: new "Spoiler: raise", "Spoiler: lower", and "Spoiler: automatic mode on" actions for cars with an electric spoiler (Song L and others) (#383). Lowering and enabling automatic mode work only while moving—on a parked car with the spoiler raised, the app refuses to lower it, matching BYD's built-in voice assistant. Commands are also declined whenever the car forbids movement or on cars without a spoiler.
- Car screen, "Battery · now" card: shows minimum and maximum battery temperatures next to the average when the car reports them, e.g. "23°C (21…25)".

### Fixed
- TRIP 1 and TRIP 2 with auto-reset after charging: when arriving at a charger without powering off the car, resetting the counter no longer adds the pre-charge trip distance and duration back in (affected models where the charging gun signal is not reported, such as Song).
- Car screen: updated the "power" hint in the "Motors and inverters" card to explain accurately that it shows total vehicle power (negative while charging).
- Trips recorded directly by the app (Song, Atto, and other models without BYD's energydata trip log): a 12V reset can no longer record impossible energy values like 54,300 kWh that skewed weekly totals and consumption chips; existing affected trips are repaired automatically on first launch (#428).

## [4.4.0] - 2026-11-13

### Added
- Telegram report: added a "Battery temperature" option showing average battery temperature on its own line, plus min and max when reported (#414).
- Blind-spot cameras: added a "Hide camera after" slider from 5 to 60 seconds ("no limit" by default). When a turn signal stays on for a long time, the camera and warning frame leave the screen after the timeout and return on the next turn signal.
- Offline voice commands: "drive home", "route to work", "open navigator", and similar phrases now work without the AI agent. Routes go to the DiKa "Home" or "Work" place, or fall back to the navigator's saved Home/Work address (#416).
- Blind-spot cameras: logs first-frame brightness and firmware camera descriptors on cars where the camera window stays black; unaffected cars behave identically (#409, #397).

### Fixed
- Telegram reports: queued offline reports now deliver in order—power-off reports first, then other reports from oldest to newest (other reports wait up to 5 minutes for power-off reports) (#413).
- Voice assistant: migrated the Gemini online voice to the `gemini-3.8-flash-tts` model before Google retires the previous model on November 17, 2026 (#423).
- Restore ADB after reboot: the app now tries re-enabling standard ADB first without any dialog. If the "Allow wireless debugging" prompt appears, the app taps it automatically only when the prompt matches the car's current Wi-Fi network; when geolocation is off and the network address is hidden, the dialog is matched by text so geolocation is not required (#368).
- Car screen: moved the "power" row from "Battery · now" to "Motors and inverters" since it represents motor power rather than battery power.
- Battery temperature color: cold battery temperature on the Dashboard no longer turns the reading and frame red; below 5 °C and above 45 °C are yellow, and red is reserved for overheating above 50 °C. The Car screen now uses the same color scale.
- Hybrids: engine charging of the battery while driving is no longer logged as a charging session (#426).
- Hybrids: trips no longer lose their kWh figure if the car stops reporting the energy counter right at power-off (#426).
- Hybrids on older firmware (such as Tang DM 2021): the app now detects fuel signals and identifies the car as a hybrid instead of an EV (#394).
- Split screen on Android 10 and 11 (DiLink 3 and 4): the app attempts to split the screen again instead of immediately refusing, and reports honestly when the firmware does not split it instead of saying "Done" (#385).
- Hazard lights: if the car accepts the command without actually turning hazards on, the rule step now reports "Car did not perform the command" instead of success. Added a tip under "Hazard lights: on" explaining how to turn them off and build a reverse-gear rule (#412).
- Windows half-open and vent commands: on firmwares without percentage window positioning, the app now sends standard window commands and remembers this capability instead of failing with "Command did not reach the car" (#417).

## [4.3.2] - 2026-11-12

### Added
- Automation: the "Wait" action between commands now accepts seconds, minutes, or hours up to 24 h (previously capped at 1 minute). While a rule is waiting, its trigger does not launch a second run, while widget, steering-wheel button, and voice triggers still work.
- Renamed the "Tech" tab to "Car" with a car icon, and gave the Trips tab a route icon.
- Unified warning colors across all screens: 12V battery turns yellow below 12.5 V and red below 12.0 V; traction battery SOC turns yellow below 20% and red below 10%.

### Fixed
- Automation import: one-time schedule triggers in the preview dialog now read in plain language (e.g. "tomorrow at 08:00, once") instead of raw ISO timestamps.
- Split screen 1/3 + 2/3: when cluster projection is set to "Factory", split screen no longer keeps asking for a reboot after every head-unit restart because the app stopped resetting the window-mode flag on startup.
- Automation: geofence "enter place" no longer fires when starting the car already inside the place, and "leave place" no longer fires when starting outside. Inside/outside state now persists across restarts (#418).
- Restore ADB: the "Allow wireless debugging" dialog no longer stacks repeatedly every 15 seconds while waiting for confirmation.
- "BYD cloud over Wi-Fi": on unsupported firmwares (DiLink 3 and 4), after the first attempt the row clearly states it is unavailable on this firmware and disables re-enabling (#330).
- Projection to cluster: on cars that support only "Extended" mode (DiLink 4.0), the settings row now says "Only 'Extended' works on this car" instead of showing "Factory" selected (#194).
- "Restore ADB after reboot": updated the description to clarify which firmwares need it, removed the promise that the dialog is always tapped automatically, and replaced the disabled toggle on Android 10 with "Not available on Android 10".
- Settings → Display: clearer labels and help text for "Auto-switch the cluster", "Cluster output mode", "Full cluster screen", "Steering wheel volume knob", and a top hint in the HUD card pointing to "HUD check".
- Automation: unified the wait-action label as "Wait" across editor, rule summary, and import preview, keeping "Cooldown" distinct.
- Hybrid Telegram report: shortened the fuel line to "Fuel: 7.6 l, avg 1.8 l/100 km", averaged across all trips with fuel data including electric driving.
- Car screen: renamed the Ah row to "Current battery capacity" so it is not confused with the rated capacity setting (#402).
- 12V battery advice now displays voltage to two decimal places so 12.45 V no longer reads "currently 12.5 V, below 12.5 V".

## [4.3.1] - 2026-11-06

### Added
- Automation: "Rear logo light: on" and "off" actions. Verified on Leopard 3 (#383).

### Fixed
- Automation import now validates rules with the same checks as the editor (invalid parameters, commands, schedules, wait duration, or more than 20 actions are flagged by number and rejected instead of silently failing later). Weekday values outside 1..7 are no longer treated as every day.
- Automation import now also scans subfolders of Download, such as Download/Telegram.
- Car screen: renamed "available battery power" to "battery capacity" in Ah to match diagnostic scanners; the voice assistant also uses the right name (#402).
- Car screen: inverter temperature of 30 °C now displays as a dash since the car does not report below 30 °C (#403).
- Trip details window now opens full-screen with nearly double the map height, the Close button at the top-left closer to the driver, and Play / Speed-Consumption / Segment controls in the header bar.

## [4.3.0] - 2026-11-05

### Added
- Moved the "Car" tab (then "Tech") to the bottom navigation bar as the second tab; tapping the Dashboard battery card still opens it as well.
- Offline voice commands for climate airflow direction: face, feet, face and feet, feet and windshield, and windshield ("turn on windshield defrost" still toggles the defrost button). Verified on Leopard 3 (#334).
- Trip details window: drag your finger along the chart under the map to scrub the trip position with live speed and battery-based consumption. Includes a Speed/Consumption color toggle, elevation, segment selection with its own stats, a Play button, and a direction arrow. Point-level consumption is available for trips recorded from this version onward. Idea and prototype by specdron (#349).
- Trip GPS points are now kept at full resolution for 30 days, then thinned to 1 point every 5 seconds (previously 1 per minute).

### Fixed
- Waze: "Home" and "Work" commands now open Waze favorites when Waze is set as the navigator (#334).
- Split screen on Android 10 and 11: reports that split screen is unavailable on this firmware instead of saying "Done" (#385).

## [4.2.0] - 2026-11-03

### Added
- Car screen → Diagnostics: fault codes can now be erased ("Erase all" or per-module erase), only in P. After erasing, the app re-scans modules and shows each result; active faults return immediately until their cause is fixed. Experimental feature used at your own risk—send codes to Telegram first if heading to a service center. Verified on Leopard 3, Han L, and Song Plus EV.
- Added a "Don't change the time zone from the network" setting for border areas where the head unit resets itself to Beijing time (#379).
- When no Telegram bot is configured, recorded logs now open the Android Share sheet (just like the fid catalog) so you can send them manually (#380).
- Added MDL and RON currencies (#376).

### Fixed
- Cluster and HUD navigation hints on Han 2022 and other cars without a factory HUD channel: maneuver arrows now appear immediately after head-unit reboot without running "HUD check" (#325).
- Diagnostics on Song L EV: fault codes are now decoded from the Song L manual rather than similar models (#377).
- Diagnostics: modules answering on two addresses are shown once without duplicating codes. Firmwares without a diagnostic service show a clear message suggesting firmware 1.6.0.
- Clearer labels: "URE" module renamed to "Powertrain", seat heating/ventilation tiles labeled "level 1–5 or off", and display actions labeled "Center screen: off / on".

## [4.1.0] - 2026-10-29

### Added
- Car screen: merged climate and tyres into one "Vehicle status" card with a top-down car silhouette showing pressure and temperature per wheel cleanly even at large font sizes. Displays cabin and outside PM2.5 air quality when the car has sensors.
- Car screen: new "Diagnostics" card displaying cluster warnings, days/km until service (when enabled in the car), and a manual "Scan" button (P only, read-only) that reads module fault codes formatted as in BYD service manuals (SAE style) with bundled descriptions and a hint for the benign remote-start key code. Codes can be sent to Telegram. Built on the read method from denza-lab (thanks to xor777).
- Automation: rear left and rear right seat heating actions (off, 1, 2), shown only on cars reporting rear seat heating (#327).

### Fixed
- Two short trips starting less than 5 minutes apart no longer merge and overwrite the first trip.
- Cluster navigation hints on Han 2022 and other cars without a factory HUD channel: turn arrows work again with Yandex Navigator 24.x (#325).
- Pressing the steering-wheel volume knob now pauses music on DiLink 3 and 4 (Han 2022, Seal 2022) when the setting is enabled (#326, #367).
- "By charges" tariff mode: Dashboard trip counters and Telegram cost lines now price the current trip using the stored battery energy cost instead of the home tariff.
- The "Disable built-in voice assistant" confirmation dialog now warns that BYD's Shortcuts app disappears along with it.

## [4.0.3] - 2026-10-27

### Fixed
- Car screen → "Battery · history": last full charge and calibration dates now refresh immediately after a charge finishes instead of requiring a screen reopen.
- Cluster music card (Song L and other non-UI7 cars): returns within a second after switching apps instead of disappearing for up to 10 seconds (#369).
- Trips resume recording after a head-unit reset or firmware update when DiKa was restored from backup; reset trip IDs are no longer mistaken for already-imported trips, and deleting a trip hides only that trip (#348).
- Voice assistant: replies are now clearly audible on cars with an external amplifier; the car ducks music as with the stock assistant and plays replies on the voice volume channel (#353).

## [4.0.2] - 2026-10-26

### Added
- Car screen → "Battery · history": shows the last 100% charge, days since then, and the last battery calibration (a charge from 9% or below to 100%), color-coded at 7/14 days for full charge and 90/180 days for calibration (#359).
- Telegram report: optional fields for trip start/end times, kWh consumed, and trip cost (off by default, available in both rules and power-off reports).
- Split screen: added a "How to launch" block in settings to assign a steering-wheel toggle button (with conflict checks), toggle the left-third widget tap, and view voice/automation tips.
- Split screen remembers the last app pair until the car powers off, then returns to the configured default pair.
- Automation and voice assistant: "Sunshade open 50%" and "Sunshade stop" actions (#362).
- Record logs now includes stock climate lines for seat heating to assist with rear-seat support (#327).

### Fixed
- Voice assistant on Android 10 (DiLink 3 and 4) no longer clips the start of spoken phrases (thanks to Dmitrijsmok, PR #358).
- Telegram report: editing custom text no longer causes the field list to jump on each keystroke (#344).
- Voice assistant: "open navigator" now launches the app selected under "Navigator for routes", falling back to Yandex Navigator if uninstalled (#334).
- Voice assistant: replaced generic "No connection to server" errors with clear messages when provider credits are exhausted, the model is not found, or the request is rejected (#363).
- Voice settings: removed the "Contacts access" item and post-restore check since call-by-name is not supported on DiLink.
- Driver seat heating level 3 now engages properly on cars using the fallback seat channel (#341).
- The app service no longer restarts and stays running while parked when DiKa was open at power-off.
- Trips continue saving even if the head-unit clock once jumped ahead into the future; stuck sync recovers automatically, and "Reset trip source detection" re-reads vehicle history (#348).
- Trip GPS tracks are still recorded when the head unit woke on its own before the drive while the car was off (#361).
- HUD: on cars where windshield hints froze while Yandex Navigator stayed in the foreground, hints now keep updating whenever DiKa's accessibility service is active (#325).

## [4.0.1] - 2026-10-14

### Added
- Recorded logs can now be sent directly to your Telegram bot with a "Send to Telegram" button after stopping, or automatically via the "Auto-send recorded log to Telegram" toggle (#324).

### Fixed
- Tapping "change" next to the fuel price on the Dashboard now opens the Tariffs screen instead of general Settings (#184).
- Android 14 head units: fixed an issue where the app misread certain vehicle responses (#329).
- Power-off Telegram report no longer fires falsely when pressing brake and Start in an already-on car; power-off detection now matches the car's own state.

## [4.0.0] - 2026-10-11

### Added
- DM-i and DM-o hybrid support (Song Pro, Song Plus, Tang L, Seal U, Leopard 5, Leopard 7, Leopard 8, Sealion 06, and more): the app detects hybrids automatically from the car's own counters with no manual profile. Shows the car's battery range under the SOC ring, adds a "Fuel" card on Dashboard and Car screen (tank level, fuel range, RPM, engine and battery mileage, lifetime litres), adds tank level and fuel range to the widget, displays hybrid period consumption as l/100 and kWh/100 over total distance, adds an "l" column to Trips, and supports fuel price per litre inside tariff periods. ABRP receives traction battery power; the voice assistant and Telegram reports know about fuel level and range. Electric vehicles are unaffected. Thanks to baileileicn and bolatbekb for dumps (#184).
- Automation and voice assistant: "Battery preheating: on" and "off" actions for EVs equipped with battery preheating in the stock Energy menu. Declines with a reason when the battery is warm, a cable is plugged in, or the car is a hybrid (#311).
- Automation and voice assistant: "Center screen: off" and "on" actions—turns off only the center display while music and apps keep running; tapping the screen wakes it again (#275).
- ABRP: restored the "Send coordinates to ABRP" setting (off by default) for tracking the car from a phone when ABRP is not running on the head unit. Leave it off when ABRP runs on the car. Thanks to `@ptuchik` (#302).

### Fixed
- BYD cloud over Wi-Fi: when BYD's server rejects the car, the status line now states this and notes that a Chinese VPN is required, and the timeout was raised from 5 s to 30 s (#310).
- Cluster navigation hints on DiLink 3.0: displays real maneuver distance and remaining trip distance instead of "-1", and formats travel time as "3 min" without the Chinese "分" character (#301).
- Maneuver arrow on HUD and cluster: clears properly after passing a turn and no longer disappears while stopped when the navigator is quiet (#294, #301).
- Floating widget on cars where the cluster and projection displays run as separate apps (Leopard 8, DiLink 5.1): their background windows are no longer treated as foreground app switches on the center screen (#303).

[Unreleased]: https://github.com/Harrison-Yuan/DiKa/compare/v1.5.4...HEAD
[1.5.4]: https://github.com/Harrison-Yuan/DiKa/compare/v1.5.3...v1.5.4
[1.5.3]: https://github.com/Harrison-Yuan/DiKa/compare/v1.5.2...v1.5.3
[1.5.2]: https://github.com/Harrison-Yuan/DiKa/compare/v1.5.1...v1.5.2
[1.5.1]: https://github.com/Harrison-Yuan/DiKa/compare/v1.5.0...v1.5.1
[1.5.0]: https://github.com/Harrison-Yuan/DiKa/compare/v1.4.0...v1.5.0
[1.4.0]: https://github.com/Harrison-Yuan/DiKa/compare/v1.3.0...v1.4.0
[1.3.0]: https://github.com/Harrison-Yuan/DiKa/compare/v1.2.3...v1.3.0
[1.2.3]: https://github.com/Harrison-Yuan/DiKa/compare/v1.2.2...v1.2.3
[1.2.2]: https://github.com/Harrison-Yuan/DiKa/compare/v1.2.1...v1.2.2
[1.2.1]: https://github.com/Harrison-Yuan/DiKa/compare/v1.2.0...v1.2.1
[1.2.0]: https://github.com/Harrison-Yuan/DiKa/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/Harrison-Yuan/DiKa/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/Harrison-Yuan/DiKa/releases/tag/v1.0.0
[5.1.0]: https://github.com/Harrison-Yuan/DiKa/releases/tag/v5.1.0
[5.0.1]: https://github.com/AndyShaman/DiKa/compare/v5.0.0...v5.0.1
[5.0.0]: https://github.com/AndyShaman/DiKa/compare/v4.7.1...v5.0.0
[4.7.1]: https://github.com/AndyShaman/DiKa/compare/v4.7.0...v4.7.1
[4.7.0]: https://github.com/AndyShaman/DiKa/compare/v4.6.0...v4.7.0
[4.6.0]: https://github.com/AndyShaman/DiKa/compare/v4.5.1...v4.6.0
[4.5.1]: https://github.com/AndyShaman/DiKa/compare/v4.5.0...v4.5.1
[4.5.0]: https://github.com/AndyShaman/DiKa/compare/v4.4.2...v4.5.0
[4.4.2]: https://github.com/AndyShaman/DiKa/compare/v4.4.1...v4.4.2
[4.4.1]: https://github.com/AndyShaman/DiKa/compare/v4.4.0...v4.4.1
[4.4.0]: https://github.com/AndyShaman/DiKa/compare/v4.3.2...v4.4.0
[4.3.2]: https://github.com/AndyShaman/DiKa/compare/v4.3.1...v4.3.2
[4.3.1]: https://github.com/AndyShaman/DiKa/compare/v4.3.0...v4.3.1
[4.3.0]: https://github.com/AndyShaman/DiKa/compare/v4.2.0...v4.3.0
[4.2.0]: https://github.com/AndyShaman/DiKa/compare/v4.1.0...v4.2.0
[4.1.0]: https://github.com/AndyShaman/DiKa/compare/v4.0.3...v4.1.0
[4.0.3]: https://github.com/AndyShaman/DiKa/compare/v4.0.2...v4.0.3
[4.0.2]: https://github.com/AndyShaman/DiKa/compare/v4.0.1...v4.0.2
[4.0.1]: https://github.com/AndyShaman/DiKa/compare/v4.0.0...v4.0.1
[4.0.0]: https://github.com/AndyShaman/DiKa/compare/v3.20.0...v4.0.0
