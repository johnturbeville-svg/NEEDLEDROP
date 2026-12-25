package com.needledrop.domain

import kotlin.math.roundToInt

/** Needledrop's own volume: 0..[steps] with [steps] = 25 or 100, and an optional cap in percent. */
data class VolumeSettings(val steps: Int, val level: Int, val capPercent: Int?) {
    init {
        require(steps in ALLOWED_STEPS) { "steps must be 25 or 100" }
        require(level in 0..steps) { "level out of range" }
        require(capPercent == null || capPercent in 0..100) { "cap out of range" }
    }

    val percent: Int get() = (level * 100.0 / steps).roundToInt()
    val capStep: Int get() = capPercent?.let { (it * steps / 100.0).roundToInt() } ?: steps

    fun up() = copy(level = if (level >= capStep) level else level + 1)
    fun down() = copy(level = (level - 1).coerceAtLeast(0))
    fun withSteps(newSteps: Int) = VolumeSettings(newSteps, (percent * newSteps / 100.0).roundToInt(), capPercent)
    fun withCap(newCapPercent: Int?): VolumeSettings {
        val c = copy(capPercent = newCapPercent)
        return c.copy(level = c.level.coerceAtMost(c.capStep))
    }

    companion object {
        val ALLOWED_STEPS = setOf(25, 100)
        val DEFAULT = VolumeSettings(steps = 100, level = 60, capPercent = null)
    }
}
