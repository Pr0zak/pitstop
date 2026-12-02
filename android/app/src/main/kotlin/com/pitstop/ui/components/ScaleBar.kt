package com.pitstop.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A value on its scale, the way a dash gauge reads — the phone twin of the
 * web's components/charts/ScaleBar.vue: a track from [min] to [max] with
 * five small ticks under it, the reading as a fill in the primary text
 * colour, a white "your normal" tick and the limit zone in the accent at
 * ~55 % opacity. The fill turns accent once the value reaches the limit.
 * All numbers are in the same (internal) unit; [description] is the spoken
 * summary in display units, e.g. "Coolant 196 °F, normal 194, limit 230".
 */
@Composable
fun ScaleBar(
    value: Double?,
    min: Double,
    max: Double,
    description: String,
    modifier: Modifier = Modifier,
    normal: Double? = null,
    limit: Double? = null,
    /** The limit zone sits at the low end (fuel, battery) instead of the high end. */
    limitLow: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val track = cs.surfaceContainerHighest
    val accent = cs.primary
    val ink = cs.onSurface
    val tickColor = cs.outline
    val halo = cs.surface
    val hot = ScaleMath.atLimit(value, limit, limitLow)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(16.dp)
            .semantics { contentDescription = description },
    ) {
        val trackTop = 4.dp.toPx()
        val trackH = 6.dp.toPx()
        val w = size.width
        drawRect(track, Offset(0f, trackTop), Size(w, trackH))
        limit?.let { l ->
            val f = ScaleMath.fraction(l, min, max)
            if (limitLow) {
                drawRect(accent.copy(alpha = 0.55f), Offset(0f, trackTop), Size(w * f, trackH))
            } else {
                drawRect(accent.copy(alpha = 0.55f), Offset(w * f, trackTop), Size(w * (1 - f), trackH))
            }
        }
        value?.let { v ->
            drawRect(if (hot) accent else ink, Offset(0f, trackTop), Size(w * ScaleMath.fraction(v, min, max), trackH))
        }
        normal?.let { n ->
            val x = (w * ScaleMath.fraction(n, min, max)).coerceIn(1.dp.toPx(), w - 1.dp.toPx())
            val tw = 2.dp.toPx()
            drawRect(halo, Offset(x - tw / 2 - 1.5.dp.toPx(), 0f), Size(tw + 3.dp.toPx(), 14.dp.toPx()))
            drawRect(ink, Offset(x - tw / 2, 0f), Size(tw, 14.dp.toPx()))
        }
        val tickTop = trackTop + trackH + 2.dp.toPx()
        val tickW = 1.dp.toPx()
        for (t in ScaleMath.TICKS) {
            val x = (w * t).coerceIn(0f, w - tickW)
            drawRect(tickColor, Offset(x, tickTop), Size(tickW, 4.dp.toPx()))
        }
    }
}

/** Pure arithmetic behind [ScaleBar]. */
object ScaleMath {
    val TICKS = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

    /** Where [v] falls on [min]..[max], clamped to 0..1. */
    fun fraction(v: Double, min: Double, max: Double): Float {
        val span = max - min
        if (!(span > 0) || v.isNaN()) return 0f
        return ((v - min) / span).coerceIn(0.0, 1.0).toFloat()
    }

    /** At or past the limit (below it for a low-side limit). */
    fun atLimit(value: Double?, limit: Double?, limitLow: Boolean): Boolean {
        if (value == null || limit == null) return false
        return if (limitLow) value <= limit else value >= limit
    }
}
