package com.janeluo.tuneunseal.playback

/**
 * Access gate for [PlaybackService.onGetSession]. The service is exported so
 * system media controllers (SystemUI notification/lock-screen controls,
 * Bluetooth media buttons, framework `android`) can connect; arbitrary
 * third-party apps are rejected.
 *
 * Security: the client-reported `ControllerInfo.packageName` is attacker
 * controlled (Media3 builds it from the client's `ConnectionRequest` Bundle),
 * so it is never used as an authorization input. The gate relies on the
 * kernel-supplied caller uid ([androidx.media3.session.MediaSession.ControllerInfo.getUid],
 * sourced from `Binder.getCallingUid()`):
 * - Media3-trusted controllers are allowed;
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

    fun isAllowed(
        callerUid: Int,
        trusted: Boolean,
        ownUid: Int,
        packagesForUid: (Int) -> Array<String>?,
        ownPackage: String,
    ): Boolean {
        if (trusted) return true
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
