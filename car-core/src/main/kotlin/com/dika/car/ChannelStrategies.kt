package com.dika.car

/**
 * How the side windows are reached on this car.
 *
 * An address override cannot express this: on the Song Pro DM-i the percent and ctrl fids
 * are accepted and move nothing, so the pane has to be driven through
 * `BYDAutoBodyworkDevice.setBodyWindowCtrlState` addressed by AREA code instead. That is a
 * different mechanism, not a different number, so it is chosen as a strategy.
 *
 * [METHOD_AREA] stays opt-in on cars where the fid channel works but a blind OPEN detent
 * would overshoot a partial request (ATTO3), until the detent semantics are mapped.
 */
enum class WindowStrategy {
    /** Percent / ctrl fids carry position and command. The normal case. */
    FID_POSITION,

    /** Bodywork method calls addressed by AREA code; detents only, no position. */
    METHOD_AREA,

    /** No reachable side-window control at all; the UI must not offer it. */
    UNAVAILABLE,
}

/**
 * Which module's words are trusted for tyre pressures.
 *
 * On the Di150VCP the Tyre module (dev 1016) intermittently corrupts the high byte
 * (257 -> 1025/1537/2305) while the Instrument module (dev 1007) carries clean per-wheel
 * kPa (#513); on PSI/bar clusters Instrument reports display units instead of kPa (#539).
 * The resolver discovers this by probing, but a model that is already known pins it here
 * so a cold start does not have to guess.
 */
enum class TpmsSourceStrategy {
    /** Prefer the Tyre module, fall back to Instrument when words are corrupt. */
    TYRE_PREFERRED,

    /** Prefer Instrument; the Tyre module is known bad on this firmware. */
    INSTRUMENT_PREFERRED,

    /** No usable pressure source; pressures stay absent rather than wrong. */
    UNAVAILABLE,
}

/**
 * Which seat comfort hardware this car has. The rear and front channels are probed at runtime
 * for [AUTO]; a configuration block pins a trim when the runtime probe would guess wrong.
 */
enum class SeatHeatStrategy {
    /** Runtime detection from the car's own "has" fids (the default). */
    AUTO,

    /** Front seats only: the rear channels are reported absent without probing. */
    FRONT_ONLY,

    /** Front and rear, rear addressed per side. */
    FRONT_AND_REAR,

    /** No seat heating or ventilation on this car. */
    UNAVAILABLE,
}

/**
 * How hvCurrent is encoded on this firmware (#429).
 *
 * On some DiLink 5 builds the tx 7 float read answers the -1.0f sentinel while tx 5 carries a
 * live CAN-offset int and push packets carry the live intValue; the poll detects that shape at
 * runtime, and a known model/firmware block can pin it so push works before the first poll.
 */
enum class HvCurrentStrategy {
    /** tx 7 float (and a matching doubleValue on push). The normal case. */
    FLOAT,

    /** tx 5 CAN-offset int ((raw - 5000) / 10 A) on poll and push. */
    CAN_INT,
}

/**
 * The state code `setBodyWindowCtrlState(area, state)` accepts on this firmware.
 *
 * The two vendors' own apps disagree, and which one a given firmware honours can only be settled
 * on the car (Song Pro DM-i 2026-12-22: every WINDOW_* detent write answered rc=0 and moved
 * nothing while the car's `getWindowOpenPercent` read 255 and `getWindowState` read 65535). The
 * method channel is therefore parameterised here as data, so a configuration block can select the
 * other encoding for field testing without a model branch in the channel code.
 */
enum class WindowStateEncoding {
    /** The car's own WINDOW_* control detents (open full / close / half / breath) from the catalog dump. */
    DETENT,

    /** Plain BODYWORK_STATE_* open/closed (1 = open, 0 = closed) — the OEM reference implementations. */
    BINARY,
}

/**
 * The behaviour variants a car can select between, resolved once with the profile.
 *
 * Core code reads these fields to pick an implementation; it never inspects the model. The
 * rule this encodes is that a new car is described by data (a strategy id in an override
 * block) or not at all, and never by a new branch in a core file.
 */
data class ChannelStrategies(
    val windows: WindowStrategy = WindowStrategy.FID_POSITION,
    val windowEncoding: WindowStateEncoding = WindowStateEncoding.DETENT,
    val tpms: TpmsSourceStrategy = TpmsSourceStrategy.TYRE_PREFERRED,
    val seatHeat: SeatHeatStrategy = SeatHeatStrategy.AUTO,
    val hvCurrent: HvCurrentStrategy = HvCurrentStrategy.FLOAT,
)
