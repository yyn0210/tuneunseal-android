package com.janeluo.tuneunseal.playback

/**
 * Audio focus / audio becoming noisy state machine (pure, JVM-testable).
 *
 * Android audio focus [onFocusChange] callbacks and output-device events are
 * translated into a [Decision]; the service applies pause/duck/resume actions
 * and calls [onUserPlay]/[onUserPauseOrStop] so a transient loss only resumes
 * playback the user did not explicitly pause or restart in the meantime.
 */
class AudioFocusPolicy {
    var resumeOnFocusGain: Boolean = false
        private set
    var ducked: Boolean = false
        private set

    enum class Event { GAIN, LOSS, LOSS_TRANSIENT, CAN_DUCK, LOSS_TRANSIENT_CAN_DUCK, BECOMING_NOISY }

    data class Decision(
        val pause: Boolean = false,
        val resume: Boolean = false,
        val duck: Boolean = false,
        val restoreVolume: Boolean = false,
        val abandonFocus: Boolean = false,
        val interruption: PlaybackInterruption? = null,
    )

    fun onFocusChange(event: Event, playing: Boolean): Decision = when (event) {
        Event.GAIN -> {
            val resume = resumeOnFocusGain && !playing
            val restore = ducked
            resumeOnFocusGain = false
            ducked = false
            Decision(resume = resume, restoreVolume = restore)
        }

        Event.LOSS -> {
            val wasPlaying = playing || resumeOnFocusGain
            resumeOnFocusGain = false
            ducked = false
            Decision(
                pause = playing,
                restoreVolume = true,
                abandonFocus = true,
                interruption = if (wasPlaying) PlaybackInterruption.FOCUS_LOSS else null,
            )
        }

        Event.LOSS_TRANSIENT -> {
            if (playing) {
                resumeOnFocusGain = true
                Decision(pause = true, interruption = PlaybackInterruption.FOCUS_LOSS_TRANSIENT)
            } else {
                Decision()
            }
        }

        Event.LOSS_TRANSIENT_CAN_DUCK -> {
            if (playing || resumeOnFocusGain) {
                ducked = true
                Decision(duck = true)
            } else {
                Decision()
            }
        }

        Event.CAN_DUCK -> {
            if (playing) {
                ducked = true
                Decision(duck = true)
            } else {
                Decision()
            }
        }

        Event.BECOMING_NOISY -> {
            resumeOnFocusGain = false
            ducked = false
            Decision(
                pause = playing,
                restoreVolume = true,
                interruption = if (playing) PlaybackInterruption.HEADPHONE_DISCONNECTED else null,
            )
        }
    }

    fun onUserPlay() {
        resumeOnFocusGain = false
    }

    fun onUserPauseOrStop() {
        resumeOnFocusGain = false
    }

    fun reset() {
        resumeOnFocusGain = false
        ducked = false
    }
}
