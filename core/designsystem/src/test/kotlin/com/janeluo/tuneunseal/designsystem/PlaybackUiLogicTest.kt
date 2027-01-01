package com.janeluo.tuneunseal.designsystem

import com.janeluo.tuneunseal.designsystem.model.NotificationPermissionUiState
import com.janeluo.tuneunseal.designsystem.model.formatSleepRemaining
import com.janeluo.tuneunseal.designsystem.model.notificationPermissionState
import com.janeluo.tuneunseal.designsystem.model.playbackProgressFraction
import com.janeluo.tuneunseal.designsystem.model.seekTargetMs
import com.janeluo.tuneunseal.designsystem.model.shouldShowMiniPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUiLogicTest {

    @Test
    fun notificationPermissionState_coversApi33Boundary() {
        assertEquals(
            NotificationPermissionUiState.NOT_REQUIRED,
            notificationPermissionState(apiLevel = 32, granted = false),
        )
        assertEquals(
            NotificationPermissionUiState.NOT_REQUIRED,
            notificationPermissionState(apiLevel = 33 - 1, granted = true),
        )
        assertEquals(
            NotificationPermissionUiState.NOT_GRANTED,
            notificationPermissionState(apiLevel = 33, granted = false),
        )
        assertEquals(
            NotificationPermissionUiState.GRANTED,
            notificationPermissionState(apiLevel = 34, granted = true),
        )
    }

    @Test
    fun shouldShowMiniPlayer_onlyWhenCurrentOrQueueExists() {
        assertFalse(shouldShowMiniPlayer(hasCurrent = false, queueSize = 0))
        assertTrue(shouldShowMiniPlayer(hasCurrent = true, queueSize = 0))
        assertTrue(shouldShowMiniPlayer(hasCurrent = false, queueSize = 1))
    }

    @Test
    fun playbackProgressFraction_handlesUnknownAndOutOfRange() {
        assertEquals(0f, playbackProgressFraction(5_000L, 0L), 0f)
        assertEquals(0f, playbackProgressFraction(5_000L, -1L), 0f)
        assertEquals(0f, playbackProgressFraction(0L, 10_000L), 0f)
        assertEquals(0.5f, playbackProgressFraction(5_000L, 10_000L), 1e-6f)
        assertEquals(1f, playbackProgressFraction(20_000L, 10_000L), 0f)
        assertEquals(0f, playbackProgressFraction(-100L, 10_000L), 0f)
    }

    @Test
    fun seekTargetMs_clampsAndRounds() {
        assertEquals(0L, seekTargetMs(0.5f, 0L))
        assertEquals(0L, seekTargetMs(-0.5f, 10_000L))
        assertEquals(10_000L, seekTargetMs(2f, 10_000L))
        assertEquals(5_000L, seekTargetMs(0.5f, 10_000L))
        assertEquals(3_333L, seekTargetMs(1f / 3f, 10_000L))
        assertEquals(6_667L, seekTargetMs(2f / 3f, 10_000L))
    }

    @Test
    fun formatSleepRemaining_roundsUpAndClampsAtZero() {
        assertEquals("15:00", formatSleepRemaining(15 * 60_000L))
        assertEquals("15:00", formatSleepRemaining(15 * 60_000L - 1L))
        assertEquals("14:59", formatSleepRemaining(14 * 60_000L + 59_000L))
        assertEquals("00:01", formatSleepRemaining(1L))
        assertEquals("00:00", formatSleepRemaining(0L))
        assertEquals("00:00", formatSleepRemaining(-5_000L))
        assertEquals("60:00", formatSleepRemaining(60 * 60_000L))
        assertEquals("99:59", formatSleepRemaining(99 * 60_000L + 59_000L))
    }
}
