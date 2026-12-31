package com.janeluo.tuneunseal.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/** SharedPreferences key recording that the one-time POST_NOTIFICATIONS prompt was shown. */
internal const val NOTIFICATION_PERMISSION_REQUESTED_KEY = "notification_permission_requested"

/**
 * Android 13 (API 33) introduced the runtime POST_NOTIFICATIONS permission.
 * The app asks at most once on the first user-initiated play attempt; a denial
 * never blocks playback and is never re-prompted automatically.
 */
internal fun shouldRequestNotificationPermission(
    apiLevel: Int,
    granted: Boolean,
    alreadyRequested: Boolean,
): Boolean = apiLevel >= 33 && !granted && !alreadyRequested

internal fun Context.hasNotificationPermission(): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/** Opens this app's system notification settings; returns false when no handler exists. */
internal fun openAppNotificationSettings(context: Context): Boolean {
    val packageUri = Uri.fromParts("package", context.packageName, null)
    val primary = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        context.startActivity(primary)
        true
    }.getOrElse {
        runCatching {
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }
}
