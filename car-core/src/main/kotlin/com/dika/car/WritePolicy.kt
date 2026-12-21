package com.dika.car

/**
 * The write-safety policy every write table is built through.
 *
 * [FORBIDDEN_WRITE_DEVICES] is the default: those devices are the car's own state-of-truth
 * modules. A small set of individually approved comfort fids is carved out of that default,
 * and a carve-out that accepts only a few values is further restricted by
 * [RESTRICTED_VALUES]. Both lists are part of the contract: a per-model override block may
 * add or move entries, but it can only ever write inside this policy.
 */
object WritePolicy {

    /**
     * Per-(dev,fid) carve-outs from [FORBIDDEN_WRITE_DEVICES]. dev=1023 (global powerState)
     * and dev=1004 (light enums) are blanket-banned, but BYD's own system app
     * (BYDAutoSettingDevice, byddiagnosetool decompile) drives the cabin/ambient lights and
     * the DRL through these specific comfort fids via autoservice setInt — the same channel
     * D+ used. Only these exact pairs are exempt; the rest of dev=1023/1004 stays banned.
     */
    val BANNED_DEV_FID_EXCEPTIONS: Set<Pair<Int, Int>> = setOf(
        1023 to 1330643002, // SET_INSIDE_LIGHT_STATE_SET (interior light on/off)
        1023 to 1069547536, // SET_INTERIOR_ATMOSPHERE_LAMP_BRIGHTNESS_SET (ambient)
        1004 to 1125122118, // DRL (daytime running lights) on/off
        1004 to 871366669, // hazard lights — live-validated on Leopard 3 2026-07-31
        1004 to 1324621876, // LIGHT_REAR_GLOW_LOGO_STATE_SET (rear logo light, #383) — live-validated on Leopard 3 2026-11-06
        1023 to 850427920, // fridge WORKING_STATUS_SET (cool/heat/off) — com.byd.car.icebox
        1023 to 850427928, // fridge TEMP_REGULATION_SET — com.byd.car.icebox
        1023 to 944767029, // SET_STEERING_WHEEL_HEAT_STATE_SET - BYDAutoSettingDevice, unvalidated
        // SET_AUTO_STEER_WHEEL_HEATING_GEAR_SET (#408) - steering heat level 1..5.
        // Only values 1..5 pass, see [RESTRICTED_VALUES]; config and gear read fids stay banned.
        WriteConstants.STEERING_HEAT_STATE_DEV to WriteConstants.STEERING_HEAT_LEVEL_FID,
        // SETTING_PRESELECTED_DRIVING_MODE_SET — the BYD voice assistant's drive mode write.
        // Only the values of [RESTRICTED_VALUES] pass, see there.
        WriteConstants.DRIVE_MODE_DEV to WriteConstants.DRIVE_MODE_WRITE_FID,
        // SET_HUD_SWITCH_SET — the HUD master switch (stock settings HudSwitchModel, BYD voice
        // HeadUpDisplayApiImpl). Only 1 (on) and 2 (off) pass, see [RESTRICTED_VALUES].
        WriteConstants.HUD_DEV to WriteConstants.HUD_SWITCH_FID,
        // CHARGING_PREHEAT_SET — the stock «Battery Warm-up» toggle (CarSetting ChargingPreheat,
        // #311). Only 1 (on) and 2 (off) pass, see [RESTRICTED_VALUES]; the rest of the
        // charging device stays banned. Carve-out approved by the owner 2026-10-10.
        WriteConstants.BATTERY_PREHEAT_DEV to WriteConstants.BATTERY_PREHEAT_SET_FID,
        // SETTING_ELECTRIC_TAIL_VOICE_SWITCH_ORDER_SET — the BYD voice assistant's spoiler
        // command (autovoice ElectricTailApiImpl, #383). Only 1 (up) and 2 (down) pass, see
        // [RESTRICTED_VALUES]. Carve-out approved by the owner 2026-11-14, unvalidated.
        WriteConstants.SPOILER_DEV to WriteConstants.SPOILER_CMD_FID,
        // SETTING_ELECTRIC_TAIL_AUTOMATIC_MODE_SET — the voice assistant's "automatic mode on"
        // (SetElectricTailAutomaticModeSwitch(1), #383). The number is the one the catalogs of
        // four Song L owners give for that name; the settings service's own table (dicarserver
        // Setting.java) says 0x4C110046 for it, and that fid stays banned. Only 1 passes.
        // Carve-out approved by the owner 2026-11-14, unvalidated.
        WriteConstants.SPOILER_DEV to WriteConstants.SPOILER_AUTO_SET_FID,
        // SET_FRONT_WINDSCREEN_WIPER_OVERHAUL_STATE_SET — front wiper service position (chat
        // case 266, Seagull catalog). Only 1 (service) and 2 (park) pass, see
        // [RESTRICTED_VALUES]; the state and support fids stay banned. Carve-out approved by
        // the owner 2026-12-04, unvalidated on Leopard 3 (chat participant and Seagull catalog
        // validated the write).
        WriteConstants.WIPER_DEV to WriteConstants.WIPER_SERVICE_SET_FID,
    )

    /**
     * Carve-outs that open only some values of their fid: an entry on such a fid must be a
     * single value from the set, anything else is dropped at load like a banned dev. The drive
     * mode fid also takes 19 CUSTOM, 23 TRACTION and 255 EXIT, which stay closed.
     *
     * The drive-mode value set mirrors `DriveMode.entries` (1..8 terrain modes + 21 smart).
     */
    val RESTRICTED_VALUES: Map<Pair<Int, Int>, Set<Int>> = mapOf(
        (WriteConstants.DRIVE_MODE_DEV to WriteConstants.DRIVE_MODE_WRITE_FID) to
            setOf(1, 2, 3, 4, 5, 6, 7, 8, 21),
        (WriteConstants.HUD_DEV to WriteConstants.HUD_SWITCH_FID) to setOf(1, 2),
        (WriteConstants.BATTERY_PREHEAT_DEV to WriteConstants.BATTERY_PREHEAT_SET_FID) to setOf(1, 2),
        (WriteConstants.SPOILER_DEV to WriteConstants.SPOILER_CMD_FID) to setOf(1, 2),
        (WriteConstants.SPOILER_DEV to WriteConstants.SPOILER_AUTO_SET_FID) to setOf(1),
        (WriteConstants.WIPER_DEV to WriteConstants.WIPER_SERVICE_SET_FID) to setOf(1, 2),
        (WriteConstants.STEERING_HEAT_STATE_DEV to WriteConstants.STEERING_HEAT_LEVEL_FID) to
            setOf(1, 2, 3, 4, 5),
    )

    /** A (dev,fid) is banned unless explicitly carved out. */
    fun isBanned(device: Int, fid: Int): Boolean =
        device in FORBIDDEN_WRITE_DEVICES && (device to fid) !in BANNED_DEV_FID_EXCEPTIONS

    /** False when the (device, fid) sits on a [RESTRICTED_VALUES] fid with a value outside its set. */
    fun valuesAllowed(device: Int, fid: Int, valueMin: Int, valueMax: Int): Boolean {
        val allowed = RESTRICTED_VALUES[device to fid] ?: return true
        return valueMin == valueMax && valueMin in allowed
    }

    /** True when this entry may enter a write table at all. */
    fun admits(action: WriteAction): Boolean =
        action.address.let { address ->
            !isBanned(address.device, address.fid) &&
                valuesAllowed(address.device, address.fid, action.valueMin, action.valueMax)
        }
}
