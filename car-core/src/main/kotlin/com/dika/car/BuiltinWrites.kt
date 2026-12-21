package com.dika.car

import org.json.JSONObject

/**
 * The builtin write table, resolved once into a [WriteTable].
 *
 * The table is assembled from three layers, lowest priority first:
 *  1. `competitor-actions.json` (the crowd-sourced action map, parsed by [loadProduction]);
 *  2. [CANDIDATE_UNVALIDATED], native entries staged for an in-vehicle snap;
 *  3. [LIVE_VALIDATED], entries confirmed on a real car — these win on a name collision.
 *
 * Admission is the same [WritePolicy] every other path uses, so a banned device or an
 * out-of-range value is dropped here exactly as it would be from an override block.
 */
@Suppress("TooGenericExceptionCaught") // a malformed crowd entry must not fail the whole table
object BuiltinWrites {

    /**
     * The percent window actions whose fid takes [WriteConstants.PERCENT_RESET_VALUE].
     * Not in the action map: [WriteTable.find] never returns a reset entry, so no command,
     * automation or agent tool can send 255.
     */
    private val PERCENT_RESET_ACTIONS = setOf(
        "window_driver_pos", "window_passenger_pos", "window_rear_left_pos", "window_rear_right_pos",
    )

    /**
     * The reset write of a percent window [action] (same dev and fid, value 255 only), or
     * null for every other entry.
     */
    fun percentResetFor(action: WriteAction): WriteAction? {
        if (action.actionName.lowercase() !in PERCENT_RESET_ACTIONS) return null
        return action.copy(
            actionName = "${action.actionName}_reset",
            valueMin = WriteConstants.PERCENT_RESET_VALUE,
            valueMax = WriteConstants.PERCENT_RESET_VALUE,
            validated = false,
            source = "byd-stock CarWindowApiImpl",
        )
    }

    // 44 native write entries on Leopard 3 via HelperDaemon. 22 live-validated
    // 2026-05-28 (climate/windows/sunroof/sunshade/locks) + 8 live-validated
    // 2026-05-29 (interior/ambient light, DRL, rear-window-defrost = mirror heat) +
    // 8 live-validated 2026-06-29 (seat heat/vent switch+level, dev=1000) +
    // 2 live-validated 2026-06-29 (front trunk open/close, dev=1001) +
    // 3 live-validated 2026-06-29 (fridge mode/temp cool/temp heat, dev=1023 carve-out).
    // ac_cycle_outer corrected 2026-06-28 from live autoservice reads: external
    // circulation reads 0 (internal reads 1), so the prior value 2 is not a valid
    // enum and autoservice rejected the setInt (the "helper.write returned false"
    // the user hit).
    // fid 501219364 = climate POWER toggle: 0=off, 1=on. BOTH directions physically
    // validated in-car 2026-07-03 (shell uid write, user confirmed AC state change).
    // Old entries were wrong: ac_off val=1 actually turned AC ON (status=1, no effect
    // visible as "success"). fid 501219352 was tried earlier as a POWER toggle and
    // rejected on Leopard 3; it is in fact the AUTO MODE toggle (acCtrlMode,
    // FidMap read fid 1077936146): 0=enable auto, 1=disable (switch to manual).
    // Both directions physically validated in-car 2026-07-07 (status=1, user confirmed).
    val LIVE_VALIDATED: List<WriteAction> = listOf(
        // climate (dev=1000)
        WriteAction("ac_on", 1000, 501219364, null, 1, 1, "climate", true, "live-leopard3-2026-07-03"),
        WriteAction("ac_off", 1000, 501219364, null, 0, 0, "climate", true, "live-leopard3-2026-07-03"),
        // ac auto mode toggle — fid 501219352 (acCtrlMode write, READ via 1077936146).
        // INVERTED vs ac_on: 0=enable auto, 1=disable (switch to manual).
        // Both values physically validated in-car 2026-07-07.
        WriteAction("ac_auto_on", 1000, 501219352, null, 0, 0, "climate", true, "live-leopard3-2026-07-07"),
        WriteAction("ac_auto_off", 1000, 501219352, null, 1, 1, "climate", true, "live-leopard3-2026-07-07"),
        // Raw °C. Leopard 3 accepts 16..30 (2026-05-28). Seagull accepts 17..33
        // (2026-10-06, same SET fid). The window is the union: 16 stays so a
        // Leopard can still reach its minimum, 33 is the Seagull maximum.
        WriteAction("ac_temp_main", 1000, 501219368, null, 16, 33, "climate", true, "live-leopard3-2026-05-28"),
        WriteAction("ac_cycle_inner", 1000, 501219355, null, 1, 1, "climate", true, "live-leopard3-2026-05-28"),
        WriteAction("ac_cycle_outer", 1000, 501219355, null, 0, 0, "climate", true, "live-leopard3-2026-06-28"),

        // windows competitor short-form (front only)
        WriteAction("window_driver_open", 1001, 1125122104, null, 1, 1, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_driver_close", 1001, 1125122104, null, 2, 2, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_passenger_open", 1001, 1125122107, null, 1, 1, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_passenger_close", 1001, 1125122107, null, 2, 2, "windows", true, "live-leopard3-2026-05-28"),

        // windows Leopard 3 % path (preferred — all 4 doors, 0..100%)
        WriteAction("window_driver_pos", 1001, 1276219408, null, 0, 100, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_passenger_pos", 1001, 1276219424, null, 0, 100, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_rear_left_pos", 1001, 1276219416, null, 0, 100, "windows", true, "live-leopard3-2026-05-28"),
        WriteAction("window_rear_right_pos", 1001, 1276219432, null, 0, 100, "windows", true, "live-leopard3-2026-05-28"),

        // sunroof
        WriteAction("sunroof_open", 1001, 1125122056, null, 1, 1, "sunroof", true, "live-leopard3-2026-05-28"),
        WriteAction("sunroof_close", 1001, 1125122056, null, 2, 2, "sunroof", true, "live-leopard3-2026-05-28"),
        WriteAction("sunroof_tilt", 1001, 1125122056, null, 3, 3, "sunroof", true, "live-leopard3-2026-05-28"),
        WriteAction("sunroof_stop", 1001, 1125122056, null, 4, 4, "sunroof", true, "live-leopard3-2026-05-28"),
        WriteAction("sunroof_updip", 1001, 1125122056, null, 5, 5, "sunroof", true, "live-leopard3-2026-05-28"),
        WriteAction("sunroof_comfort", 1001, 1125122056, null, 6, 6, "sunroof", true, "live-leopard3-2026-05-28"),

        // sunshade
        WriteAction("sunshade_open", 1001, 1125122060, null, 1, 1, "sunshade", true, "live-leopard3-2026-05-28"),
        WriteAction("sunshade_close", 1001, 1125122060, null, 2, 2, "sunshade", true, "live-leopard3-2026-05-28"),

        // locks — no readback: 1081081864 is the lock state-of-truth on dev=1032
        // (banned dev, see FidMap lockFL), not on dev=1001 where the write lands.
        // Reading it back on dev=1001 returned a stale/other value, producing a
        // false ReadbackMismatch even though the write physically actuates the
        // lock (field report 2026-06-25). Lock state stays visible via lockFL.
        WriteAction("doors_unlock", 1001, 1276141590, null, 1, 1, "locks", true, "live-leopard3-2026-05-28"),
        WriteAction("doors_lock", 1001, 1276141590, null, 2, 2, "locks", true, "live-leopard3-2026-05-28"),

        // interior/cabin light — SET_INSIDE_LIGHT_STATE_SET (1=off, 2=on), dev=1023 carve-out
        WriteAction("interior_light_on", 1023, 1330643002, null, 2, 2, "lights", true, "live-leopard3-2026-05-29"),
        WriteAction("interior_light_off", 1023, 1330643002, null, 1, 1, "lights", true, "live-leopard3-2026-05-29"),
        // ambient (IAL) via brightness — raw is +1 shifted: raw 1=off(lvl0), 2..5=lvl1..4, dev=1023 carve-out
        WriteAction("ambient_light_on", 1023, 1069547536, null, 5, 5, "lights", true, "live-leopard3-2026-05-29"),
        WriteAction("ambient_light_off", 1023, 1069547536, null, 1, 1, "lights", true, "live-leopard3-2026-05-29"),
        // DRL (daytime running lights) — 1=on, 2=off (0 invalid), dev=1004 carve-out
        WriteAction("drl_on", 1004, 1125122118, null, 1, 1, "lights", true, "live-leopard3-2026-05-29"),
        WriteAction("drl_off", 1004, 1125122118, null, 2, 2, "lights", true, "live-leopard3-2026-05-29"),
        // hazard lights — 0=off, 1=hazard (2/3 = turn signals, deliberately not exposed),
        // dev=1004 carve-out. No readback: the read fid 950009900 is a different mask
        // (6 while hazard is on), and reading 871366669 itself returns -10011 (write-only).
        WriteAction("hazard_on", 1004, 871366669, null, 1, 1, "lights", true, "live-leopard3-2026-07-31"),
        WriteAction("hazard_off", 1004, 871366669, null, 0, 0, "lights", true, "live-leopard3-2026-07-31"),
        // mirror heat = rear-window defrost (single button on Leopard 3) — 1=on, 0=off, dev=1000
        WriteAction("defrost_rear_on", 1000, 501219357, null, 1, 1, "climate", true, "live-leopard3-2026-05-29"),
        WriteAction("defrost_rear_off", 1000, 501219357, null, 0, 0, "climate", true, "live-leopard3-2026-05-29"),
        // seat heat/vent — dev=1000 switch (1=on / 2=off) + level (1..5), validated 2026-06-29,
        // off code corrected 2026-07-01. "On at level N" = two writes (switch=1 + level=N);
        // off = switch=2 (NOT 0 — switch=0 is a silent no-op: autoservice returns status=1 but
        // the seat stays on; 2 matches the read status enum 1=on/2=off). heat and vent on a
        // seat are mutually exclusive (climate module cancels the other).
        WriteAction("driver_seat_heat_switch", 1000, 1276248084, null, 0, 2, "seats", true, "live-leopard3-2026-07-01"),
        WriteAction("driver_seat_heat_level", 1000, 1276252180, null, 1, 5, "seats", true, "live-leopard3-2026-06-29"),
        WriteAction("passenger_seat_heat_switch", 1000, 1276248092, null, 0, 2, "seats", true, "live-leopard3-2026-07-01"),
        WriteAction("passenger_seat_heat_level", 1000, 1276252188, null, 1, 5, "seats", true, "live-leopard3-2026-06-29"),
        WriteAction("driver_seat_vent_switch", 1000, 1276248080, null, 0, 2, "seats", true, "live-leopard3-2026-07-01"),
        WriteAction("driver_seat_vent_level", 1000, 1276252176, null, 1, 5, "seats", true, "live-leopard3-2026-06-29"),
        WriteAction("passenger_seat_vent_switch", 1000, 1276248088, null, 0, 2, "seats", true, "live-leopard3-2026-07-01"),
        WriteAction("passenger_seat_vent_level", 1000, 1276252184, null, 1, 5, "seats", true, "live-leopard3-2026-06-29"),
        // front trunk (frunk) — dev=1001 SETTING_ELECTRIC_FORECABIN_SWITCH_SET, 1=open 3=close.
        // Powered external panel; open is speed-0 gated in ActionDispatcher.
        WriteAction("front_trunk_open", 1001, 1276182560, null, 1, 1, "trunk", true, "live-leopard3-2026-06-29"),
        WriteAction("front_trunk_close", 1001, 1276182560, null, 3, 3, "trunk", true, "live-leopard3-2026-06-29"),
        // fridge (com.byd.car.icebox) — dev=1023 carve-out. mode 1=cool/2=heat/3=off;
        // temp on one fid, mode-dependent raw: cool=°C+19 (-6..+6→13..25), heat=°C (35..50).
        WriteAction("fridge_mode", 1023, 850427920, null, 1, 3, "fridge", true, "live-leopard3-2026-06-29"),
        WriteAction("fridge_temp_cool", 1023, 850427928, null, 13, 25, "fridge", true, "live-leopard3-2026-06-29"),
        WriteAction("fridge_temp_heat", 1023, 850427928, null, 35, 50, "fridge", true, "live-leopard3-2026-06-29"),
        // drive mode — dev=1023 carve-out, one entry per value (1=normal 2=eco 3=sport 4=snow
        // 5=sand 6=mud 7=mountain 21=smart). Each read back on DRIVE_MODE_TARGET_FID within
        // 2 s, parked, 2026-09-27. DriveModeChannel checks the support flag, the flotation
        // state and reads the result back; 8=rock is in CANDIDATE_UNVALIDATED.
        WriteAction("drive_mode_normal", 1023, 1276260400, null, 1, 1, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_eco", 1023, 1276260400, null, 2, 2, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_sport", 1023, 1276260400, null, 3, 3, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_snow", 1023, 1276260400, null, 4, 4, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_sand", 1023, 1276260400, null, 5, 5, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_mud", 1023, 1276260400, null, 6, 6, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_mountain", 1023, 1276260400, null, 7, 7, "drive_mode", true, "live-leopard3-2026-09-27"),
        WriteAction("drive_mode_smart", 1023, 1276260400, null, 21, 21, "drive_mode", true, "live-leopard3-2026-09-27"),
    )

    /**
     * Candidate (unvalidated) native channels staged for an in-vehicle snap.
     * Holds the seat heat/vent dev=1001 fallback channel (competitor-v80 fids)
     * used by AdaptiveSeatChannel when the primary dev=1000 path returns a
     * permanent error on non-Leopard-3 models, plus the window CTRL channel used
     * by WindowChannelRouter on DiLink 3.0. The merge order in [loadProduction]
     * folds these in after competitor JSON; LIVE_VALIDATED wins on collision.
     */
    val CANDIDATE_UNVALIDATED: List<WriteAction> = listOf(
        // Seat heat/vent fallback channel — competitor dev=1001, single write.
        // value range 1..6: 1=off, 2=lvl1 ... 6=lvl5. Used by AdaptiveSeatChannel
        // when dev=1000 primary returns NOOP/PERMANENT (e.g. Song Plus / DiLink 3).
        // Not live-validated on those models yet — confirmed via competitor-v80.
        // Window CTRL channel (1=open, 2=close, 3=stop, 4=half, 5=vent) — the only
        // window family present in BOTH DiLink 3.0 and 5.0 catalogs (#79), used by
        // WindowChannelRouter. Unvalidated as a family: the front fids are
        // live-validated on Leopard 3 only for values 1/2 (see the short-form
        // open/close entries), the rear short-form fids are no-ops there. The
        // DiLink 3.0 field report will confirm the full 1..5 range.
        WriteAction("window_driver_ctrl", 1001, 1125122104, null, 1, 5, "windows", false, "dilink3-catalog-2026-07-30"),
        WriteAction("window_passenger_ctrl", 1001, 1125122107, null, 1, 5, "windows", false, "dilink3-catalog-2026-07-30"),
        WriteAction("window_rear_left_ctrl", 1001, 1125122112, null, 1, 5, "windows", false, "dilink3-catalog-2026-07-30"),
        WriteAction("window_rear_right_ctrl", 1001, 1125122115, null, 1, 5, "windows", false, "dilink3-catalog-2026-07-30"),
        // Rear open/close on the same CTRL fids (1=open, 2=close) — the twins of the
        // live-validated front short-form entries, used by the translator for the
        // "open"/"close" commands. Live-validated on Leopard 3 2026-09-10 (4/4 cycles;
        // the very first write after a long idle was accepted but moved nothing).
        WriteAction("window_rear_left_open", 1001, 1125122112, null, 1, 1, "windows", true, "live-leopard3-2026-09-10"),
        WriteAction("window_rear_left_close", 1001, 1125122112, null, 2, 2, "windows", true, "live-leopard3-2026-09-10"),
        WriteAction("window_rear_right_open", 1001, 1125122115, null, 1, 1, "windows", true, "live-leopard3-2026-09-10"),
        WriteAction("window_rear_right_close", 1001, 1125122115, null, 2, 2, "windows", true, "live-leopard3-2026-09-10"),
        // Fan speed (AC_WIND_LEVEL_SET, dev=1000, 1..7). The competitor JSON entry
        // is value-less (valueMin=valueMax=0), which blocks a ranged write — this
        // entry restores the 1..7 range. No readbackFid: AC_WIND_LEVEL sits on a
        // different fid per model (1077936156 on Leopard 3 / DiLink 4, 330301468 on
        // Song Plus), so a hardcoded readback would report a healthy write as
        // unsupported off Leopard 3. Not live-validated yet (#201).
        WriteAction("ac_wind_level", 1000, 501219340, null, 1, 7, "climate", false, "competitor-actions ac_wind_level; #201"),
        // Blow direction (AC_WIND_MODE_SET, dev=1000): 1=face, 2=face+feet, 3=feet,
        // 4=feet+windshield, 5=windshield. 6/7 exist on some models and stay out.
        // Same value-less competitor entry problem and same per-model readback fid
        // divergence as ac_wind_level above, so no readbackFid here either (#201).
        WriteAction("ac_wind_mode", 1000, 501219336, null, 1, 5, "climate", false, "competitor-actions ac_wind_mode; AirConditioningService decompiled; #201"),
        // Steering wheel heat — SET_STEERING_WHEEL_HEAT_STATE_SET on the Setting device
        // (dev=1023 carve-out), 2=on, 1=off; the set accepts nothing else (levels live on
        // separate fids and stay out). Override the competitor's same-named dev=1000
        // entries; its wheel_heat_on/off (dev=1000) stay as the fallback channel of
        // SteeringHeatChannel. No readbackFid: the state fid lags the write on CAN, so
        // the channel reads it back itself after a delay.
        WriteAction("steering_heat_on", 1023, 944767029, null, 2, 2, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice"),
        WriteAction("steering_heat_off", 1023, 944767029, null, 1, 1, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice"),
        // Steering wheel heat level (#408) - dev=1023 carve-out, exact values 1..5, unvalidated.
        // No readbackFid: SteeringHeatChannel.setLevel checks config, ensures heat is on, waits
        // >= 300 ms, writes the clamped level and confirms via STEERING_HEAT_GEAR_FID.
        WriteAction("steering_heat_level_1", 1023, WriteConstants.STEERING_HEAT_LEVEL_FID, null, 1, 1, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice (#408)"),
        WriteAction("steering_heat_level_2", 1023, WriteConstants.STEERING_HEAT_LEVEL_FID, null, 2, 2, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice (#408)"),
        WriteAction("steering_heat_level_3", 1023, WriteConstants.STEERING_HEAT_LEVEL_FID, null, 3, 3, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice (#408)"),
        WriteAction("steering_heat_level_4", 1023, WriteConstants.STEERING_HEAT_LEVEL_FID, null, 4, 4, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice (#408)"),
        WriteAction("steering_heat_level_5", 1023, WriteConstants.STEERING_HEAT_LEVEL_FID, null, 5, 5, "climate", false, "byd-sdk BYDAutoSettingDevice + autovoice (#408)"),
        // Drive mode rock (8) — BYD voice assistant value, not tried: the Leopard 3 support
        // flag reports it absent. Same dev=1023 carve-out as the validated modes.
        WriteAction("drive_mode_rock", 1023, 1276260400, null, 8, 8, "drive_mode", false, "byd-sdk autovoice DrivingPatternApiImpl"),
        // HUD master switch (#292) — dev=1023 carve-out, 1=on, 2=off. No readbackFid: the
        // status feedback follows the write on CAN with a delay, so HudSwitchChannel checks
        // that a HUD is fitted and reads the status back itself.
        WriteAction("hud_on", 1023, 1276174371, null, 1, 1, "hud", false, "byd-sdk carsetting HudSwitchModel + autovoice"),
        WriteAction("hud_off", 1023, 1276174371, null, 2, 2, "hud", false, "byd-sdk carsetting HudSwitchModel + autovoice"),
        // Spoiler up/down (#383) — dev=1023 carve-out, 1=up, 2=down. No readbackFid:
        // SpoilerChannel checks that an electric spoiler is fitted and reads the status back itself.
        WriteAction("spoiler_up", 1023, 1276182582, null, 1, 1, "body", false, "byd-sdk autovoice ElectricTailApiImpl (#383)"),
        WriteAction("spoiler_down", 1023, 1276182582, null, 2, 2, "body", false, "byd-sdk autovoice ElectricTailApiImpl (#383)"),
        WriteAction("spoiler_auto_on", 1023, 1276182596, null, 1, 1, "body", false, "byd-sdk autovoice ElectricTailApiImpl (#383)"),
        // Front wiper service position — dev=1023 carve-out, 1=service, 2=park. No readbackFid:
        // WiperServiceChannel checks support, gear/speed (for raise) and reads the state back itself.
        WriteAction("wiper_service_up", 1023, 1330642972, null, 1, 1, "body", false, "chat case 266 + Seagull catalog"),
        WriteAction("wiper_service_park", 1023, 1330642972, null, 2, 2, "body", false, "chat case 266 + Seagull catalog"),
        // Battery warm-up (#311) — dev=1009 carve-out, 1=on, 2=off, the stock toggle's write.
        // No readbackFid: BatteryPreheatChannel runs the stock checks (function fitted, no
        // charge gun, the car's permit) and reads the status back itself. Not tried on a car:
        // the car refuses the warm-up on a warm battery.
        WriteAction("battery_preheat_on", 1009, 1324617774, null, 1, 1, "energy", false, "byd-sdk carsetting ChargingPreheat"),
        WriteAction("battery_preheat_off", 1009, 1324617774, null, 2, 2, "energy", false, "byd-sdk carsetting ChargingPreheat"),
        // Rear logo light (#383) — dev=1004 carve-out, 1=on, 2=off. No readbackFid: like
        // hazard, the state follows the write on CAN within ~2 s. Live-validated on Leopard 3 2026-11-06.
        WriteAction("rear_logo_light_on", 1004, 1324621876, null, 1, 1, "lights", true, "live-leopard3-2026-11-06"),
        WriteAction("rear_logo_light_off", 1004, 1324621876, null, 2, 2, "lights", true, "live-leopard3-2026-11-06"),
        WriteAction("driver_seat_heat_fallback", 1001, 1125122068, null, 1, 6, "seats", false, "competitor-v80"),
        WriteAction("driver_seat_vent_fallback", 1001, 1125122064, null, 1, 6, "seats", false, "competitor-v80"),
        WriteAction("passenger_seat_heat_fallback", 1001, 1125122076, null, 1, 6, "seats", false, "competitor-v80"),
        WriteAction("passenger_seat_vent_fallback", 1001, 1125122072, null, 1, 6, "seats", false, "competitor-v80"),
        // Rear seat heat (#327) — SET_REAR_*_SEAT_HEATING_STATE_SET, 1=off, 2=lvl1, 3=lvl2.
        // No readbackFid: the state fid (dev=1023) differs per platform, so
        // RearSeatHeatChannel resolves it from the car's catalog and reads it back itself.
        WriteAction("rear_left_seat_heat", 1001, 1125122091, null, 1, 3, "seats", false, "byd-sdk setSeatHeatingState seat 3 (#327)"),
        WriteAction("rear_right_seat_heat", 1001, 1125122099, null, 1, 3, "seats", false, "byd-sdk setSeatHeatingState seat 4 (#327)"),
        // Sunshade half-open (3) and stop (4) on the live-validated open/close fid (#362).
        // BYDAutoBodyworkDevice.voiceCtlSunshadePanel accepts 1..4 with the same voice
        // constants as the sunroof fid, where 3/4 are live-validated. Stock voice sends only
        // 1/2 here, so not tried on a car.
        WriteAction("sunshade_half", 1001, 1125122060, null, 3, 3, "sunshade", false, "byd-sdk BYDAutoBodyworkDevice.voiceCtlSunshadePanel"),
        WriteAction("sunshade_stop", 1001, 1125122060, null, 4, 4, "sunshade", false, "byd-sdk BYDAutoBodyworkDevice.voiceCtlSunshadePanel"),
    )

    /**
     * Category inference from action name prefix.
     * Order matters — check most-specific prefixes first.
     */
    @Suppress("CyclomaticComplexMethod")
    private fun inferCategory(name: String): String = when {
        name.startsWith("ac_") || name.startsWith("set_driver_temp") ||
            name.startsWith("set_passenger_temp") || name.contains("defrost") -> "climate"
        name.startsWith("window_") || name.startsWith("windows_") ||
            name.startsWith("close_windows") || name.startsWith("open_windows") -> "windows"
        name.contains("lock") || name.startsWith("door") ||
            name.startsWith("unlock") -> "locks"
        name.startsWith("sunroof_") || name.startsWith("open_sunroof") ||
            name.startsWith("close_sunroof") || name.startsWith("tilt_sunroof") ||
            name.startsWith("comfort_sunroof") -> "sunroof"
        name.startsWith("sunshade_") || name.startsWith("open_sunshade") ||
            name.startsWith("close_sunshade") || name.startsWith("set_sunshade") -> "sunshade"
        name.startsWith("trunk_") || name.startsWith("open_trunk") ||
            name.startsWith("close_trunk") -> "trunk"
        name.startsWith("drl_") || name.contains("light") -> "lights"
        name.contains("seat") && (name.contains("heat") || name.contains("vent")) ||
            name.contains("massage") -> "seats"
        name.contains("mirror") -> "mirrors"
        name.contains("steering") || name.contains("wheel_heat") -> "climate"
        else -> "other"
    }

    /**
     * Parse `competitor-actions.json`, merge with [CANDIDATE_UNVALIDATED] and [LIVE_VALIDATED]
     * (live wins on a name collision), and drop entries the [WritePolicy] refuses.
     *
     * [assetReader] returns the raw JSON text of `competitor-actions.json`.
     * [warn] receives one human-readable line per skipped or dropped entry; the app passes a
     * `Log.w` so the diagnostic log keeps showing the same tag it always did.
     */
    fun loadProduction(warn: (String) -> Unit = {}, assetReader: () -> String): WriteTable {
        // Fail-fast: LIVE_VALIDATED must have no duplicate actionName (case-insensitive).
        val liveKeys = LIVE_VALIDATED.map { it.actionName.lowercase() }
        require(liveKeys.size == liveKeys.distinct().size) {
            val dupes = liveKeys.groupBy { it }.filter { it.value.size > 1 }.keys
            "LIVE_VALIDATED has duplicate actionName(s) (case-insensitive): $dupes"
        }

        val json = JSONObject(assetReader())
        // Key = lowercase actionName for collision detection; value preserves original casing.
        val merged = mutableMapOf<String, WriteAction>()

        // Parse competitor entries first (keyed by lowercase, entry stores original name)
        val keys = json.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            try {
                val obj = json.getJSONObject(name)
                val dev = obj.getInt("deviceType")
                val fid = obj.getInt("featureId")
                val hasValue = obj.has("value")
                val value = if (hasValue) obj.getInt("value") else 0
                val entry = WriteAction(
                    actionName = name,
                    address = FidAddress(dev, fid),
                    readback = null,
                    valueMin = value,
                    valueMax = value,
                    category = inferCategory(name),
                    validated = false,
                    source = "competitor-v80",
                )
                if (!WritePolicy.admits(entry)) {
                    warn("Dropping banned-dev action=$name dev=$dev fid=$fid value=$value")
                    continue
                }
                merged[name.lowercase()] = entry
            } catch (e: Exception) {
                warn("skip malformed competitor entry $name: ${e.message}")
            }
        }

        // Candidate (unvalidated) native entries merged after competitor.
        // Carve-out check still applies (only exempt dev=1023 light fids pass).
        for (entry in CANDIDATE_UNVALIDATED) {
            if (!WritePolicy.admits(entry)) {
                warn("Dropping banned-dev candidate=${entry.actionName} dev=${entry.dev}")
                continue
            }
            merged[entry.actionName.lowercase()] = entry
        }

        // LIVE_VALIDATED wins on collision (match by lowercase key, store original entry)
        for (entry in LIVE_VALIDATED) {
            if (!WritePolicy.admits(entry)) {
                warn("Dropping banned-dev live entry=${entry.actionName} dev=${entry.dev}")
                continue
            }
            merged[entry.actionName.lowercase()] = entry
        }

        return WriteTable.build(merged.values.toList())
    }
}
