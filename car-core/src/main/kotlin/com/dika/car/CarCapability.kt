package com.dika.car

/**
 * What this car's firmware actually lets the app do.
 *
 * This is the single place where "which car am I running on" is allowed to influence
 * behaviour: the profile resolver decides the set once, and every consumer asks
 * `profile.supports(Capability.X)` instead of branching on a model name. Adding a car
 * must never require a new `when (preset)` in core code — see the Konsist rule
 * `CarModelLiteralRule`, which bans model-name comparisons outside the resolver.
 */
enum class Capability {
    /** Side windows report and accept position on the fid channel. */
    WINDOW_FID_POSITION,

    /** Side windows are reachable only through the bodywork method channel (Song Pro DM-i). */
    WINDOW_METHOD_CHANNEL,

    /** Rear seat heating exists on at least one side of this car. */
    REAR_SEAT_HEAT,
    STEERING_HEAT,
    SPOILER,
    HUD,
    BATTERY_PREHEAT,
    WIPER_SERVICE,
    TPMS_IDS,
    DRIVE_MODE,
    ADAS_PUSH,

    /** Engine present: the hybrid fields mean something and must be polled. */
    HYBRID_POWERTRAIN,

    /** The theme day/night state can be read (only some branches expose it). */
    THEME_DAY_NIGHT_READ,
    ;
}
