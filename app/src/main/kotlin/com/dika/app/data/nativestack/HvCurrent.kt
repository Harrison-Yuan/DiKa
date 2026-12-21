package com.dika.app.data.nativestack

import kotlin.math.abs

/**
 * #429: On some firmwares (Song Plus EV 2025), hvCurrent (dev 1009, fid 1145045016) answers the
 * float sentinel -1.0 on tx 7 while tx 5 carries a live CAN-offset int ((raw - 5000) / 10 A),
 * and push packets carry the live intValue alongside doubleValue 0.0.
 *
 * This object holds only the pure decoding maths. Which encoding is in force is part of the
 * car profile ([com.dika.car.HvCurrentStrategy]) and is published by the poll when it observes
 * the encoding, so the push path reads the same profile instead of a process-wide flag.
 */
object HvCurrent {

    private const val CAN_OFFSET = 5000
    private const val CAN_SCALE = 10f
    private const val MAX_ABS_AMPS = 1000f

    fun fromCanInt(raw: Int): Float? {
        if (raw == 0) return null
        val amps = (raw - CAN_OFFSET) / CAN_SCALE
        return amps.takeIf { abs(it) <= MAX_ABS_AMPS }
    }
}
