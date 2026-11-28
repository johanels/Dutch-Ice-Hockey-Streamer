package com.example.dutch_ice_hockey_streamer

import kotlin.math.roundToInt

internal object MusicVolume {
    const val LEVEL = 0.8f

    fun scale(sample: Short): Int = (sample * LEVEL).roundToInt()
}
