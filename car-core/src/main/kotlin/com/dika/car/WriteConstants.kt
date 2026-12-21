package com.dika.car

/**
 * Write-side device and fid constants the builtin write table is defined on.
 *
 * These are the Leopard 3 / DiLink 5 numbers the SDK was built against. They live in the
 * profile contract rather than in an app-side table because the builtin write entries and the
 * write-safety carve-outs are one fact: an entry targeting a forbidden device only becomes
 * legal through the exact (device, fid) pair listed in [WritePolicy].
 */
object WriteConstants {

    /** Drive mode: written and read back on the Setting device (dev=1023). */
    const val DRIVE_MODE_DEV = 1023
    const val DRIVE_MODE_WRITE_FID = 1276260400

    /**
     * SETTING_TARGET_DRIVING_MODE (tx=5): the mode the car is in, same 1..21 encoding as the
     * write; 10 = emergency flotation. The dev=1006 driveMode fid does not follow the terrain
     * modes (live Leopard 3 2026-09-27), so only this fid confirms a write.
     */
    const val DRIVE_MODE_TARGET_FID = 255852712

    /** HUD master switch (#292): written on the Setting device (dev=1023), 1 = on, 2 = off. */
    const val HUD_DEV = 1023
    const val HUD_SWITCH_FID = 1276174371

    /** SET_HUD_SWITCH_STATUS_FEEDBACK (tx=5): 1 = on, 2 = off, anything else invalid. */
    const val HUD_SWITCH_STATUS_FID = 951058460

    /** SET_HUD_CONFIG (tx=5): 1 = W-HUD, 2 = AR-HUD; a car without a HUD reads 65535. */
    const val HUD_CONFIG_FID = 951058453

    /** Battery warm-up (#311): written on the Charging device (dev=1009), 1 = on, 2 = off. */
    const val BATTERY_PREHEAT_DEV = 1009
    const val BATTERY_PREHEAT_SET_FID = 1324617774

    /** CHARGING_PREHEAT_STATUS (tx=5): 1 = heating, 2 = warm-up finished; 0 read while idle. */
    const val BATTERY_PREHEAT_STATUS_FID = 879755302

    /**
     * CHARGING_PREHEAT_PERMIT (tx=5): 0 = the car lets the warm-up start, anything else is
     * the stock «no preheating is required» refusal (1 on a warm battery).
     */
    const val BATTERY_PREHEAT_PERMIT_FID = 1151336468

    /** CHARGING_PREHEAT_FUNCTION_CONFIG (tx=5): 0 = the function is fitted. */
    const val BATTERY_PREHEAT_CONFIG_FID = 879755304

    /** CHARGING_GUN_CONNECT_STATE (tx=5): 2, 3 and 4 disable the stock toggle; 1 = no gun. */
    const val CHARGE_GUN_STATE_FID = 876609586

    /** CHARGING_CURRENT_BATTERY_HEATING_POWER (tx=5), raw; diagnostics only. */
    const val BATTERY_HEATING_POWER_FID = 584067131

    /** Electric spoiler (#383): commanded on the Setting device (dev=1023), 1 = up, 2 = down. */
    const val SPOILER_DEV = 1023
    const val SPOILER_CMD_FID = 1276182582

    /** Automatic mode on: 1. The voice assistant has no "off": a raise/lower command leaves the mode. */
    const val SPOILER_AUTO_SET_FID = 1276182596

    /** Spoiler config (tx=5): 2 = an electric spoiler is fitted. */
    const val SPOILER_CONFIG_FID = 1200619534

    /** Spoiler status (tx=5): 2/5 opening/opened, 3/6 closing/closed, 4 anti-pinch. */
    const val SPOILER_STATUS_FID = 1200619531

    /** Spoiler position (tx=5), 0..100; above 10 is raised for the standstill guard. */
    const val SPOILER_POSITION_FID = 1200619536

    /**
     * The car's own "not now" states (tx=5), read before the command as the BYD voice
     * assistant does: repair mode (1 = on), the spoiler's warning (1 speed too high,
     * 2 not initialised, 3 tailgate opening, 4 special mode) and motor protection (1 = on).
     */
    const val SPOILER_REPAIR_FID = 1200619598
    const val SPOILER_WARNING_FID = 1200619557
    const val SPOILER_THERMAL_FID = 1200619544

    /**
     * The spoiler's own mode (tx=5): 2 = automatic (the car raises it at speed), 1 = manual.
     * The voice assistant tells the driver to say "raise/lower" to leave the automatic mode,
     * so the command is expected to switch it to manual. The readback of "automatic mode on".
     */
    const val SPOILER_AUTO_MODE_FID = 1200619594

    /** ADAS_DNP_STATE on the ADAS device (dev=1038): 4, 6 and 8 = the navigation pilot drives. */
    const val SPOILER_PILOT_DEV = 1038
    const val SPOILER_PILOT_FID = 700448800

    /** Front wiper service position (chat case 266, Seagull catalog): dev=1023, 1 = service, 2 = parked. */
    const val WIPER_DEV = 1023

    /** SET_FRONT_WINDSCREEN_WIPER_OVERHAUL_STATE_SET (tx=6): 1 = service position, 2 = parked. */
    const val WIPER_SERVICE_SET_FID = 1330642972

    /** SET_FRONT_WINDSCREEN_WIPER_OVERHAUL_STATE (tx=5): 1 = service position, 2 = parked. */
    const val WIPER_SERVICE_STATE_FID = 1196425244

    /** SET_HAS_FRONT_WINDSCREEN_WIPER_OVERHAUL (tx=5): 2 = fitted. */
    const val WIPER_SERVICE_HAS_FID = -951058404

    /** Bodywork device (dev=1001) catalog-confirmed alternate door lock/unlock fid (#531). */
    const val BODYWORK_DEV = 1001
    const val DOORS_LOCK_ALT_FID = 383
    const val DOORS_LOCK_SYMBOL = "Bodywork.BODYWORK_FOUR_DOOR_SET"

    /**
     * READ-side state of the steering wheel heater (SET_STEERING_WHEEL_HEAT_STATE, tx=5),
     * the counterpart of the steering_heat_on/off writes: 2=on, 1=off, 0=function absent,
     * 65535=no CAN link. BYD reads it on the Setting device (dev=1023). Not validated on a
     * car with a heated wheel: Leopard 3 has none and reads 0.
     */
    const val STEERING_HEAT_STATE_DEV = 1023
    const val STEERING_HEAT_STATE_FID = 1116733454

    /** SET_AUTO_STEER_WHEEL_HEATING_CONFIG (tx=5): 1/4 = on/off only, 2/5 = 3 levels, 3/6 = 5 levels. */
    const val STEERING_HEAT_CONFIG_FID = 1116733496

    /** SET_AUTO_STEER_WHEEL_HEATING_GEAR (tx=5): current level readback 1..3 or 1..5. */
    const val STEERING_HEAT_GEAR_FID = 1116733465

    /** SET_AUTO_STEER_WHEEL_HEATING_GEAR_SET (tx=6): level write 1..5, dev=1023 carve-out (#408). */
    const val STEERING_HEAT_LEVEL_FID = 1276256274

    /**
     * "No request" on a window target-position fid. The fid holds its last value as a live
     * request, so BYD's own apps write the percent, wait 300 ms and write 255 to the same
     * fid (autovoice CarWindowApiImpl.setLeftFrontWindowPercent → setLeftFrontWindowPercentInvalid,
     * BydMyCar carlib vz). Never a user target: the percent entries stop at 100.
     */
    const val PERCENT_RESET_VALUE = 255
}
