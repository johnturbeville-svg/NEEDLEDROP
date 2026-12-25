package com.needledrop.playback

import android.content.Context

/** Calibrated speaker delay per output device (a Bluetooth speaker keeps its number across sessions). */
class OutputLatencyStore(context: Context) {
    private val prefs = context.getSharedPreferences("output_latency", Context.MODE_PRIVATE)

    fun get(deviceKey: String): Int? = prefs.getInt(deviceKey, -1).takeIf { it >= 0 }
    fun set(deviceKey: String, ms: Int) = prefs.edit().putInt(deviceKey, ms).apply()

    companion object {
        /** AudioDeviceInfo type + product name, e.g. "8:JBL Flip 6". */
        fun deviceKey(type: Int, productName: CharSequence): String = "$type:$productName"
    }
}
