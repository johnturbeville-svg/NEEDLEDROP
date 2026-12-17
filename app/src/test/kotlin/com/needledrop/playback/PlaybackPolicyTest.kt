package com.needledrop.playback

import android.media.AudioManager
import com.needledrop.playback.PlaybackPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackPolicyTest {
    private val p = PlaybackPolicy()

    @Test fun permanentLossPauses() = assertEquals(Action.Pause, p.onFocusChange(AudioManager.AUDIOFOCUS_LOSS))

    @Test fun permanentLossDoesNotResumeOnGain() {
        p.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(Action.None, p.onFocusChange(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test fun transientLossPausesThenResumes() {
        assertEquals(Action.Pause, p.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(Action.Resume, p.onFocusChange(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test fun duckThenUnduck() {
        assertEquals(Action.Duck, p.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals(Action.Unduck, p.onFocusChange(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test fun becomingNoisyPausesAndCancelsAutoResume() {
        p.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(Action.Pause, p.onBecomingNoisy())
        assertEquals(Action.None, p.onFocusChange(AudioManager.AUDIOFOCUS_GAIN))
    }
}
