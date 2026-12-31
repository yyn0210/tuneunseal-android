package com.janeluo.tuneunseal.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackControllerAccessTest {

    private val own = "com.janeluo.tuneunseal"

    @Test
    fun own_package_and_trusted_controllers_are_allowed() {
        assertTrue(PlaybackControllerAccess.isAllowed(own, trusted = false, ownPackage = own))
        assertTrue(
            PlaybackControllerAccess.isAllowed(
                "com.example.trusted",
                trusted = true,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun system_media_controllers_are_allowed() {
        assertTrue(PlaybackControllerAccess.isAllowed("android", false, own))
        assertTrue(PlaybackControllerAccess.isAllowed("com.android.systemui", false, own))
        assertTrue(PlaybackControllerAccess.isAllowed("com.android.bluetooth", false, own))
    }

    @Test
    fun arbitrary_third_party_controllers_are_rejected() {
        assertFalse(PlaybackControllerAccess.isAllowed("com.example.other", false, own))
        assertFalse(PlaybackControllerAccess.isAllowed(null, false, own))
    }
}
