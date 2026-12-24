package com.dika.app.diagnostics

import android.content.Context
import android.provider.Settings
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Stable per-install unit code — the owner reads these six characters to the developer (or types
 * them into debug.cosvast.com) and every log this install uploaded becomes findable without a
 * USB stick. Gap ⑧ of the debug-page contract.
 *
 * Its own prefs file on purpose: helper spawn tokens, backups and app data each have different
 * lifetimes. The first code is derived from ANDROID_ID (per signing key + user + unit) so a data
 * clear or reinstall on the same unit yields the same code; an already stored valid code is never
 * changed.
 */
object DeviceCode {
    internal const val PREFS_NAME = "device_identity"
    private const val KEY = "code"
    /** No 0/O/1/I — these get read aloud over the phone. */
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val LENGTH = 6
    private const val SEED_SALT = "dika-unit-v1:"

    @Volatile private var cached: String? = null
    private val lock = Any()

    fun get(context: Context): String {
        cached?.let { return it }
        synchronized(lock) {
            cached?.let { return it }
            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            // Existing installs keep the code they already reported; never regenerate a valid one.
            // The lock also closes the race where two startup threads both saw "no code" and
            // uploaded under different codes in the same session.
            p.getString(KEY, null)?.takeIf(::isValid)?.let {
                cached = it
                return it
            }
            val code = stableSeed(context)?.let(::codeFromSeed) ?: randomCode()
            p.edit().putString(KEY, code).commit()
            cached = code
            return code
        }
    }

    /** ANDROID_ID survives app updates, data clears and reinstall on the same unit (same signing
     *  key + user), so a fresh install derives the same six-letter code instead of a new unit. */
    private fun stableSeed(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
    }.getOrNull()?.takeIf { it.isNotBlank() }

    internal fun codeFromSeed(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((SEED_SALT + seed).toByteArray(Charsets.UTF_8))
        return (0 until LENGTH)
            .map { i -> ALPHABET[(digest[i].toInt() and 0xFF) % ALPHABET.length] }
            .joinToString("")
    }

    internal fun randomCode(): String {
        val rnd = SecureRandom()
        return (1..LENGTH).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
    }

    fun isValid(code: String): Boolean =
        code.length == LENGTH && code.all { it in ALPHABET }
}
