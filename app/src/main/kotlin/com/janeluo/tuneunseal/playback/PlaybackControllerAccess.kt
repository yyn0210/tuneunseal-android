package com.janeluo.tuneunseal.playback

/**
 * Access gate for [PlaybackService.onGetSession]. The service is exported so
 * system media controllers (SystemUI notification/lock-screen controls,
 * Bluetooth media buttons, framework `android`) can connect; arbitrary
 * third-party apps are rejected.
 *
 * Security: neither the client-reported `ControllerInfo.packageName` (Media3
 * builds it from the client's `ConnectionRequest` Bundle) nor
 * `ControllerInfo.isTrusted` is an authorization input:
 * - `packageName` is attacker controlled;
 * - Media3 1.8.0 computes `isTrusted` through
 *   `MediaSessionManager.isTrustedForMediaControl`, whose
 *   `isEnabledNotificationListener` branch compares the *client-reported*
 *   package name against `Settings.Secure.enabled_notification_listeners`
 *   without checking the caller uid. A third-party app that is (or claims to
 *   be) an enabled notification listener package could therefore obtain
 *   `isTrusted == true` while running under its own non-system uid.
 *
 * The gate relies only on the kernel-supplied caller uid
 * ([androidx.media3.session.MediaSession.ControllerInfo.getUid], sourced from
 * `Binder.getCallingUid()`):
 * - callers running under this app's own uid are allowed;
 * - otherwise [android.content.pm.PackageManager.getPackagesForUid] must
 *   authoritatively attribute this app's package (shared-uid process) or a
 *   known system media-controller package (`android`, `com.android.systemui`,
 *   `com.android.bluetooth`) to the caller uid.
 * Any PackageManager lookup failure (exception, null/empty package list,
 * invalid uid) fails closed. Documented in `docs/parity-differences.md`.
 */
internal object PlaybackControllerAccess {
    private val SYSTEM_CONTROLLERS = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
    )

    /**
     * [trusted] is accepted for source compatibility with the Media3 callback
     * site and for explicit regression tests, but it is deliberately ignored:
     * it is not a kernel-trusted signal (see the class KDoc). Only the caller
     * uid and the authoritative PackageManager package list can allow access.
     */
    @Suppress("UNUSED_PARAMETER")
    fun isAllowed(
        callerUid: Int,
        trusted: Boolean,
        ownUid: Int,
        packagesForUid: (Int) -> Array<String>?,
        ownPackage: String,
    ): Boolean {
        if (callerUid == ownUid) return true
        val packages = try {
            packagesForUid(callerUid)?.toSet().orEmpty()
        } catch (_: Exception) {
            return false
        }
        if (packages.isEmpty()) return false
        return ownPackage in packages || packages.any { it in SYSTEM_CONTROLLERS }
    }
}
