package com.dika.voice.tts.online

/**
 * Sec-MS-GEC v2 token for Microsoft Edge's Read Aloud endpoint.
 *
 * Port of rany2/edge-tts `drm.py` (v7.3.x). Microsoft rotates this scheme from time to time; if
 * Edge TTS starts answering 403, this is the first place to check against the upstream module.
 * Pure computation, no Android deps, so the test pins the exact output for fixed timestamps.
 */
internal object EdgeTtsDrm {

    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    private const val WIN_EPOCH = 11644473600L
    private const val TICKS_PER_SECOND = 300L // token bucket: 5 minutes
    private const val MASK = 0xFFFFFFFFL

    private val SHA256_INITIAL = longArrayOf(
        0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
        0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L,
    )
    private val SHA256_STATE = longArrayOf(
        0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
        0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L,
    )
    private val SHA256_SCHEDULE = longArrayOf(
        0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL, 0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L,
        0xF9E70AB6L, 0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L, 0xD258B060L, 0x72766564L,
    )
    private val SHA256_ROUND_CONSTANTS = longArrayOf(
        0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L, 0x3956C25BL, 0x59F111F1L, 0x923F82A4L,
        0xAB1C5ED5L, 0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L, 0x72BE5D74L, 0x80DEB1FEL,
        0x9BDC06A7L, 0xC19BF174L, 0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL, 0x2DE92C6FL,
        0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL, 0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L,
        0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L, 0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL,
        0x53380D13L, 0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L, 0xA2BFE8A1L, 0xA81A664BL,
        0xC24B8B70L, 0xC76C51A3L, 0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L, 0x19A4C116L,
        0x1E376C08L, 0x2748774CL, 0x34B0BCB5L, 0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
        0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L, 0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L,
        0xC67178F2L,
    )
    private const val SHA256_ADJUSTMENT = 0xC9DC06A7L
    private val SHA256_BLOCK_CONSTANTS = SHA256_ROUND_CONSTANTS.copyOf().also { it[14] = SHA256_ADJUSTMENT }
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80L
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0L

    private val CS64_COEFFICIENTS = arrayOf(
        longArrayOf(0xE82E91B1L, 0xB32700D0L), longArrayOf(0x44DE24C6L, 0x88DFF51DL),
        longArrayOf(0x3BEB65BCL, 0x29514038L), longArrayOf(0xC89C5933L, 0xB328CBDFL),
        longArrayOf(0x8D1EC211L, 0xD405B4D5L), longArrayOf(0x314EF5D5L, 0x26E55F3CL),
        longArrayOf(0xE92491B1L, 0x607801C6L), longArrayOf(0xF0A5B9D5L, 0x82B2C1FBL),
        longArrayOf(0x06064CF3L, 0xFA51A3DAL), longArrayOf(0xDA79FA60L, 0x207CC464L),
        longArrayOf(0xBED20560L, 0x3C3C74F3L), longArrayOf(0x89F9C9F8L, 0xD2D14B61L),
        longArrayOf(0x35FA38C6L, 0xBB04A2C1L), longArrayOf(0xCB49E3C6L, 0xC5626167L),
    )
    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1AL
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000L

    /** v2 token `"<16 hex>-<64 hex>"` for the 5-minute window containing [unixSeconds]. */
    fun generateSecMsGec(unixSeconds: Long): String {
        val tickBucket = (unixSeconds + WIN_EPOCH) / TICKS_PER_SECOND * TICKS_PER_SECOND
        val ticks = tickBucket * 10_000_000L
        val data = "$ticks$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val digest = sha256Digest(data)
        val (a, b) = cs64Digest(data, digest)
        return "${u32LeHex(a)}${u32LeHex(b)}-${digestHex(digest)}"
    }

    private fun u32LeHex(v: Long): String = buildString(8) {
        for (i in 0 until 4) append("%02X".format((v ushr (8 * i)) and 0xFF))
    }

    private fun digestHex(digest: ByteArray): String =
        digest.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    private fun rol16(value: Long): Long {
        val v = value and MASK
        return ((v shl 16) or (v ushr 16)) and MASK
    }

    private fun wordsLe4Even(data: ByteArray): LongArray {
        val paddedLen = (data.size + 3) / 4 * 4
        if (paddedLen == 0) return LongArray(0)
        val words = ArrayList<Long>(paddedLen / 4 + 1)
        var i = 0
        while (i < paddedLen) {
            var w = 0L
            for (b in 0 until 4) {
                val idx = i + b
                w = w or ((if (idx < data.size) data[idx].toLong() and 0xFF else 0L) shl (8 * b))
            }
            words.add(w)
            i += 4
        }
        if (words.size % 2 == 1) words.add(0L)
        return words.toLongArray()
    }

    private fun sigma0(v: Long): Long =
        ((v ushr 7) xor (v shl 25) xor (v ushr 18) xor (v shl 14) xor (v ushr 3)) and MASK

    private fun sigma1(v: Long): Long =
        ((v ushr 17) xor (v shl 15) xor (v ushr 19) xor (v shl 13) xor (v ushr 10)) and MASK

    private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int = 0): LongArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
        val aligned = minOf(64, ((firstRound + 7) / 8) * 8)

        var index = firstRound
        while (index < aligned) {
            val rotE = e * 0x100000001L
            val rotA = a * 0x100000001L
            val t1 = h +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (g xor (e and (f xor g))) +
                constants[index] + words[index]
            val t2 = ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((a and b) or (c and (a or b)))
            val newA = (t1 + t2) and MASK
            val newE = (d + t1) and MASK
            h = g
            g = f
            f = e
            e = newE
            d = c
            c = b
            b = a
            a = newA
            index++
        }
        while (index < 64) {
            var rotE = e * 0x100000001L
            var rotA = a * 0x100000001L
            var t1 = h +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (g xor (e and (f xor g))) +
                constants[index] + words[index]
            d = (d + t1) and MASK
            h = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((a and b) or (c and (a or b)))) and MASK

            rotE = d * 0x100000001L
            rotA = h * 0x100000001L
            t1 = g +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (f xor (d and (e xor f))) +
                constants[index + 1] + words[index + 1]
            c = (c + t1) and MASK
            g = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((h and a) or (b and (h or a)))) and MASK

            rotE = c * 0x100000001L
            rotA = g * 0x100000001L
            t1 = f +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (e xor (c and (d xor e))) +
                constants[index + 2] + words[index + 2]
            b = (b + t1) and MASK
            f = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((g and h) or (a and (g or h)))) and MASK

            rotE = b * 0x100000001L
            rotA = f * 0x100000001L
            t1 = e +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (d xor (b and (c xor d))) +
                constants[index + 3] + words[index + 3]
            a = (a + t1) and MASK
            e = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((f and g) or (h and (f or g)))) and MASK

            rotE = a * 0x100000001L
            rotA = e * 0x100000001L
            t1 = d +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (c xor (a and (b xor c))) +
                constants[index + 4] + words[index + 4]
            h = (h + t1) and MASK
            d = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((e and f) or (g and (e or f)))) and MASK

            rotE = h * 0x100000001L
            rotA = d * 0x100000001L
            t1 = c +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (b xor (h and (a xor b))) +
                constants[index + 5] + words[index + 5]
            g = (g + t1) and MASK
            c = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((d and e) or (f and (d or e)))) and MASK

            rotE = g * 0x100000001L
            rotA = c * 0x100000001L
            t1 = b +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (a xor (g and (h xor a))) +
                constants[index + 6] + words[index + 6]
            f = (f + t1) and MASK
            b = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((c and d) or (e and (c or d)))) and MASK

            rotE = f * 0x100000001L
            rotA = b * 0x100000001L
            t1 = a +
                ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (h xor (f and (g xor h))) +
                constants[index + 7] + words[index + 7]
            e = (e + t1) and MASK
            a = (t1 + ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((b and c) or (d and (b or c)))) and MASK

            index += 8
        }
        return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun expandSha256Schedule(words: MutableList<Long>, firstWord: Int = 16) {
        for (index in firstWord until 64) {
            val x = words[index - 2]
            val y = words[index - 15]
            val s1 = (x ushr 17) xor (x shl 15) xor (x ushr 19) xor (x shl 13) xor (x ushr 10)
            val s0 = (y ushr 7) xor (y shl 25) xor (y ushr 18) xor (y shl 14) xor (y ushr 3)
            words.add((s1 + words[index - 7] + s0 + words[index - 16]) and MASK)
        }
    }

    private fun sha256Init(data: ByteArray): LongArray {
        val words = MutableList(16) { 0L }
        words[14] = beInt(data, 0, 3)
        words[15] = beInt(data, 3, 4)
        for (index in 16..29) {
            var value = SHA256_SCHEDULE[index - 16]
            if (index - 2 >= 14) {
                val s = sigma1(words[index - 2])
                value += if (index == 16) s xor SHA256_SIGMA1_ADJUSTMENT else s
            }
            if (index - 7 >= 14) value += words[index - 7]
            if (index - 15 >= 14) {
                val s = sigma0(words[index - 15])
                value += if (index == 29) s xor SHA256_SIGMA0_ADJUSTMENT else s
            }
            words.add(value and MASK)
        }
        words.add(
            (sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
                SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14]) and MASK,
        )
        expandSha256Schedule(words, 31)
        val working = sha256Rounds(SHA256_STATE, words.toLongArray(), 14)
        return LongArray(8) { (SHA256_INITIAL[it] + working[it]) and MASK }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "token salt must contain at least seven bytes" }
        val length = 57 + data.size
        val padded = ArrayList<Byte>(length + 8)
        for (i in 7 until data.size) padded.add(data[i])
        padded.add(0x80.toByte())
        repeat(((55 - length) % 64 + 64) % 64) { padded.add(0) }
        val bitLen = length.toLong() * 8
        for (shift in 56 downTo 0 step 8) padded.add(((bitLen ushr shift) and 0xFF).toByte())
        val bytes = padded.toByteArray()

        var state = sha256Init(data)
        for (offset in bytes.indices step 64) {
            val words = MutableList(16) { i ->
                (beInt(bytes, offset + i * 4, 4))
            }
            expandSha256Schedule(words)
            val working = sha256Rounds(state, words.toLongArray())
            state = LongArray(8) { (state[it] + working[it]) and MASK }
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            for (b in 0 until 4) out[i * 4 + b] = ((state[i] ushr (24 - 8 * b)) and 0xFF).toByte()
        }
        return out
    }

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Long, Long> {
        // struct.unpack_from("<II", digest): little-endian words.
        val keyA = leInt(digest, 0) or 1L
        val keyB = leInt(digest, 4) or 1L
        val factors = longArrayOf((keyA * CS64_FACTOR) and MASK, (keyB * CS64_FACTOR) and MASK)
        val terms = ArrayList<Long>()
        val offsets = ArrayList<Long>()
        CS64_COEFFICIENTS.forEachIndexed { i, (coefficient, offset) ->
            terms.add((coefficient * factors[i % 2]) and MASK)
            offsets.add(offset)
        }
        val wordBytes = ByteArray(data.size + 1)
        System.arraycopy(data, 0, wordBytes, 1, data.size)
        val words = wordsLe4Even(wordBytes)
        for (i in words.indices) {
            val word = words[i]
            var term = word * (if (i % 2 == 0) keyA else keyB)
            var offset = rol16(word) * (if (i % 2 == 0) 0xEF0569FBL else 0xC31713DBL)
            if (i == 0) {
                term += CS64_ADJUSTMENT0 * factors[0]
                offset += CS64_ADJUSTMENT1
            }
            terms.add(term and MASK)
            offsets.add(offset and MASK)
        }
        var swapAcc = 0L
        var swapLast = 0L
        var state = 0L
        var acc = 0L
        var i = 0
        while (i < terms.size) {
            val x = terms[i]
            val y = terms[i + 1]
            var t = rol16((offsets[i] + x) and MASK)
            var q = (t * 0x76F50F34L) and MASK
            swapAcc += (rol16(q) * 0xC3EFEA97L + q) and MASK
            t = rol16((offsets[i + 1] + y) and MASK)
            q = (t * 0x1881CE3CL) and MASK
            swapLast = (rol16(q) * 0x35BD1EC9L + q) and MASK
            swapAcc = (swapAcc + swapLast) and MASK

            state = (state * keyA + x) and MASK
            state = (rol16(state) * 0xCF98B111L) and MASK
            state = (rol16(state) * 0x87085B9FL) and MASK
            state = (rol16(state) * 0x12CEB96DL) and MASK
            state = (rol16(state) * 0x257E1D83L) and MASK
            acc = (acc + state) and MASK
            t = (state * keyB + y) and MASK
            t = (rol16(t) * 0xA27416F5L) and MASK
            t = (rol16(t) * 0xD38396FFL) and MASK
            state = (rol16((rol16(t) * 0x7C932B89L) and MASK) * 0xBFA49F69L) and MASK
            acc = (acc + state) and MASK
            i += 2
        }
        return ((swapLast xor state) and MASK) to ((swapAcc xor acc) and MASK)
    }

    private fun beInt(bytes: ByteArray, offset: Int, count: Int): Long {
        var v = 0L
        for (i in 0 until count) v = (v shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return v
    }

    private fun leInt(bytes: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = v or ((bytes[offset + i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}
