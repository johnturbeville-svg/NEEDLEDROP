package com.needledrop.playback

import android.media.AudioManager

/** Decides what to do on audio focus changes and when the output disappears (Bluetooth off, headphones out). */
class PlaybackPolicy {
    enum class Action { Pause, Resume, Duck, Unduck, None }

    private var resumeOnGain = false
    private var ducked = false

    fun onFocusChange(change: Int): Action = when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> { resumeOnGain = false; Action.Pause }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { resumeOnGain = true; Action.Pause }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { ducked = true; Action.Duck }
        AudioManager.AUDIOFOCUS_GAIN -> when {
            ducked -> { ducked = false; Action.Unduck }
            resumeOnGain -> { resumeOnGain = false; Action.Resume }
            else -> Action.None
        }
        else -> Action.None
    }

    /** Never auto-resume afterwards: that would play out of the phone speaker. */
    fun onBecomingNoisy(): Action {
        resumeOnGain = false
        return Action.Pause
    }
}
