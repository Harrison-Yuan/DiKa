package com.dika.app.data.vehicle

import android.util.Log
import com.dika.app.data.nativestack.FidCatalog
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.car.WindowStateEncoding
import com.dika.car.WindowStrategy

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
 *  3. the catalog resolved the pane's area symbol (`CMD_WINDOW_*` preferred, door codes as the
 *     fallback other branches use) and a state encoding — the WINDOW_* control detents since 553,
 *     the BODYWORK_STATE_* read pair only as the fallback for firmwares without them.
 *
 * The driver pane is never routed here: its fid channel verifiably works on every car seen so far,
 * and the method path has no position, only detents.
 */
@Suppress("TooManyFunctions", "LongParameterList") // cohesive channel/probe/report surface; one strategy seam added for config blocks
class WindowMethodChannel(
    private val helper: HelperClient,
    private val catalog: () -> FidCatalog?,
    private val store: WindowChannelStore,
    // Auto-report plumbing (550): null context (unit tests) keeps the channel silent; production
    // wires BootScribe.windowReport, so the blind-pane verdicts reach the debug site by themselves.
    private val context: android.content.Context? = null,
    private val reporter: (android.content.Context, String) -> Unit = { ctx, body ->
        com.dika.app.diagnostics.BootScribe.windowReport(ctx, body)
    },
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * The window strategy in force for this car. A configuration block that selects
     * [WindowStrategy.METHOD_AREA] (Song Pro DM-i) enables the channel on its own; the store
     * switch stays for cars the shipped blocks do not describe yet.
     */
    private val strategy: () -> WindowStrategy = { WindowStrategy.FID_POSITION },
    /**
     * The state code the firmware accepts for a pane command. [WindowStateEncoding.DETENT] is the
     * firmware's own WINDOW_* grid; [WindowStateEncoding.BINARY] is 1 = open / 0 = closed. A
     * configuration block picks it so the field can settle which encoding a given firmware honours
     * without a model branch here (Song Pro DM-i, 2026-12-22: every detent write answered rc=0 and
     * moved nothing, so the block selects BINARY for the next test round).
     */
    private val stateEncoding: () -> WindowStateEncoding = { WindowStateEncoding.DETENT },
) {

    /** Null until the probe ran. True = the daemon reported a callable write method. */
    @Volatile private var probeOk: Boolean? = null

    /** The firmware declares getWindowState too — the read-back channel worth sampling on a pane
     *  the fid events never cover. Parsed from the probe line. */
    @Volatile private var readOk: Boolean = false

    /** getWindowOpenPercent(area) (557): the position read the OEM reference implementations use,
     *  and the only candidate feedback on a car whose getWindowState answers the link-error sentinel. */
    @Volatile private var percentOk: Boolean = false

    /** getWindowPermitState() (557): the car's own window-move permission (the driver's window-lock
     *  switch). Read once per process and carried in every report — without it a side pane that
     *  accepts every command and moves nothing is undiagnosable. */
    @Volatile private var permitOk: Boolean = false

    @Volatile private var permitState: Int? = null

    /** One-line description of the channel state, for the trace and the diagnostic dump. */
    @Volatile var status: String = "unprobed"
        private set

    /** Recent verdicts for the auto-report: newest last, capped. */
    private val verdicts = ArrayDeque<String>()
    private val verdictsLock = Any()
    @Volatile private var lastReportAtMs = 0L

    /** True when the car profile itself selects the method channel (not the manual switch). */
    fun enabledByProfile(): Boolean = strategy() == WindowStrategy.METHOD_AREA

    fun enabled(): Boolean = enabledByProfile() || store.methodChannelEnabled()

    /**
     * Ask the daemon once per process what the bodywork class actually offers. Fail-soft: any
     * transport answer (or none) only records itself; the fid window path is untouched either way.
     */
    suspend fun probe(): Boolean {
        probeOk?.let { return it }
        val info = runCatching { helper.windowMethodProbe() }.getOrNull()
        val ok = info != null
        probeOk = ok
        readOk = info?.contains("read=true") == true
        percentOk = info?.contains("percent=true") == true
        permitOk = info?.contains("permit=true") == true
        status = if (ok) "probe: $info" else "probe: daemon absent"
        if (permitOk) permitState = runCatching { helper.windowMethodPermit() }.getOrNull()
        Log.i(TAG, "window method: $status permit=$permitState")
        Trace.event(TraceArea.CAR, "window-method-probe", "ok" to ok, "info" to (info ?: "none"),
            "permit" to permitState)
        return ok
    }

    /**
     * The firmware's area code for a side pane. The car's own dedicated `CMD_WINDOW_*` family
     * first (Song Pro DM-i declares it — 552's constant dump), the door codes as the fallback
     * other branches use; null when the catalog has neither.
     */
    fun areaOf(pane: WindowPane): Int? {
        val cat = catalog() ?: return null
        return WINDOW_AREA_SYMBOLS[pane]?.let(cat::fidOf) ?: AREA_SYMBOLS[pane]?.let(cat::fidOf)
    }

    /**
     * The detent a percent target names, in the firmware's WINDOW_* CONTROL family (553):
     * close, vent (≤25), half (≤75), full — the same detent grid as the fid ctrl channel
     * (1/2/4/5), which this car's constant table mirrors exactly. The `BODYWORK_STATE_*` pair
     * (open/closed READ states) is only a fallback for firmwares without the control family:
     * its CLOSED=0 is WINDOW_INVALID there, which is why a close through the state codes can
     * be accepted and do nothing.
     */
    fun stateOf(targetPercent: Int): Int? {
        val cat = catalog() ?: return null
        if (stateEncoding() == WindowStateEncoding.BINARY) {
            // Plain open/closed: half and vent have no code here and degrade to OPEN.
            return cat.fidOf(if (targetPercent <= 0) STATE_CLOSED_SYMBOL else STATE_OPEN_SYMBOL)
        }
        val ctrl = when {
            targetPercent <= 0 -> cat.fidOf(CTRL_CLOSE_SYMBOL)
            targetPercent <= 25 -> cat.fidOf(CTRL_VENT_SYMBOL)
            targetPercent <= 75 -> cat.fidOf(CTRL_HALF_SYMBOL)
            else -> cat.fidOf(CTRL_FULL_SYMBOL)
        }
        return ctrl ?: cat.fidOf(if (targetPercent <= 0) STATE_CLOSED_SYMBOL else STATE_OPEN_SYMBOL)
    }

    /** Everything a method write needs for [pane], checked without touching the daemon. */
    fun readyFor(pane: WindowPane, targetPercent: Int): Boolean =
        enabled() && probeOk == true && pane in SIDE_PANES &&
            areaOf(pane) != null && stateOf(targetPercent) != null

    /** True once the daemon said the WINDOW_* control family resolved — which encoding went out. */
    fun usesControlFamily(): Boolean =
        stateEncoding() == WindowStateEncoding.DETENT && catalog()?.fidOf(CTRL_CLOSE_SYMBOL) != null

    /** Family marker for the report line: which encoding this write went out in. */
    private fun familyLabel(): String = when {
        stateEncoding() == WindowStateEncoding.BINARY -> "binary"
        usesControlFamily() -> "ctrl"
        else -> "state"
    }

    /**
     * Everything one dispatched method write learned. The firmware's acceptance code alone proved to
     * be worthless as a verdict (Song Pro DM-i, 2026-12-21: `rc=0` on every pane, glass standing
     * still), so the channel also carries what the method's OWN reads answered — and on a car where
     * both reads are absent, "no feedback exists" is itself the answer the caller must report.
     */
    data class Verdict(val rc: Int, val state: Int?, val percent: Int?)

    /**
     * Send the detent for [targetPercent] to [pane]. Null when nothing went out: not ready, daemon
     * absent, or the call itself failed — the caller then keeps the fid write exactly as before.
     * Every dispatched write is recorded for the auto-report with both read-backs and the car's
     * window-permit state, because the verdict a driver gets must not depend on a stick.
     */
    suspend fun write(pane: WindowPane, targetPercent: Int): Verdict? {
        if (!readyFor(pane, targetPercent)) return null
        val area = areaOf(pane) ?: return null
        val state = stateOf(targetPercent) ?: return null
        val name = pane.name.lowercase()
        val rc = runCatching { helper.windowMethodWrite(area, state) }.getOrNull()
        Log.i(TAG, "window method write: pane=$name target=$targetPercent area=$area " +
            "state=$state rc=$rc permit=${permitState ?: "-"}")
        Trace.event(TraceArea.CAR, "window-method-write", "pane" to name,
            "target" to targetPercent, "area" to area, "state" to state, "rc" to (rc ?: "none"),
            "permit" to permitState)
        record("write pane=$name target=$targetPercent area=$area state=$state " +
            "rc=${rc ?: "none"} family=${familyLabel()} " +
            "permit=${permitState ?: "-"}")
        val (stateNow, percent) = readBack(name, area, rc)
        maybeReport()
        return rc?.let { Verdict(it, stateNow, percent) }
    }

    /**
     * Read-backs of a dispatched write. On a pane the fid stream never covers, the method's own reads
     * are the only candidate signal: getWindowState (raw, semantics unknown, 65535 on the Song Pro)
     * and getWindowOpenPercent (557), which the OEM reference implementations treat as the position.
     * Each is asked only when the probe says the firmware declares it, and both ride the report so the
     * next build can decide whether to trust either — a read that never happened is never recorded as
     * a read that answered nothing.
     */
    private suspend fun readBack(name: String, area: Int, rc: Int?): Pair<Int?, Int?> {
        if (rc == null) return null to null
        val state = if (readOk) runCatching { helper.windowMethodRead(area) }.getOrNull() else null
        if (readOk) record("read pane=$name area=$area getWindowState=${state ?: "none"}")
        val percent = if (percentOk) runCatching { helper.windowMethodPercent(area) }.getOrNull() else null
        if (percentOk) record("percent pane=$name area=$area getWindowOpenPercent=${percent ?: "none"}")
        return state to percent
    }

    /** One verdict line into the ring (capped), for the auto-report body. */
    private fun record(line: String) = synchronized(verdictsLock) {
        if (verdicts.size >= VERDICT_RING) verdicts.removeFirst()
        verdicts.addLast(line)
    }

    /**
     * Fire the auto-report after a verdict: immediate for the first one of the process, then at
     * most one per [REPORT_MIN_GAP_MS] — the field test is a handful of commands, and each report
     * is a few hundred bytes.
     */
    private fun maybeReport() {
        val ctx = context ?: return
        val now = clock()
        if (lastReportAtMs != 0L && now - lastReportAtMs < REPORT_MIN_GAP_MS) return
        lastReportAtMs = now
        runCatching { reporter(ctx, reportBody()) }
            .onFailure { Log.w(TAG, "window report failed: ${it.javaClass.simpleName}") }
    }

    /** Everything the site needs to judge the channel: gate state, probe, codes, verdicts. */
    internal fun reportBody(): String = synchronized(verdictsLock) {
        buildString {
            appendLine("status: ${statusLine()}")
            verdicts.forEach { appendLine(it) }
            // The firmware's whole bodywork constant table (551): the accepted-but-still verdict
            // on-car proved the filtered few values are not enough — judging WHICH state encoding
            // a control method wants needs every BODYWORK_* symbol this car declares.
            bodyworkConstants().forEach { appendLine(it) }
        }
    }

    /** All `BYDAutoBodyworkDevice.*` symbols this car resolved, sorted, name=value. */
    internal fun bodyworkConstants(): List<String> =
        catalog()?.symbols?.entries
            ?.filter { it.key.startsWith("BYDAutoBodyworkDevice.") }
            ?.sortedBy { it.key }
            ?.map { "${it.key}=${it.value}" }
            ?: emptyList()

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
        return "$status family=${familyLabel()} " +
            "states=${stateOf(100) ?: "-"}/${stateOf(0) ?: "-"} areas=$areas " +
            "percent_read=$percentOk permit=${permitState?.toString() ?: "-"}"
    }

    companion object {
        private const val TAG = "WindowMethodChannel"

        /** Verdict lines kept for the auto-report (the test is a few commands per pane). */
        internal const val VERDICT_RING = 12

        /** Auto-report throttle after the first verdict of the process. */
        internal const val REPORT_MIN_GAP_MS = 10 * 60 * 1000L

        private val SIDE_PANES = setOf(WindowPane.PASSENGER, WindowPane.REAR_LEFT, WindowPane.REAR_RIGHT)

        /** Door-area symbols: the fallback family wheregoes' BodyworkHandler addresses windows with. */
        val AREA_SYMBOLS: Map<WindowPane, String> = mapOf(
            WindowPane.PASSENGER to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_FRONT",
            WindowPane.REAR_LEFT to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_REAR",
            WindowPane.REAR_RIGHT to "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_REAR",
        )

        /** The car's dedicated window-area family (552 dump) — the codes the window methods want. */
        val WINDOW_AREA_SYMBOLS: Map<WindowPane, String> = mapOf(
            WindowPane.PASSENGER to "BYDAutoBodyworkDevice.BODYWORK_CMD_WINDOW_RIGHT_FRONT",
            WindowPane.REAR_LEFT to "BYDAutoBodyworkDevice.BODYWORK_CMD_WINDOW_LEFT_REAR",
            WindowPane.REAR_RIGHT to "BYDAutoBodyworkDevice.BODYWORK_CMD_WINDOW_RIGHT_REAR",
        )

        /** The WINDOW_* control detents (553): the same 1/2/4/5 grid as the fid ctrl channel. */
        const val CTRL_FULL_SYMBOL = "BYDAutoBodyworkDevice.WINDOW_OPEN_FULL"
        const val CTRL_CLOSE_SYMBOL = "BYDAutoBodyworkDevice.WINDOW_CLOSE"
        const val CTRL_HALF_SYMBOL = "BYDAutoBodyworkDevice.WINDOW_OPEN_HALF"
        const val CTRL_VENT_SYMBOL = "BYDAutoBodyworkDevice.WINDOW_BREATH"

        const val STATE_OPEN_SYMBOL = "BYDAutoBodyworkDevice.BODYWORK_STATE_OPEN"
        const val STATE_CLOSED_SYMBOL = "BYDAutoBodyworkDevice.BODYWORK_STATE_CLOSED"

        /** Every symbol [FidCatalogManager.wantedSymbols] must keep for this channel. */
        val SYMBOLS: Set<String> =
            (AREA_SYMBOLS.values + WINDOW_AREA_SYMBOLS.values).toSet() +
            setOf(
                CTRL_FULL_SYMBOL, CTRL_CLOSE_SYMBOL, CTRL_HALF_SYMBOL, CTRL_VENT_SYMBOL,
                STATE_OPEN_SYMBOL, STATE_CLOSED_SYMBOL,
            )
    }
}
