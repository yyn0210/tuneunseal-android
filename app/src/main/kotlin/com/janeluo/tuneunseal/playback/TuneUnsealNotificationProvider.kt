package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.content.Context
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.janeluo.tuneunseal.R

/**
 * Notification/lock-screen provider: the Media3 defaults (previous,
 * play/pause, next) plus an explicit localized Stop action. Stop routes to
 * [PlaybackController.stop] which stops playback and clears the position while
 * keeping the queue and current track (desktop parity).
 */
@OptIn(UnstableApi::class)
internal class TuneUnsealNotificationProvider(
    private val appContext: Context,
) : DefaultMediaNotificationProvider(
    appContext,
    NotificationIdProvider { DEFAULT_NOTIFICATION_ID },
    CHANNEL_ID,
    R.string.notification_channel_name,
) {
    init {
        setSmallIcon(R.drawable.ic_stat_tuneunseal)
    }

    override fun getMediaButtons(
        session: MediaSession,
        playerCommands: Player.Commands,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        showPauseButton: Boolean,
    ): ImmutableList<CommandButton> {
        val base = super.getMediaButtons(
            session,
            playerCommands,
            mediaButtonPreferences,
            showPauseButton,
        )
        if (!playerCommands.contains(Player.COMMAND_STOP)) return base
        if (base.any { it.playerCommand == Player.COMMAND_STOP }) return base
        val stop = CommandButton.Builder(CommandButton.ICON_STOP)
            .setPlayerCommand(Player.COMMAND_STOP)
            .setDisplayName(appContext.getString(R.string.notification_action_stop))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        return ImmutableList.Builder<CommandButton>()
            .addAll(base)
            .add(stop)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "tuneunseal_playback"
        const val DEFAULT_NOTIFICATION_ID = 1001
    }
}
