package com.dika.app.diagnostics

import android.content.Context
import java.security.SecureRandom

/**
 * Stable per-install unit code — the owner reads these six characters to the developer (or types
 * them into debug.cosvast.com) and every log this install uploaded becomes findable without a
 * USB stick. Gap ⑧ of the debug-page contract.
 *
 * Its own prefs file on purpose: helper spawn tokens, backups and app data each have different
 * lifetimes, and a device identity must survive everything except clearing app data (where a
 * fresh code is honestly a fresh unit).
 */
object DeviceCode {
    internal const val PREFS_NAME = "device_identity"
    private const val KEY = "code"
    /** No 0/O/1/I — these get read aloud over the phone. */
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val LENGTH = 6

    fun get(context: Context): String {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        p.getString(KEY, null)?.let { return it }
        val rnd = SecureRandom()
        val code = (1..LENGTH).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
        p.edit().putString(KEY, code).commit()
        return code
    }

    fun isValid(code: String): Boolean =
        code.length == LENGTH && code.all { it in ALPHABET }
}
