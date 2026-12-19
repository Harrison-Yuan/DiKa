package com.dika.app.helper

import android.os.Parcel
import com.dika.app.data.vehicle.NativeAssistant

/**
 * The daemon side of the native-assistant takeover, i.e. what DiKa does to the stock BYD voice
 * assistant while its own wake word listens. Both helpers name packages from [NativeAssistant] only —
 * no caller input ever reaches a `pm` or an IActivityManager call here, the same rule
 * TX_SET_APP_HIDDEN follows for its whitelist.
 */

/** The daemon log tag: LogRecorder already captures it, so a takeover leaves field evidence. */
private const val TAG = "dika_helper"

/** The package argument goes through argv ("$1"), never through shell interpolation. */
private const val ENABLE_CMD = "pm enable \"\$1\""

/**
 * Shell-uid stand-in for `PackageManager.isInstalled`: `pm path` prints `package:<apk>` for an
 * installed package and stays empty for an absent one (stderr is dropped). The daemon runs as an
 * app_process with no Context, so this is the only install check it has.
 */
internal fun isPackagePresent(pkg: String): Boolean =
    shExec("pm path \"\$1\"", pkg).stdout.startsWith("package:")

/**
 * Shell-uid stand-in for the package's uid: `pm list packages -U` answers `package:<name> uid:<n>`.
 * Null when the package or the parse is missing. A [Process.SYSTEM_UID] package (android.uid.system)
 * shares the system's process group: force-stopping one on such a unit takes the requesting app down
 * with it — Song Pro DM-i, car log 2026-12-19: `Force stopping com.byd.autovoice appid=1000` from
 * this daemon, and DiKa's own process died exactly 2 s after each one, with no Java exception and no
 * tombstone line captured. `pm disable-user` (the hidden verb) never triggered it and stays allowed.
 */
internal fun packageUid(pkg: String): Int? =
    shExec("pm list packages -U \"\$1\"", pkg).stdout.lineSequence()
        .firstOrNull { it.startsWith("package:$pkg ") }
        ?.substringAfter("uid:", "")?.toIntOrNull()

/** True when [pkg] runs under the shared system uid (1000) and must never be force-stopped. */
internal fun isSystemSharedUid(pkg: String): Boolean =
    packageUid(pkg) == android.os.Process.SYSTEM_UID

/**
 * Whether a hide (`pm disable-user`) may run for a package with this uid profile.
 * False for a system-uid assistant: Song Pro DM-i, uploads of code 2YNVNG — the car's system
 * re-ENABLES com.byd.autovoice on its own (dump: ENABLED while the stored choice was disable),
 * and every re-apply of disable-user against the RUNNING package — its implicit stop hitting the
 * same uid-1000 protection as an explicit force-stop — killed DiKa ~3 s later (daemon log
 * TX_SET_APP_HIDDEN 02:11:29.304, `Process com.dika.app has died` 02:11:32.018). Hot-disabling
 * such an assistant is off-limits; the restore direction (pm enable) is never dangerous and stays
 * allowed, so a car left disabled by an earlier build is still brought back.
 */
internal fun hotDisableAllowed(hidden: Boolean, systemUid: Boolean): Boolean =
    !hidden || !systemUid

/**
 * Kills the running stock-assistant processes. `pm disable-user` (TX_SET_APP_HIDDEN) decides what
 * happens on the NEXT start, but the wake engine process that is already up keeps holding the
 * microphone and the steering-wheel route until it dies — killing it is the difference between a
 * change that lands at the next reboot and one the driver feels now.
 *
 * Gated on the launcher and the wake engine, the two packages that actually answer to the voice key;
 * TTS is output-only and the Android 10 UI package is usually absent, so both are best-effort.
 * An engine that is NOT INSTALLED gates nothing: on ATTO3 / DiLink 3.0 (car log 2026-12-19) the
 * family is just the launcher, the force-stop of the absent sibling threw, and the missing package
 * failed the whole takeover — which kept DiKa's own wake word silent on exactly the cars the
 * feature ships for. [installed] (production: [isPackagePresent]) decides which siblings exist;
 * the default assumes they all do, keeping every kill decision as strict as before.
 *
 * [stop] is the test seam for the reflective IActivityManager call. A package that is not installed
 * makes it throw, and one missing sibling must not abort the rest of the family.
 */
internal fun killAssistantFamily(
    userId: Int = 0,
    stop: (pkg: String, userId: Int) -> Unit = ::forceStopPackage,
    installed: (String) -> Boolean = { true },
    systemUid: (String) -> Boolean = { false },
): Boolean {
    // A system-uid assistant is off-limits: force-stopping it killed DiKa on the Song Pro DM-i
    // (see [isSystemSharedUid]). The disable-user from TX_SET_APP_HIDDEN already holds it down
    // from its next start; skipping only this kill is the difference between a hot takeover that
    // works and a hot takeover that works once and takes the car's UI — and our process — with it.
    val launcherOk = systemUid(NativeAssistant.AUTOVOICE) || stopQuietly(stop, NativeAssistant.AUTOVOICE, userId)
    val enginePresent = installed(NativeAssistant.AUTOVOICE_ENGINE)
    val engineOk = !enginePresent || systemUid(NativeAssistant.AUTOVOICE_ENGINE) ||
        stopQuietly(stop, NativeAssistant.AUTOVOICE_ENGINE, userId)
    if (!systemUid(NativeAssistant.AUTOVOICE_TTS)) stopQuietly(stop, NativeAssistant.AUTOVOICE_TTS, userId)
    if (!systemUid(NativeAssistant.VRASSISTANT)) stopQuietly(stop, NativeAssistant.VRASSISTANT, userId)
    android.util.Log.i(TAG, "assistant kill: launcher=$launcherOk engine=$engineOk " +
        "present=$enginePresent system_uid=${systemUid(NativeAssistant.AUTOVOICE)}")
    return launcherOk && engineOk
}

/**
 * Brings the stock assistant back: `pm enable` for the whole family. This is what the assistant guard
 * runs when the app dies, so a crashed or swiped-away DiKa never leaves the car without its voice.
 * No force-stop afterwards on purpose: an enabled package has to be free to start again on its own,
 * and killing it here would only make the next voice key press slower.
 *
 * [exec] is the test seam for `sh -c pm enable`. [installed] is the sibling check of
 * [killAssistantFamily]: `pm enable` on a package that does not exist fails with a non-zero
 * status, and that must not be reported as a failed restore.
 */
internal fun restoreAssistantFamily(
    exec: (script: String, pkg: String) -> Int = { script, pkg -> shExec(script, pkg).code },
    installed: (String) -> Boolean = { true },
): Boolean {
    val launcherOk = execQuietly(exec, NativeAssistant.AUTOVOICE)
    val enginePresent = installed(NativeAssistant.AUTOVOICE_ENGINE)
    val engineOk = !enginePresent || execQuietly(exec, NativeAssistant.AUTOVOICE_ENGINE)
    execQuietly(exec, NativeAssistant.AUTOVOICE_TTS)
    execQuietly(exec, NativeAssistant.VRASSISTANT)
    android.util.Log.i(TAG, "assistant restore: launcher=$launcherOk engine=$engineOk present=$enginePresent")
    return launcherOk && engineOk
}

private fun stopQuietly(stop: (pkg: String, userId: Int) -> Unit, pkg: String, userId: Int): Boolean =
    runCatching { stop(pkg, userId) }.isSuccess

private fun execQuietly(exec: (script: String, pkg: String) -> Int, pkg: String): Boolean =
    runCatching { exec(ENABLE_CMD, pkg) == 0 }.getOrDefault(false)

/**
 * The guard's client-death action, i.e. what "quitting DiKa gives the stock assistant back" means when
 * quitting was a crash. Runs on a binder death-callback thread, so nothing may escape it: a failed
 * restore is logged and dropped, and the caller has already disarmed the flag, so it never retries on
 * a later death.
 *
 * [restore] is the test seam for [restoreAssistantFamily].
 */
internal fun restoreGuardedAssistant(
    restore: () -> Boolean = { restoreAssistantFamily(installed = ::isPackagePresent) },
): Boolean {
    val ok = runCatching(restore).getOrDefault(false)
    android.util.Log.i(TAG, "assistant guard: client died, restored=$ok")
    return ok
}

/** The (status, 0) reply pair every verb of this file answers with, and "handled" for the dispatcher. */
internal fun replyAssistant(reply: Parcel?, ok: Boolean): Boolean {
    reply?.writeInt(if (ok) 0 else -1)
    reply?.writeInt(0)
    return true
}
