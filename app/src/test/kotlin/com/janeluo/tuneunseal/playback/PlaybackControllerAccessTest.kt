package com.janeluo.tuneunseal.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackControllerAccessTest {

    private val ownPackage = "com.janeluo.tuneunseal"
    private val ownUid = 10_234

    @Test
    fun own_uid_is_allowed_regardless_of_trusted_flag_without_package_lookup() {
        var lookups = 0
        val noLookup: (Int) -> Array<String>? = {
            lookups += 1
            null
        }
        for (trusted in listOf(false, true)) {
            assertTrue(
                "own uid with trusted=$trusted",
                PlaybackControllerAccess.isAllowed(
                    callerUid = ownUid,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = noLookup,
                    ownPackage = ownPackage,
                ),
            )
        }
        assertEquals(0, lookups)
    }

    @Test
    fun trusted_flag_does_not_allow_third_party_uid_spoofing_notification_listener_package() {
        // Regression for B2: Media3 1.8.0 computes ControllerInfo.isTrusted via
        // MediaSessionManager.isTrustedForMediaControl, whose enabled
        // notification-listener branch compares only the client-reported
        // ConnectionRequest.packageName against enabled_notification_listeners.
        // A third-party app claiming such a package obtains trusted=true while
        // still running under its own non-system uid. The gate must ignore
        // trusted and reject based on the kernel uid + PackageManager packages.
        val attackerUid = 10_555
        val packagesByUid: (Int) -> Array<String>? = { uid ->
            if (uid == attackerUid) {
                arrayOf("com.example.attacker", "com.example.notification.listener")
            } else {
                null
            }
        }
        for (trusted in listOf(false, true)) {
            assertFalse(
                "third-party uid with trusted=$trusted must be rejected",
                PlaybackControllerAccess.isAllowed(
                    callerUid = attackerUid,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = packagesByUid,
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun system_media_controllers_are_allowed_by_authoritative_uid_packages() {
        val packagesByUid: (Int) -> Array<String>? = { uid ->
            when (uid) {
                1_000 -> arrayOf("android")
                10_002 -> arrayOf("com.android.systemui")
                1_002 -> arrayOf("com.android.bluetooth")
                else -> null
            }
        }
        for (uid in listOf(1_000, 10_002, 1_002)) {
            for (trusted in listOf(false, true)) {
                assertTrue(
                    "uid $uid with trusted=$trusted should be allowed",
                    PlaybackControllerAccess.isAllowed(
                        callerUid = uid,
                        trusted = trusted,
                        ownUid = ownUid,
                        packagesForUid = packagesByUid,
                        ownPackage = ownPackage,
                    ),
                )
            }
        }
    }

    @Test
    fun spoofed_systemui_package_name_with_third_party_uid_is_rejected() {
        // An attacker binding the exported service with
        // ConnectionRequest.packageName = "com.android.systemui" still runs
        // under its own non-system uid. PackageManager attributes only the
        // attacker package to that uid, so the gate must reject it even if
        // Media3 reports it as trusted.
        val attackerUid = 10_555
        val packagesByUid: (Int) -> Array<String>? = { uid ->
            if (uid == attackerUid) {
                arrayOf("com.example.attacker")
            } else {
                null
            }
        }
        for (trusted in listOf(false, true)) {
            assertFalse(
                PlaybackControllerAccess.isAllowed(
                    callerUid = attackerUid,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = packagesByUid,
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun unknown_invalid_or_null_package_lookup_is_rejected_even_when_trusted() {
        val packagesByUid: (Int) -> Array<String>? = { null }
        for (trusted in listOf(false, true)) {
            assertFalse(
                PlaybackControllerAccess.isAllowed(
                    callerUid = 10_777,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = packagesByUid,
                    ownPackage = ownPackage,
                ),
            )
            assertFalse(
                PlaybackControllerAccess.isAllowed(
                    callerUid = -1,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = packagesByUid,
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun package_manager_lookup_failure_fails_closed_even_when_trusted() {
        val throwingLookup: (Int) -> Array<String>? = {
            throw SecurityException("package manager unavailable")
        }
        for (trusted in listOf(false, true)) {
            assertFalse(
                PlaybackControllerAccess.isAllowed(
                    callerUid = 10_555,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = throwingLookup,
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun shared_uid_process_owning_the_app_package_is_allowed() {
        for (trusted in listOf(false, true)) {
            assertTrue(
                PlaybackControllerAccess.isAllowed(
                    callerUid = 10_999,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = { uid ->
                        if (uid == 10_999) arrayOf(ownPackage, "com.example.shared") else null
                    },
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun shared_uid_without_app_package_or_system_controller_is_rejected() {
        for (trusted in listOf(false, true)) {
            assertFalse(
                PlaybackControllerAccess.isAllowed(
                    callerUid = 10_999,
                    trusted = trusted,
                    ownUid = ownUid,
                    packagesForUid = { uid ->
                        if (uid == 10_999) arrayOf("com.example.shared") else null
                    },
                    ownPackage = ownPackage,
                ),
            )
        }
    }
}
