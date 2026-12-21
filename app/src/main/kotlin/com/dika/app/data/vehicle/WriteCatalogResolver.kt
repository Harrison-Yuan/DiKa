package com.dika.app.data.vehicle

import android.util.Log
import com.dika.app.data.nativestack.FidCatalog
import com.dika.app.data.nativestack.WriteFidSymbols
import com.dika.car.WriteAction
import com.dika.car.WriteConstants

/**
 * Per-firmware write-address resolution against the loaded catalog.
 *
 * This is the write-side counterpart of the read resolver, kept in the app module because it
 * needs [FidCatalog] and the generated [WriteFidSymbols]. The profile's write table holds the
 * builtin address; a writer asks this resolver once per write so the address follows the
 * firmware that is actually installed.
 */
object WriteCatalogResolver {

    private const val TAG = "WriteAllowlist"

    private val DOORS_LOCK_ACTIONS = setOf("doors_unlock", "doors_lock")

    /** `BYDAUTO_DEVICE_BODYWORK` name, as the read resolver maps it too. */
    private const val BODYWORK_DEVICE_NAME = "BODYWORK"

    /**
     * The window write symbols this app knows how to write to, read off [WriteFidSymbols]
     * (both the target-position family and the open/close ctrl family). Used only to spot a
     * firmware that answers two of them with the SAME address.
     */
    private val WINDOW_WRITE_SYMBOLS: Set<String> =
        WriteFidSymbols.byFid.values.filterTo(LinkedHashSet()) { "_WINDOW_" in it }

    /**
     * Catalog-confirmed alternate write fid resolution (#531).
     * Only explicitly allowlisted per-symbol alternates are permitted — never arbitrary catalog fids.
     * Currently: `doors_unlock` / `doors_lock` (dev=1001) uses fid 383 ONLY when the loaded
     * firmware catalog confirms `Bodywork.BODYWORK_FOUR_DOOR_SET == 383` (Tang DM DiLink 3.0),
     * and every window entry follows this car's own address for its symbol ([resolveWindowFid]).
     */
    fun resolve(action: WriteAction, catalog: FidCatalog?): WriteAction {
        if (action.dev == WriteConstants.BODYWORK_DEV &&
            action.actionName in DOORS_LOCK_ACTIONS &&
            catalog?.fidOf(WriteConstants.DOORS_LOCK_SYMBOL) == WriteConstants.DOORS_LOCK_ALT_FID
        ) {
            return action.copy(address = action.address.copy(fid = WriteConstants.DOORS_LOCK_ALT_FID))
        }
        return resolveWindowFid(action, catalog)
    }

    /**
     * A window write belongs at the address THIS firmware computes for the symbol, not at the
     * number Leopard 3 gave it. `BYDAutoFeatureIds` derives fids at class-init time per platform
     * (see [FidCatalog]), and the window family is the one place that shows up as small indices
     * on DiLink 3.0: the 宋PLUS dump holds LF/RF/LR/RR target positions as 367/558/371/566 where
     * DiLink 5 holds 12762194xx. Writing the DiLink 5 number on such a car is accepted with
     * status=1 and moves nothing, so only the driver pane — reachable through its short-form
     * ctrl fid, which happens to be equal on both generations — ever acts.
     *
     * Conservative in every direction, exactly like the read resolver: no catalog, no symbol for
     * this fid, no symbol in this catalog, a non-positive value, the same value we already hold,
     * a firmware that puts the bodywork device somewhere else, or a catalog that answers two
     * window symbols with one address (the aggregate-fid shape that made "open all windows"
     * move only the driver one) all keep the compiled constant.
     */
    private fun resolveWindowFid(action: WriteAction, catalog: FidCatalog?): WriteAction {
        if (action.category != "windows") return action
        val symbols = catalog?.symbols ?: return action
        val symbol = WriteFidSymbols.byFid[action.writeFid] ?: return action
        val alt = symbols[symbol] ?: return action
        if (alt <= 0 || alt == action.writeFid) return action
        if (catalog.deviceOf(BODYWORK_DEVICE_NAME)?.let { it != action.dev } == true) return action
        if (WINDOW_WRITE_SYMBOLS.count { symbols[it] == alt } > 1) return action
        Log.i(
            TAG,
            "window fid: $symbol = $alt on this firmware, was ${action.writeFid} " +
                "(action=${action.actionName})",
        )
        return action.copy(address = action.address.copy(fid = alt))
    }
}
