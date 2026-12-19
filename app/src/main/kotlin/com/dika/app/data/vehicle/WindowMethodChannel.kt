package com.dika.app.data.vehicle

import android.util.Log
import com.dika.app.data.nativestack.FidCatalog
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea

/**
 * Method-level control of the side windows (549).
 *
 * The Song Pro DM-i is fully silent on the fid channels for the passenger and rear panes: the
 * percent and ctrl writes are accepted and move nothing, and no state event ever arrives — even
 * the physical switch throws produce zero bus traffic (fidrec 2026-12-20, 1.18 MB, five events,
 * all driver-side). The firmware's own BYDAutoBodyworkDevice still declares
 * setBodyWindowCtrlState/getWindowState, which address panes by AREA code; wheregoes proves the
 * methods exist on this branch while its WINDOW_AREA_* constants do NOT — so every code used
 * here is read back from the vehicle's own constant table (the catalog dump carries
 * BYDAutoBodyworkDevice since 549), never hardcoded.
 *
 * Three conditions gate a method write, all required:
 *  1. the user switched the channel on ([WindowChannelStore.methodChannelEnabled]) — on cars whose
 *     blind side windows DO move on the percent fid (ATTO3) a blind OPEN detent would overshoot a
 *     50 % request, so this stays an explicit opt-in until the detent semantics are mapped;
 *  2. the daemon probe saw the write method (once per process, [probe]);
 *  3. the catalog resolved the pane's area symbol and BODYWORK_STATE_OPEN/CLOSED.
 *
 * The driver pane is never routed here: its fid channel verifiably works on every car seen so far,
 * and the method path has no position, only detents.
 */
class WindowMethodChannel(
    private val helper: HelperClient,
    private val catalog: () -> FidCatalog?,
    private val store: WindowChannelStore,
) {

    /** Null until the probe ran. True = the daemon reported a callable write method. */
    @Volatile private var probeOk: Boolean? = null

    /** One-line description of the channel state, for the trace and the diagnostic dump. */
    @Volatile var status: String = "unprobed"
        private set

    fun enabled(): Boolean = store.methodChannelEnabled()

    /**
     * Ask the daemon once per process what the bodywork class actually offers. Fail-soft: any
     * transport answer (or none) only records itself; the fid window path is untouched either way.
     */
    suspend fun probe(): Boolean {
        probeOk?.let { return it }
        val info = runCatching { helper.windowMethodProbe() }.getOrNull()
        val ok = info != null
        probeOk = ok
        status = if (ok) "probe: $info" else "probe: daemon absent"
        Log.i(TAG, "window method: $status")
        Trace.event(TraceArea.CAR, "window-method-probe", "ok" to ok, "info" to (info ?: "none"))
        return ok
    }

    /** The firmware's area code for a side pane, or null when the catalog has no such symbol. */
    fun areaOf(pane: WindowPane): Int? =
        AREA_SYMBOLS[pane]?.let { catalog()?.fidOf(it) }

    /** The detent for a percent target: 0 closes, anything else opens fully (no position exists). */
    fun stateOf(targetPercent: Int): Int? =
        catalog()?.fidOf(if (targetPercent <= 0) STATE_CLOSED_SYMBOL else STATE_OPEN_SYMBOL)

    /** Everything a method write needs for [pane], checked without touching the daemon. */
    fun readyFor(pane: WindowPane, targetPercent: Int): Boolean =
        enabled() && probeOk == true && pane in SIDE_PANES &&
            areaOf(pane) != null && stateOf(targetPercent) != null

    /**
     * Send the detent for [targetPercent] to [pane]. Returns the raw method return code (0 and
     * friends are the firmware's own acceptance semantics — logged, never reinterpreted), or null
     * when nothing went out: not ready, daemon absent, or the call itself failed.
     */
    suspend fun write(pane: WindowPane, targetPercent: Int): Int? {
        if (!readyFor(pane, targetPercent)) return null
        val area = areaOf(pane) ?: return null
        val state = stateOf(targetPercent) ?: return null
        val rc = runCatching { helper.windowMethodWrite(area, state) }.getOrNull()
        Log.i(TAG, "window method write: pane=$pane target=$targetPercent area=$area " +
            "state=$state rc=$rc")
        Trace.event(TraceArea.CAR, "window-method-write", "pane" to pane.name.lowercase(),
            "target" to targetPercent, "area" to area, "state" to state, "rc" to (rc ?: "none"))
        return rc
    }

    /** The method's own state read for [pane] (getWindowState). Null = absent/unreadable. */
    suspend fun read(pane: WindowPane): Int? {
        if (probeOk != true || pane !in SIDE_PANES) return null
        val area = areaOf(pane) ?: return null
        return runCatching { helper.windowMethodRead(area) }.getOrNull()
    }

    /** A compact state for wake snapshots / the diagnostic dump: "off" | "unprobed" | probe + resolved codes. */
    fun statusLine(): String {
        if (!enabled()) return "off"
        val areas = SIDE_PANES.joinToString(" ") { pane ->
            "${pane.name.lowercase()}=${areaOf(pane) ?: "-"}"
        }
        return "$status states=${stateOf(100) ?: "-"}/${stateOf(0) ?: "-"} areas=$areas"
    }

    companion object {
        private const val TAG = "WindowMethodChannel"

        private val SIDE_PANES = setOf(WindowPane.PASSENGER, WindowPane.REAR_LEFT, WindowPane.REAR_RIGHT)

        /** Area symbols as the firmware's BYDAutoBodyworkDevice declares them (wheregoes
         *  BodyworkHandler uses the same names for window areas; doors and windows share the code). */
        val AREA_SYMBOLS: Map<WindowPane, String> = mapOf(
            WindowPane.PASSENGER to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_FRONT",
            WindowPane.REAR_LEFT to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_REAR",
            WindowPane.REAR_RIGHT to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_REAR",
        )

        const val STATE_OPEN_SYMBOL = "BYDAutoBodyworkDevice.BODYWORK_STATE_OPEN"
        const val STATE_CLOSED_SYMBOL = "BYDAutoBodyworkDevice.BODYWORK_STATE_CLOSED"

        /** Every symbol [FidCatalogManager.wantedSymbols] must keep for this channel. */
        val SYMBOLS: Set<String> =
            AREA_SYMBOLS.values.toSet() + setOf(STATE_OPEN_SYMBOL, STATE_CLOSED_SYMBOL)
    }
}
