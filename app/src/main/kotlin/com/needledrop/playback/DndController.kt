package com.needledrop.playback

import android.app.NotificationManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The "mute phone alerts" button: Android Do Not Disturb in alarms-only mode (media keeps playing). */
class DndController(private val nm: NotificationManager) {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled
    private var saved: Int? = null

    fun hasAccess(): Boolean = nm.isNotificationPolicyAccessGranted

    /** False (and no change) when the user hasn't granted Do Not Disturb access. */
    fun enable(): Boolean {
        if (!hasAccess()) return false
        if (!_enabled.value) saved = nm.currentInterruptionFilter
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        _enabled.value = true
        return true
    }

    fun disable() {
        if (!_enabled.value) return
        if (hasAccess()) nm.setInterruptionFilter(saved ?: NotificationManager.INTERRUPTION_FILTER_ALL)
        saved = null
        _enabled.value = false
    }
}
