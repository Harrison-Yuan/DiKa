package com.dika.app.tts.vendor

import com.autonavi.jni.tts.AudioManagerAdapter
import com.autonavi.jni.tts.AudioPlayerTask
import com.autonavi.jni.tts.IAudioTaskEventCallback
import com.autonavi.jni.tts.JNIAudioDelegate
import com.autonavi.jni.tts.JNIPlayer
import com.autonavi.jni.tts.JNIRecorder
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 一个可合成的厂商音色：SDK 的 speaker id 取自 code（就是 Java `String.hashCode`），
 * 模型是包内 `vcstts/acoustic/<code>` 那个文件。
 */
data class VcsVoice(val code: String, val acoustic: File)

/**
 * VCS（MultiTTS `vcstts` 引擎）native 合成适配层。
 *
 * 移植自 Renakoni/nextvol（Apache-2.0）的 VcsEngine，按 DiKa 的包装入：[workspace] 是 SDK 自己的
 * 可写工作区（不由某个语音包提供，见 [VendorVcsRuntime]），音色模型路径通过 `extend_font_name`
 * 逐音色声明，输出为 PCM16 单声道字节流，采样率由调用方从 MultiTTS Speaker 声明读取。
 *
 * 一个进程只允许存在一套 VCS 运行时：`nativeInit`/`nativeDestroy` 反复来一轮之后 SDK 会照常回调
 * onEnd 却不再吐一帧 PCM（车机 RAGJ76 2026-12-23 23:34：试听小团团成功 → 试听同包的
 * `xiaotuantuandongtai` 返回空 → 之后连小团团也永久为空）。所以本类没有销毁路径：
 * 音色之间只用 [synthesize] 里的 `nativeResetSpeaker` 切换，一次初始化服务到进程结束。
 */
class VcsEngine(
    private val workspace: File,
) {
    private var adapter: AudioManagerAdapter? = null
    @Volatile private var cancelled = false
    @Volatile private var complete: CountDownLatch? = null
    @Volatile private var output: ((ByteArray, Int) -> Unit)? = null
    private val failure = AtomicReference<Throwable?>()
    @Volatile private var playerHandle = 0L
    @Volatile private var taskId = 0L

    /** speakerId -> `"<code>:<acoustic absolute path>"`，SDK 按 id 回查字体。 */
    private val fonts = ConcurrentHashMap<Int, String>()

    @Volatile private var currentFont = ""

    /** True once [nativeInit] has run for this process; synthesis is then allowed without re-init. */
    val started: Boolean get() = adapter != null

    private val player = PcmPlayer()

    private val delegate = AudioDelegate()

    /**
     * The SDK hands every synthesized frame to this player. The whole vendor callback surface must be
     * overridden (the Java base class is abstract), and everything but the PCM path is a no-op —
     * DiKa never plays audio files through the SDK.
     */
    @Suppress("TooManyFunctions") // the JNIPlayer contract, not our design
    private inner class PcmPlayer : JNIPlayer() {
        override fun getCurrentPosition() = 0
        override fun preStartCheck(task: AudioPlayerTask) = 1
        override fun playPCMStart(task: AudioPlayerTask, format: Int) { taskId = task.taskId }

        // A throwing consumer (a cancelled coroutine) must not unwind into the native callback,
        // which would abort the process from vendor code: it is recorded and the wait ends.
        @Suppress("TooGenericExceptionCaught") // any consumer failure ends the synthesis
        override fun playPCMData(id: Long, audio: ByteArray, format: Int) {
            if (id == taskId && !cancelled && failure.get() == null) {
                try {
                    output?.invoke(audio, audio.size)
                } catch (problem: Throwable) {
                    failure.compareAndSet(null, problem)
                    complete?.countDown()
                }
            }
        }
        override fun playPCMDataFinished(id: Long, status: Int) { onMediaEvent(id, 2, 1, playerHandle) }
        override fun stopTTSPlay(reason: Int) { onMediaEvent(taskId, 4, reason, playerHandle) }
        override fun pause(id: Long) = Unit
        override fun resume(id: Long) = Unit
        override fun releasePlayer() = Unit
        override fun seekTo(position: Int) = Unit
        override fun setFocusStyle(style: Int) = Unit
        override fun setVolume(volume: Float) = Unit
        override fun stopAudioFilePlay(reason: Int) = Unit
        override fun taskEnd(type: Int, id: Long, reason: Int) = Unit
        override fun playAudioFile(id: Long, type: Short, data: String, position: Int, duration: Int) = Unit
        override fun playAudioFileStart(task: AudioPlayerTask) = Unit
    }

    /** The delegate the SDK calls back into: parameters in, player out, library paths as we lay them. */
    @Suppress("TooManyFunctions") // the JNIAudioDelegate contract, not our design
    private inner class AudioDelegate : JNIAudioDelegate() {
        override fun bindDelegate(handle: Long) = Unit
        override fun createPlayer(handle: Long): JNIPlayer {
            playerHandle = handle
            return player
        }
        override fun createRecorder(handle: Long): JNIRecorder = object : JNIRecorder() {
            override fun setConfig(rate: Int, channels: Int, format: Int, source: Int, size: Int) = 0
            override fun start() = 0
            override fun stop() = 0
        }
        override fun getLibPath() = ""
        override fun getLogSwitch() = false
        override fun isBackgroundMusicPlaying() = false
        override fun getTranslateParam() = "{}"
        override fun playbackLog(level: Int, message: String) = Unit
        override fun utLog(type: String, message: String) = Unit
        override fun onInited(success: Boolean) {
            if (!success) {
                failure.compareAndSet(null, IllegalStateException("VCS initialization failed"))
                complete?.countDown()
            }
        }

        // The SDK asks for a font by speaker id when it loads that speaker: answering with the
        // table (not with whichever voice was synthesized last) is what lets one runtime serve
        // every imported voice without a re-init per switch.
        override fun getExtendFontName(id: Int) = JSONObject()
            .put("ipId", id)
            .put("extend_font_name", fonts[id] ?: currentFont)
            .put("subName", fonts[id]?.substringBefore(':') ?: "")
            .toString()

        override fun getInitParam() = JSONObject()
            .put("workspace", File(workspace, "idst/asr").absolutePath)
            .put("debug_path", File(workspace, "idst/debug").absolutePath)
            .put("env", "0").put("keep_alive", "60").put("ossupload", "false")
            .put("dip", "10880").put("dic", "C3060").put("div", "ANDH111300")
            .put("tid", "xxxxxxxxxxxxxxxxx").put("diu", "xxxxxxxxxxxxxxxxx").put("adiu", "xxxxxxxxxxxxxxxxx")
            .put("extend_font_name", currentFont).put("ipId", 0).put("subName", subName()).toString()
    }

    private fun subName(): String = currentFont.substringBefore(':', "")

    // nativeInit / nativeSetDelegate are JNI: a missing symbol or an SDK-internal failure arrives as
    // an Error (UnsatisfiedLinkError, ExceptionInInitializerError), not as one of the checked types.
    @Suppress("TooGenericExceptionCaught") // any JNI outcome must leave the SDK destroyed, not half-live
    private fun initializeLocked() {
        if (adapter != null) return
        workspace.mkdirs()
        val current = AudioManagerAdapter()
        try {
            check(current.nativeSetDelegate(delegate) { _, _, _, _ -> }) {
                "VCS could not attach its PCM delegate"
            }
            current.nativeInit()
            adapter = current
        } catch (problem: Throwable) {
            runCatching { current.nativeDestroy() }
            adapter = null
            throw problem
        }
    }

    /**
     * Synthesizes [text] with [voice]. [speed] / [volume] use MultiTTS' 0..100 scale; output is
     * PCM16 mono. The runtime is initialized on first use and then reused — a voice switch is a
     * `nativeResetSpeaker`, never a re-init.
     */
    fun synthesize(
        voice: VcsVoice,
        text: String,
        speed: Float,
        volume: Float,
        emit: (ByteArray, Int) -> Unit,
    ) = synchronized(runtime) {
        require(voice.acoustic.isFile && voice.acoustic.length() > 0) { "Missing VCS voice model: ${voice.code}" }
        val id = speakerId(voice.code)
        val font = "${voice.code}:${voice.acoustic.absolutePath}"
        fonts[id] = font
        currentFont = font
        cancelled = false
        failure.set(null)
        output = emit
        val completion = CountDownLatch(1)
        complete = completion
        try {
            initializeLocked()
            val current = checkNotNull(adapter)
            // The SDK's speaker id is Java String.hashCode of the font name, not a model-content hash.
            current.nativeResetSpeaker(id) { }
            if (cancelled) throw CancellationException("VCS synthesis cancelled")
            failure.get()?.let { throw it }
            current.nativeSetTTSSpeed((speed / 50f).toDouble())
            current.nativeSetTTSVolume((volume / 50f).toDouble())
            val callback = object : IAudioTaskEventCallback {
                override fun onStart(id: Long) = !cancelled
                override fun onMiddle(id: Long, event: Int) = Unit
                override fun onEnd(id: Long, type: Int, reason: Int) { completion.countDown() }
            }
            val task = current.nativePlaySingle(
                0, text, OWNER, 0, -1.0, -1.0, 1000, -1, 600, -1, 1, callback, null,
            )
            check(task >= 0L) { "VCS synthesis could not start: $task" }
            check(completion.await(SYNTHESIS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "VCS synthesis timed out"
            }
            failure.get()?.let { throw it }
            if (cancelled) throw CancellationException("VCS synthesis cancelled")
        } finally {
            if (cancelled || failure.get() != null) adapter?.nativeStopWithOwner(OWNER, 0)
            output = null
            complete = null
        }
    }

    /**
     * There is deliberately no destroy path here: the SDK is a process-wide singleton, and a
     * second `nativeInit` after a `nativeDestroy` is exactly what left every imported voice
     * silent on the car. A deleted pack leaves its font entry behind, which costs one string.
     */
    fun cancel() {
        cancelled = true
        adapter?.let { runCatching { it.nativeStopWithOwner(OWNER, 0) } }
        complete?.countDown()
    }

    companion object {
        private const val OWNER: Short = 1700
        private const val SYNTHESIS_TIMEOUT_SECONDS = 30L
        private val runtime = Any()

        /** The id the SDK keys an imported voice by: the same hash its own font lookup uses. */
        fun speakerId(code: String): Int = code.hashCode()
    }
}
