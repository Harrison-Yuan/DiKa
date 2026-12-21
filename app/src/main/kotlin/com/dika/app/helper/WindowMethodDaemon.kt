package com.dika.app.helper

import android.util.Log
import com.dika.app.helper.push.FidPushSink
import com.dika.app.helper.push.deviceInstance
import com.dika.app.helper.push.recorderListenerFor

/**
 * Method-level window control through the firmware's own BYDAutoBodyworkDevice class (549).
 *
 * The Song Pro DM-i answers nothing on the fid channels for the non-driver windows: neither the
 * percent family nor the dedicated ctrl family moves the glass, and the state family never
 * pushes an event (fidrec 2026-12-20: physical switch throws produce zero bus events). The
 * wheregoes projects prove this bodywork class exposes named methods — setBodyWindowCtrlState,
 * getWindowState, setAllWindowState — that address the panes by AREA code instead of by fid, and
 * on branch 13.1.33 those codes exist only on this class (their WINDOW_AREA_* cousins are gone,
 * api_ref cross-branch check). So the app resolves the constant VALUES from the catalog dump
 * (dumpFidsCore includes this class since 549) and hands them to these three daemon entry points.
 *
 * Everything here is reflection over the boot classpath under app_process (hidden-API
 * enforcement inactive), the same surface the fid push registry already uses: [deviceInstance]
 * builds the singleton over the daemon's PermissiveContext, which is exactly what made the
 * bodywork LISTENER registration work on this car.
 *
 * The daemon never invents an area or state code: an absent class, absent method or a throwing
 * invoke all surface as status -1/-2 with the reason in [detail].
 */

/** Result of [windowMethodProbe]: status 0 = callable, info = what the firmware actually has. */
internal data class WindowMethodProbeResult(val status: Int, val info: String)

/** Result of [windowMethodCall]: status 0 = the method ran (value = its return), -1 unavailable, -2 invoke error. */
internal data class WindowMethodCallResult(val status: Int, val value: Int, val detail: String)

internal const val WINDOW_METHOD_CLASS = "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice"
internal const val WINDOW_METHOD_WRITE_NAME = "setBodyWindowCtrlState"
internal const val WINDOW_METHOD_READ_NAME = "getWindowState"

/** Cached device singleton — getInstance is idempotent, but the reflection is not free. */
@Volatile private var bodyworkDevice: Any? = null

private fun bodywork(): Any? = bodyworkDevice ?: runCatching {
    deviceInstance(WINDOW_METHOD_CLASS)
}.onFailure {
    Log.w("dika_helper", "window method: no $WINDOW_METHOD_CLASS instance: ${it.javaClass.simpleName}: ${it.message}")
}.getOrNull()?.also { bodyworkDevice = it }

private fun intMethod(dev: Any, name: String, params: Int): java.lang.reflect.Method? =
    runCatching {
        if (params == 2) {
            dev.javaClass.getMethod(name, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        } else {
            dev.javaClass.getMethod(name, Int::class.javaPrimitiveType)
        }
    }.getOrNull()

/**
 * Read-only survey of the method surface (touches no vehicle state): the class name, whether an
 * instance came up, and which of the window methods the firmware declares. The app logs this once
 * per boot into the trace, so a field report says exactly what this head unit has.
 */
internal fun windowMethodProbe(): WindowMethodProbeResult {
    val dev = bodywork() ?: return WindowMethodProbeResult(-1, "instance=none")
    val hasWrite = intMethod(dev, WINDOW_METHOD_WRITE_NAME, 2) != null
    val hasRead = intMethod(dev, WINDOW_METHOD_READ_NAME, 1) != null
    val hasAll = runCatching {
        dev.javaClass.getMethod("setAllWindowState", Int::class.javaPrimitiveType)
    }.getOrNull() != null
    val info = "class=${dev.javaClass.name} write=$hasWrite read=$hasRead all=$hasAll"
    Log.i("dika_helper", "window method probe: $info")
    val status = if (hasWrite || hasRead) 0 else -1
    return WindowMethodProbeResult(status, info)
}

/**
 * Enable-warm (553): a bodywork method call can be ACCEPTED (rc=0) while the device's bus path is
 * still cold — the field signature on the Song Pro DM-i (two drives: the glass never moved, and
 * the state read answers 65535). The one proven way this daemon gets a vendor device actually
 * wired is the recorder's registerListener(listener, featureIds), which runs the SDK's enable
 * path per fid (see FidPushRegistry and the "silent refuse" note there). Before the first write
 * of the process, register a throwaway recorder listener on the four window-position fids: the
 * sink drops everything, only the enable side effect matters. The recorder runs its own separate
 * listener instances, so an active fid recording is undisturbed.
 */
@Volatile private var warmDone = false

/** Bodywork device id and its four window percent READ fids on this firmware family. */
private const val BODYWORK_DEV = 1001
private val WARM_WINDOW_FIDS = intArrayOf(947912728, 1267728400, 947912736, 947912752)

private fun warmUpBodywork(dev: Any) {
    if (warmDone) return
    warmDone = true
    runCatching {
        val listener = recorderListenerFor(BODYWORK_DEV, FidPushSink { _, _, _, _ -> }) ?: return
        val register = dev.javaClass.methods.firstOrNull {
            it.name == "registerListener" && it.parameterTypes.size == 2 &&
                it.parameterTypes[0].isInstance(listener) && it.parameterTypes[1] == IntArray::class.java
        } ?: return
        register.invoke(dev, listener, WARM_WINDOW_FIDS)
        Log.i("dika_helper", "window method: bodywork enable-warm registered fids=${WARM_WINDOW_FIDS.joinToString(",")}")
    }.onFailure {
        Log.w("dika_helper", "window method: enable-warm failed: ${it.javaClass.simpleName}: ${it.message}")
    }
}

/**
 * Invoke one bodywork window method. [op] 1 = setBodyWindowCtrlState(area, state), 2 =
 * getWindowState(area). The raw method return value is reported unchanged — its acceptance
 * semantics are firmware-side and the app only logs them; a reply proves the call ran.
 */
internal fun windowMethodCall(op: Int, area: Int, state: Int): WindowMethodCallResult {
    val dev = bodywork() ?: return WindowMethodCallResult(-1, 0, "instance=none")
    if (op == 1) warmUpBodywork(dev)
    val name: String
    val method: java.lang.reflect.Method?
    val argsText: String
    when (op) {
        1 -> {
            name = WINDOW_METHOD_WRITE_NAME
            method = intMethod(dev, name, 2)
            argsText = "$area,$state"
        }
        2 -> {
            name = WINDOW_METHOD_READ_NAME
            method = intMethod(dev, name, 1)
            argsText = "$area"
        }
        else -> return WindowMethodCallResult(-1, 0, "op=$op unknown")
    }
    if (method == null) return WindowMethodCallResult(-1, 0, "method=$name absent")
    return runCatching {
        val rc = if (op == 1) method.invoke(dev, area, state) else method.invoke(dev, area)
        val value = (rc as? Int) ?: 0
        Log.i("dika_helper", "window call $name($argsText) -> $rc")
        WindowMethodCallResult(0, value, "rc=$rc")
    }.getOrElse { cause ->
        val root = generateSequence<Throwable>(cause) { it.cause }.last()
        Log.w("dika_helper", "window call $name($argsText) threw " +
            "${root.javaClass.simpleName}: ${root.message}")
        WindowMethodCallResult(-2, 0, "${root.javaClass.simpleName}:${root.message?.take(120)}")
    }
}
