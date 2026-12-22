package com.dika.app.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log

/**
 * All files access (`MANAGE_EXTERNAL_STORAGE`), the single shared-storage model on Android 11+.
 *
 * Android 10 (API 29) keeps legacy File access through `requestLegacyExternalStorage` in the
 * manifest and needs no grant; Android 11+ unlocks the same Download / energydata / USB File paths
 * only while this access is held. The helper daemon self-grants it; the Settings row opens the
 * system screen as the fallback.
 */
object AllFilesAccess {
    private const val TAG = "AllFilesAccess"

    fun isGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return Environment.isExternalStorageManager()
    }

    /** Opens the system All files access screen for this package; false when the firmware lacks it. */
    fun openSystemScreen(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "all files access screen missing: ${e.message}")
            } catch (e: SecurityException) {
                Log.w(TAG, "all files access screen denied: ${e.message}")
            }
        }
        return false
    }
}
