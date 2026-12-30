package com.janeluo.tuneunseal

/**
 * Compile-time product and compliance switches for the Android application.
 *
 * M0 keeps every network/update capability disabled until the corresponding
 * milestone, signing pipeline and legal review are in place.
 */
object AppConfig {
    /** Package name agreed for the Android app (also [BuildConfig.APPLICATION_ID]). */
    const val APPLICATION_ID: String = "com.janeluo.tuneunseal"

    /**
     * Transition policy carried over from desktop v0.6.1: automatic update
     * installation stays disabled until the Android release signing pipeline
     * and key custody are verified (see SECURITY.md).
     */
    const val AUTO_INSTALL_ENABLED: Boolean = false

    /** Update checks stay opt-in and there is no built-in update endpoint in M0. */
    const val AUTO_CHECK_UPDATES_DEFAULT: Boolean = false
    const val DEFAULT_UPDATE_URL: String = ""

    /** Whether the M0 debug UI exposes the Chicory spike harness is false in release. */
    const val PLUGIN_RUNTIME_ENABLED_IN_RELEASE: Boolean = false
}
