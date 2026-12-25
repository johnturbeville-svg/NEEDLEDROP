package com.needledrop.domain

import kotlin.math.ceil

/**
 * DJ Mode's handback: near the end of the live song, with the other deck silent, count down and give the party
 * back (Auto). A touch on a fader, the crossfader or play cancels it for [REARM_MS]; in the song's last
 * [LAST_RESORT_SEC] with the other deck silent it always hands back.
 */
class SafetyNet {
    sealed interface Action {
        data object None : Action
        data class Countdown(val sec: Int) : Action
        data object Auto : Action
    }

    private var lastTouchMs: Long? = null

    fun touched(nowMs: Long) {
        lastTouchMs = nowMs
    }

    /** liveRemainingSec: null when there is no live deck or it is looping. */
    fun update(nowMs: Long, liveRemainingSec: Double?, otherAudible: Boolean): Action {
        val left = liveRemainingSec ?: return Action.None
        if (otherAudible) return Action.None
        if (left <= LAST_RESORT_SEC) return Action.Auto
        if (lastTouchMs?.let { nowMs - it < REARM_MS } == true) return Action.None
        if (left <= AUTO_AT_SEC) return Action.Auto
        if (left <= SHOW_AT_SEC) return Action.Countdown(ceil(left - AUTO_AT_SEC).toInt())
        return Action.None
    }

    companion object {
        const val SHOW_AT_SEC = 40.0
        const val AUTO_AT_SEC = 20.0
        const val LAST_RESORT_SEC = 10.0
        const val REARM_MS = 30_000L
    }
}
