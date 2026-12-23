package com.dika.voice.tts.pack

import com.dika.voice.core.VoiceGender
import com.dika.voice.tts.TtsFamilyRegistry
import com.dika.voice.tts.TtsModelKind
import com.dika.voice.tts.VoiceFrontend
import com.dika.voice.tts.VoicePack
import org.json.JSONObject
import java.io.File

/**
 * MultiTTS 语音包适配器。
 *
 * 真实包结构（zip 根层）：`engines.yaml`、`config.yaml` 与按引擎代号分目录的资源，
 * 其中 sherpa-onnx 引擎的模型在 `sherpa/<modelDir>/`、头像在 `sherpa/avatar/`。
 * `sherpa` 引擎转成 [VoicePack]（走 sherpa-onnx 内核）；已适配 native SDK 的厂商引擎
 * （当前为 `vcstts`）转成 [VendorVoicePack]；其余厂商模型作为 unsupported 明确报出。
 */
class MultiTtsPackAdapter(
    private val families: TtsFamilyRegistry = TtsFamilyRegistry.Default,
    private val supportedEngineCodes: Set<String> = setOf(ENGINE_SHERPA),
    private val vendorEngineCodes: Set<String> = setOf(ENGINE_VCSTTS),
) : PackFormatAdapter {

    override val formatId: String = FORMAT_ID

    override fun matches(rootDir: File): Boolean =
        File(rootDir, CONFIG_FILE).isFile && File(rootDir, ENGINES_FILE).isFile

    override fun read(rootDir: File): PackImportResult {
        val warnings = mutableListOf<String>()
        val engines = readEngines(File(rootDir, ENGINES_FILE), warnings)
        val groups = readConfig(File(rootDir, CONFIG_FILE), warnings)
        val engineNames = engines.associate { it.code to it.name }
        val packs = mutableListOf<ImportedVoicePack>()
        val vendorPacks = mutableListOf<VendorVoicePack>()
        val unsupported = mutableListOf<UnsupportedPackEntry>()

        groups.forEach { (group, speakers) ->
            when {
                group in supportedEngineCodes -> speakers.forEach { speaker ->
                    when (val converted = convertSherpaSpeaker(rootDir, speaker, warnings)) {
                        is Converted.Ok -> packs += converted.voice
                        is Converted.Skipped -> unsupported += UnsupportedPackEntry(
                            engine = group,
                            displayName = speaker.name.ifBlank { speaker.code },
                            voiceCount = 1,
                            reason = converted.reason,
                        )
                    }
                }
                group in vendorEngineCodes -> speakers.forEach { speaker ->
                    when (val converted = convertVendorSpeaker(rootDir, group, speaker, warnings)) {
                        is ConvertedVendor.Ok -> vendorPacks += converted.voice
                        is ConvertedVendor.Skipped -> unsupported += UnsupportedPackEntry(
                            engine = group,
                            displayName = speaker.name.ifBlank { speaker.code },
                            voiceCount = 1,
                            reason = converted.reason,
                        )
                    }
                }
                else -> unsupported += UnsupportedPackEntry(
                    engine = group,
                    displayName = engineNames[group] ?: group,
                    voiceCount = speakers.size,
                    reason = "当前内核仅支持 MultiTTS 的 $ENGINE_SHERPA 引擎与已接入的厂商引擎，暂不支持 $group",
                )
            }
        }
        return PackImportResult(
            formatId = FORMAT_ID,
            packs = packs,
            vendorPacks = vendorPacks,
            unsupported = unsupported,
            warnings = warnings,
        )
    }

    private sealed interface ConvertedVendor {
        class Ok(val voice: VendorVoicePack) : ConvertedVendor
        class Skipped(val reason: String) : ConvertedVendor
    }

    private fun convertVendorSpeaker(
        rootDir: File,
        engine: String,
        speaker: MultiTtsSpeaker,
        warnings: MutableList<String>,
    ): ConvertedVendor {
        if (speaker.code.isBlank()) return ConvertedVendor.Skipped("speaker 缺少 code")
        val root = rootDir.canonicalFile
        val engineDir = File(root, engine).canonicalFile
        if (engineDir != root && !engineDir.path.startsWith(root.path + File.separator)) {
            return ConvertedVendor.Skipped("引擎目录越界: $engine")
        }
        if (!engineDir.isDirectory) return ConvertedVendor.Skipped("缺少引擎资源目录 $engine")
        if (engine == ENGINE_VCSTTS && !File(engineDir, "acoustic/${speaker.code}").isFile) {
            return ConvertedVendor.Skipped("缺少 VCS 模型文件 $engine/acoustic/${speaker.code}")
        }
        val sampleRate = speaker.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
        if (speaker.sampleRate <= 0) warnings += "${speaker.code}: sampleRate 缺失，按 $DEFAULT_SAMPLE_RATE 处理"
        return ConvertedVendor.Ok(
            VendorVoicePack(
                id = "multitts-$engine-${slug(speaker.code)}",
                engine = engine,
                code = speaker.code,
                displayName = speaker.name.ifBlank { speaker.code },
                gender = if (speaker.gender == 1) VoiceGender.MALE else VoiceGender.FEMALE,
                sampleRate = sampleRate,
                locale = speaker.locale,
                desc = speaker.desc,
                avatar = speaker.avatar,
                packDir = root,
                engineDir = engineDir,
            ),
        )
    }

    private sealed interface Converted {
        class Ok(val voice: ImportedVoicePack) : Converted
        class Skipped(val reason: String) : Converted
    }

    private fun convertSherpaSpeaker(
        rootDir: File,
        speaker: MultiTtsSpeaker,
        warnings: MutableList<String>,
    ): Converted {
        if (speaker.code.isBlank()) return Converted.Skipped("speaker 缺少 code")
        val param = parseParam(speaker, warnings)
        val modelDir = param.string("modelDir")?.ifBlank { null } ?: speaker.code
        val engineRoot = File(rootDir, ENGINE_SHERPA).canonicalFile
        val sourceDir = File(engineRoot, modelDir).canonicalFile
        if (sourceDir != engineRoot && !sourceDir.path.startsWith(engineRoot.path + File.separator)) {
            return Converted.Skipped("modelDir 越界: $modelDir")
        }
        if (!sourceDir.isDirectory) return Converted.Skipped("缺少模型目录 $ENGINE_SHERPA/$modelDir")

        val entries = sourceDir.listFiles()?.filter { !it.name.startsWith("._") && it.name != ".DS_Store" }
            ?: emptyList()
        val files = entries.filter { it.isFile }
        val dirs = entries.filter { it.isDirectory }
        val onnx = files.firstOrNull { it.name.endsWith(".onnx") }
            ?: return Converted.Skipped("模型目录缺少 .onnx: $ENGINE_SHERPA/$modelDir")
        val readme = files.firstOrNull { it.name.startsWith("README") }
            ?.let { runCatching { it.readText() }.getOrDefault("") }
            .orEmpty()
        val kind = inferKind(modelDir, files, readme)
        if (families.find(kind) == null) {
            return Converted.Skipped("模型族 ${kind.id} 尚未接入（sherpa/$modelDir）")
        }

        val tokens = files.firstOrNull { it.name == TOKENS_FILE }?.name
        val lexicons = files.filter { it.name.startsWith("lexicon") }.map { it.name }.sorted()
        if (tokens == null) return Converted.Skipped("缺少 $TOKENS_FILE（sherpa/$modelDir）")
        if (kind == TtsModelKind.VITS_LEXICON && lexicons.isEmpty()) {
            return Converted.Skipped("VITS 包缺少 lexicon 文件（espeak 前端尚未接入）: sherpa/$modelDir")
        }
        val fsts = files.filter { it.name.endsWith(".fst") }.map { it.name }.sortedWith(FST_ORDER)
        if (files.any { it.name.endsWith(".far") }) {
            warnings += "sherpa/$modelDir 含 .far 规则文件，当前前端只传递 .fst"
        }
        val frontend = VoiceFrontend(
            model = onnx.name,
            tokens = tokens,
            lexicon = lexicons.firstOrNull(),
            dictDir = dirs.firstOrNull { it.name == "dict" }?.name,
            dataDir = dirs.firstOrNull { it.name.startsWith("espeak-") }?.name,
            fsts = fsts,
        )
        val speakerId = param.int("speakerId") ?: 0
        val locale = speaker.locale?.takeIf { it.isNotBlank() }
        if (locale == null) warnings += "${speaker.code}: 缺少 locale，按 zh 处理"

        val pack = VoicePack(
            id = "multitts-${slug(speaker.code)}",
            labelRes = 0,
            url = "",
            gender = if (speaker.gender == 1) VoiceGender.MALE else VoiceGender.FEMALE,
            modelDirId = "multitts-$ENGINE_SHERPA-${slug(modelDir)}",
            speakerId = speakerId,
            sizeMb = sizeMb(sourceDir),
            kind = kind,
            languages = languagesFromLocale(locale),
            displayName = speaker.name.ifBlank { speaker.code },
            speakerIds = listOf(speakerId),
            frontend = frontend,
        )
        val family = families.familyFor(kind)
        if (!family.hasLayout(sourceDir, pack)) {
            val missing = family.requiredFiles(pack).filterNot { File(sourceDir, it).isFile }
            val reason = "模型目录不完整（sherpa/$modelDir 缺少 ${missing.joinToString(", ")}）"
            return Converted.Skipped(reason)
        }
        return Converted.Ok(ImportedVoicePack(pack = pack, sourceDir = sourceDir))
    }

    private class ParamJson(private val json: JSONObject?) {
        fun string(key: String): String? {
            val obj = json ?: return null
            if (!obj.has(key) || obj.isNull(key)) return null
            return obj.opt(key)?.toString()
        }

        fun int(key: String): Int? = string(key)?.trim()?.toIntOrNull()
    }

    private fun parseParam(speaker: MultiTtsSpeaker, warnings: MutableList<String>): ParamJson {
        val raw = speaker.param?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return ParamJson(null)
        return runCatching { ParamJson(JSONObject(raw)) }
            .onFailure { warnings += "${speaker.code}: param 不是合法 JSON，使用默认值" }
            .getOrElse { ParamJson(null) }
    }

    private fun readEngines(file: File, warnings: MutableList<String>): List<MultiTtsEngine> {
        val root = runCatching { MultiTtsYaml.parse(file.readText(Charsets.UTF_8)) }
            .onFailure { warnings += "engines.yaml 解析失败: ${it.message}" }
            .getOrNull() as? Map<*, *> ?: return emptyList()
        val list = root["engines"] as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            val code = map.string("code") ?: return@mapNotNull null
            MultiTtsEngine(
                code = code,
                name = map.string("name") ?: code,
                type = map.string("type"),
                url = map.string("url"),
            )
        }
    }

    private fun readConfig(file: File, warnings: MutableList<String>): Map<String, List<MultiTtsSpeaker>> {
        val root = runCatching { MultiTtsYaml.parse(file.readText(Charsets.UTF_8)) }
            .onFailure { warnings += "config.yaml 解析失败: ${it.message}" }
            .getOrNull() as? Map<*, *> ?: return emptyMap()
        val groups = LinkedHashMap<String, List<MultiTtsSpeaker>>()
        root.forEach { (rawGroup, rawSpeakers) ->
            val group = rawGroup?.toString() ?: return@forEach
            val items = rawSpeakers as? List<*> ?: return@forEach
            val speakers = items.mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val code = map.string("code") ?: return@mapNotNull null
                MultiTtsSpeaker(
                    code = code,
                    name = map.string("name") ?: code,
                    group = group,
                    gender = map.string("gender")?.toIntOrNull() ?: 0,
                    locale = map.string("locale"),
                    param = map.string("param"),
                    extendUI = map.string("extendUI"),
                    desc = map.string("desc"),
                    avatar = map.string("avatar"),
                    sampleRate = map.string("sampleRate")?.toIntOrNull() ?: 0,
                    speed = map.string("speed")?.toFloatOrNull() ?: 1f,
                    volume = map.string("volume")?.toFloatOrNull() ?: 1f,
                    pitch = map.string("pitch")?.toFloatOrNull() ?: 1f,
                    note = map.string("note"),
                    type = map.string("type")?.toIntOrNull() ?: 0,
                )
            }
            if (speakers.isEmpty() && items.isNotEmpty()) {
                warnings += "$group: 未解析出任何音色"
            }
            groups[group] = speakers
        }
        return groups
    }

    private fun inferKind(modelDir: String, files: List<File>, readme: String): TtsModelKind {
        val dir = modelDir.lowercase()
        val doc = readme.lowercase()
        val hasVoices = files.any { it.name == "voices.bin" }
        return when {
            hasVoices && (doc.contains("kokoro") || dir.contains("kokoro")) -> TtsModelKind.KOKORO
            hasVoices && (doc.contains("kitten") || dir.contains("kitten")) -> TtsModelKind.KOKORO
            files.any { it.name.startsWith("hifigan") } || doc.contains("matcha") || dir.contains("matcha") ->
                TtsModelKind.MATCHA
            else -> TtsModelKind.VITS_LEXICON
        }
    }

    private fun languagesFromLocale(locale: String?): Set<String> {
        val primary = locale?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase()
        return if (primary.isNullOrEmpty()) setOf("zh") else setOf(primary)
    }

    private fun sizeMb(dir: File): Int {
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return ((bytes + MB - 1) / MB).toInt().coerceAtLeast(1)
    }

    private fun slug(raw: String): String =
        raw.trim().lowercase()
            .replace(Regex("[^\\p{L}\\p{N}._-]+"), "-")
            .trim('-')
            .ifEmpty { "voice" }

    private fun Map<*, *>.string(key: String): String? {
        val value = this[key] ?: return null
        if (value is Map<*, *> || value is List<*>) return null
        return value.toString()
    }

    companion object {
        const val FORMAT_ID = "multitts"
        const val ENGINE_SHERPA = "sherpa"
        const val ENGINE_VCSTTS = "vcstts"
        private const val DEFAULT_SAMPLE_RATE = 16_000
        private const val CONFIG_FILE = "config.yaml"
        private const val ENGINES_FILE = "engines.yaml"
        private const val TOKENS_FILE = "tokens.txt"
        private const val MB = 1024L * 1024L

        private val FST_ORDER = Comparator<String> { a, b ->
            val pa = fstRank(a)
            val pb = fstRank(b)
            if (pa != pb) pa.compareTo(pb) else a.compareTo(b)
        }

        private fun fstRank(name: String): Int = when {
            name.contains("phone") -> 0
            name.contains("date") -> 1
            name.contains("number") -> 2
            else -> 3
        }

        /** 解包 zip 后再按目录解析。 */
        fun readZip(
            zip: File,
            workDir: File,
            families: TtsFamilyRegistry = TtsFamilyRegistry.Default,
        ): PackImportResult {
            PackArchive.extractZip(zip, workDir)
            return MultiTtsPackAdapter(families).read(workDir)
        }
    }
}
