package com.mirko.stickled

import android.content.Context
import android.content.SharedPreferences

internal data class SyncOptions(
    val leftBrightness: Float,
    val rightBrightness: Float,
    val saturation: Float,
    val sameColor: Boolean,
    val swap: Boolean,
) {
    companion object {
        const val LEFT_BRIGHTNESS = "left_brightness"
        const val RIGHT_BRIGHTNESS = "right_brightness"
        const val SATURATION = "saturation"
        const val SAME_COLOR = "same_color"
        const val SWAP = "swap"
        const val DEFAULT_BRIGHTNESS = 100
        const val DEFAULT_SATURATION = 200
        const val MAX_SATURATION = 250

        // Keep the existing MainActivity preferences, including the saved swap setting.
        fun preferences(context: Context): SharedPreferences =
            context.getSharedPreferences(MainActivity::class.java.simpleName, Context.MODE_PRIVATE)

        fun read(prefs: SharedPreferences) = SyncOptions(
            prefs.getInt(LEFT_BRIGHTNESS, DEFAULT_BRIGHTNESS).coerceIn(0, 100) / 100f,
            prefs.getInt(RIGHT_BRIGHTNESS, DEFAULT_BRIGHTNESS).coerceIn(0, 100) / 100f,
            prefs.getInt(SATURATION, DEFAULT_SATURATION).coerceIn(0, MAX_SATURATION) / 100f,
            prefs.getBoolean(SAME_COLOR, false),
            prefs.getBoolean(SWAP, false),
        )
    }
}
