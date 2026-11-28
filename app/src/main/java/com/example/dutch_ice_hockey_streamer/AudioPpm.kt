package com.example.dutch_ice_hockey_streamer

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

private const val RED_DB = -9f
private const val YELLOW_DB = -18f
private val SCALE_TICKS_DB = listOf(-50f, -40f, -30f, -20f, -10f, -6f, -3f)

private fun fractionFromTop(db: Float): Float =
    (db / AudioLevels.FLOOR_DB).coerceIn(0f, 1f)

/** Vertical peak programme meter, one bar per channel. Gray while muted. */
@Composable
fun AudioPpm(levelsFlow: StateFlow<AudioLevels>, muted: Boolean, modifier: Modifier = Modifier) {
    // Read only inside the draw lambda so level updates redraw without recomposing.
    val levelsState = levelsFlow.collectAsState()
    val redTop = fractionFromTop(RED_DB)
    val yellowTop = fractionFromTop(YELLOW_DB)
    val activeBrush = remember(muted) {
        if (muted) {
            Brush.verticalGradient(
                0f to Color(0xFFBDBDBD),
                redTop to Color(0xFFBDBDBD),
                redTop to Color(0xFF9E9E9E),
                yellowTop to Color(0xFF9E9E9E),
                yellowTop to Color(0xFF757575),
                1f to Color(0xFF757575)
            )
        } else {
            Brush.verticalGradient(
                0f to Color(0xFFF44336),
                redTop to Color(0xFFF44336),
                redTop to Color(0xFFFFEB3B),
                yellowTop to Color(0xFFFFEB3B),
                yellowTop to Color(0xFF4CAF50),
                1f to Color(0xFF4CAF50)
            )
        }
    }
    val trackColor = Color(0xFF212121)
    val tickColor = Color(0x66FFFFFF)

    Canvas(
        modifier = modifier.semantics {
            contentDescription = if (muted) "Audio level meter (muted)" else "Audio level meter"
        }
    ) {
        val levels = levelsState.value
        val channels = levels.levels.size.coerceAtLeast(1)
        val gap = 2.dp.toPx()
        val barWidth = (size.width - gap * (channels - 1)) / channels
        val corner = CornerRadius(1.dp.toPx())

        for (ch in 0 until channels) {
            val left = ch * (barWidth + gap)
            drawRoundRect(trackColor, Offset(left, 0f), Size(barWidth, size.height), corner)

            val levelTop = size.height * fractionFromTop(levels.levels.getOrElse(ch) { AudioLevels.FLOOR_DB })
            if (levelTop < size.height) {
                drawRect(
                    brush = activeBrush,
                    topLeft = Offset(left, levelTop),
                    size = Size(barWidth, size.height - levelTop)
                )
            }

            val peak = levels.peaks.getOrElse(ch) { AudioLevels.FLOOR_DB }
            if (peak > AudioLevels.FLOOR_DB) {
                val peakY = size.height * fractionFromTop(peak)
                val peakColor = when {
                    muted -> Color(0xFFE0E0E0)
                    peak >= RED_DB -> Color(0xFFF44336)
                    peak >= YELLOW_DB -> Color(0xFFFFEB3B)
                    else -> Color(0xFF4CAF50)
                }
                val h = 2.dp.toPx()
                drawRect(peakColor, Offset(left, (peakY - h / 2).coerceIn(0f, size.height - h)), Size(barWidth, h))
            }
        }

        val tickHeight = 1.dp.toPx()
        for (db in SCALE_TICKS_DB) {
            val y = size.height * fractionFromTop(db)
            drawRect(tickColor, Offset(0f, y - tickHeight / 2), Size(size.width, tickHeight))
        }
    }
}
