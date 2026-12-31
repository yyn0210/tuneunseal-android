package com.janeluo.tuneunseal.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackControllerAccessTest {

    private val ownPackage = "com.janeluo.tuneunseal"
    private val ownUid = 10_234

    @Test
    fun own_uid_and_trusted_controllers_are_allowed() {
        var lookups = 0
        val noLookup: (Int) -> Array<String>? = {
            lookups += 1
            null
        }
        assertTrue(
            PlaybackControllerAccess.isAllowed(
                callerUid = ownUid,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = noLookup,
                ownPackage = ownPackage,
            ),
        )
        assertEqualsInt(0, lookups)
        assertTrue(
            PlaybackControllerAccess.isAllowed(
                callerUid = 55_555,
                trusted = true,
                ownUid = ownUid,
                packagesForUid = noLookup,
                ownPackage = ownPackage,
            ),
        )
        assertEqualsInt(0, lookups)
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
            assertTrue(
                "uid $uid should be allowed",
                PlaybackControllerAccess.isAllowed(
                    callerUid = uid,
                    trusted = false,
                    ownUid = ownUid,
                    packagesForUid = packagesByUid,
                    ownPackage = ownPackage,
                ),
            )
        }
    }

    @Test
    fun spoofed_systemui_package_name_with_third_party_uid_is_rejected() {
        // Regression for the old gate that trusted ControllerInfo.packageName:
        // an attacker binding the exported service with
        // ConnectionRequest.packageName = "com.android.systemui" still runs
        // under its own non-system uid. PackageManager attributes only the
        // attacker package to that uid, so the gate must reject it.
        val attackerUid = 10_555
        val packagesByUid: (Int) -> Array<String>? = { uid ->
            if (uid == attackerUid) {
                arrayOf("com.example.attacker")
            } else {
                null
            }
        }
        assertFalse(
            PlaybackControllerAccess.isAllowed(
                callerUid = attackerUid,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = packagesByUid,
                ownPackage = ownPackage,
            ),
        )
        // No package-name path exists in the gate: uid + authoritative
        // PackageManager packages are the only non-trusted allow inputs.
    }

    @Test
    fun unknown_invalid_or_null_package_lookup_is_rejected() {
        val packagesByUid: (Int) -> Array<String>? = { null }
        assertFalse(
            PlaybackControllerAccess.isAllowed(
                callerUid = 10_777,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = packagesByUid,
                ownPackage = ownPackage,
            ),
        )
        assertFalse(
            PlaybackControllerAccess.isAllowed(
                callerUid = -1,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = packagesByUid,
                ownPackage = ownPackage,
            ),
        )
    }

    @Test
    fun package_manager_lookup_failure_fails_closed() {
        val throwingLookup: (Int) -> Array<String>? = {
            throw SecurityException("package manager unavailable")
        }
        assertFalse(
            PlaybackControllerAccess.isAllowed(
                callerUid = 10_555,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = throwingLookup,
                ownPackage = ownPackage,
            ),
        )
    }

    @Test
    fun shared_uid_process_owning_the_app_package_is_allowed() {
        assertTrue(
            PlaybackControllerAccess.isAllowed(
                callerUid = 10_999,
                trusted = false,
                ownUid = ownUid,
                packagesForUid = { uid ->
                    if (uid == 10_999) arrayOf(ownPackage, "com.example.shared") else null
                },
                ownPackage = ownPackage,
            ),
        )
    }

    private fun assertEqualsInt(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
