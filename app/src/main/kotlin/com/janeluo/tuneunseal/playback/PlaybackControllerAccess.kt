package com.janeluo.tuneunseal.playback

/**
 * Access gate for [PlaybackService.onGetSession]. The service is exported so
 * system media controllers (SystemUI notification/lock-screen controls,
 * Bluetooth media buttons, framework `android`) can connect; arbitrary
 * third-party apps are rejected unless Media3 marks them trusted or they are
 * our own package. Documented in `docs/parity-differences.md`.
 */
internal object PlaybackControllerAccess {
    private val SYSTEM_CONTROLLERS = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
    )

    fun isAllowed(callerPackage: String?, trusted: Boolean, ownPackage: String): Boolean =
        trusted || callerPackage == ownPackage || callerPackage in SYSTEM_CONTROLLERS
}
