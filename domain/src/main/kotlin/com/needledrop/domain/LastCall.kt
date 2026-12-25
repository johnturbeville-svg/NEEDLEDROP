package com.needledrop.domain

import java.time.ZonedDateTime

/** Last call: at the end time the song playing finishes (if short enough) or fades, then the party ends. */
object LastCall {
    const val PLAY_OUT_MAX_SEC = 120.0
    const val FADE_SEC = 30.0
    val LENGTH_CHOICES_MIN = listOf(30, 60, 120, 180)

    /** Next occurrence of hour:minute after now (earlier than or equal to now -> tomorrow). */
    fun endAt(now: ZonedDateTime, hour: Int, minute: Int): ZonedDateTime {
        val today = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }
}

/** Decides what last call does on each tick. Not thread-safe: use from the player thread. */
class LastCallTimer {
    enum class Phase { OFF, ARMED, PLAYING_OUT, FADING }
    enum class Action { NONE, PLAY_OUT, FADE, END }

    var phase = Phase.OFF
        private set
    var endAtMs: Long? = null
        private set
    private var fadeStartMs = 0L

    fun set(endAtMs: Long) {
        this.endAtMs = endAtMs
        phase = Phase.ARMED
    }

    fun cancel() {
        endAtMs = null
        phase = Phase.OFF
    }

    /** remainingSec: time left in the current (Party) or live (DJ) song; null = nothing playing. */
    fun tick(nowMs: Long, paused: Boolean, remainingSec: Double?): Action = when (phase) {
        Phase.OFF -> Action.NONE
        Phase.ARMED -> when {
            nowMs < endAtMs!! -> Action.NONE
            paused || remainingSec == null -> end()
            remainingSec <= LastCall.PLAY_OUT_MAX_SEC -> Action.PLAY_OUT.also { phase = Phase.PLAYING_OUT }
            else -> Action.FADE.also { phase = Phase.FADING; fadeStartMs = nowMs }
        }
        Phase.PLAYING_OUT -> if (remainingSec == null || remainingSec <= 0.0) end() else Action.NONE
        Phase.FADING -> if (nowMs >= fadeStartMs + (LastCall.FADE_SEC * 1000).toLong()) end() else Action.NONE
    }

    private fun end(): Action {
        cancel()
        return Action.END
    }
}
