package com.dika.car

/**
 * One autoservice read/write target on the car: the device module plus the fid number.
 *
 * The BYD SDK computes fid numbers per platform at class-init time, so the same logical
 * signal carries a different number on different head units. Everything downstream of
 * profile resolution talks in this pair and never in SDK constants.
 */
data class FidAddress(val device: Int, val fid: Int)

/**
 * The fully resolved way to read one field on this particular car.
 *
 * [transact] is the autoservice call kind (5 = getInt, 7 = getFloat) and [scale] the
 * INT_SCALED multiplier; both travel with the address because a firmware that moved the
 * address usually also changed the unit or the call kind. Keeping them together is what
 * lets [AddressTable] be self-describing — the previous table fell back to a static map
 * for the scale, so the address in force and the scale used to decode it could disagree.
 */
data class ReadTarget(
    val field: String,
    val address: FidAddress,
    val transact: Int,
    val scale: Double = 1.0,
)
