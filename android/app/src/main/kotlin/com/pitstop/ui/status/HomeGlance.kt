package com.pitstop.ui.status

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.pitstop.domain.RouteShape
import com.pitstop.domain.SpeedBand
import com.pitstop.ui.theme.ChartPalette
import com.pitstop.util.DateLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// ── Parked-time helpers ────────────────────────────────────────────────

private fun clock(ms: Long, is24h: Boolean): String =
    DateLabel.time(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()), is24h)

/** "45 min" / "16 h" / "3 d". */
internal fun parkedFor(ageMs: Long): String {
    val mins = (ageMs / 60_000L).coerceAtLeast(0)
    return when {
        mins < 60 -> "$mins min"
        mins < 48 * 60 -> "${mins / 60} h"
        else -> "${mins / (24 * 60)} d"
    }
}

/** "since 7:17 AM" within a day, else "since Sep 28". */
internal fun parkedSinceShort(sinceMs: Long, nowMs: Long, is24h: Boolean): String =
    if (nowMs - sinceMs < 24 * 3_600_000L) {
        "since ${clock(sinceMs, is24h)}"
    } else {
        "since " + Instant.ofEpochMilli(sinceMs).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))
    }

// ── Speed-coloured route sketch ────────────────────────────────────────

/** The four shared speed-bucket colours (web parity; see ChartPalette). */
internal fun speedColor(band: SpeedBand): Color = when (band) {
    SpeedBand.Stopped -> ChartPalette.speedStop
    SpeedBand.City -> ChartPalette.speedCity
    SpeedBand.Suburban -> ChartPalette.speedSuburb
    SpeedBand.Highway -> ChartPalette.speedHighway
}

/**
 * The route's shape with no map tiles (free, offline, renders in
 * screenshots). With speeds, each segment takes its speed band's colour;
 * without, the whole line is the accent. [shape] is built off the main
 * thread by the caller. A car glyph stands in when there's no GPS.
 */
@Composable
internal fun RouteSketch(shape: RouteShape?, modifier: Modifier = Modifier, strokeWidth: Float = 3f, padding: Float = 10f) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val accent = MaterialTheme.colorScheme.primary
    val start = MaterialTheme.colorScheme.onSurface
    val bands = SpeedBand.entries.associateWith { speedColor(it) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        if (shape == null || shape.size < 2) {
            Icon(Icons.Outlined.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Box
        }
        Canvas(Modifier.fillMaxSize().padding(padding.dp)) {
            val s = minOf(size.width / shape.w.coerceAtLeast(1e-3f), size.height / shape.h.coerceAtLeast(1e-3f))
                .coerceAtMost(minOf(size.width, size.height))
            val ox = (size.width - shape.w * s) / 2
            val oy = (size.height - shape.h * s) / 2
            fun pt(i: Int) = Offset(ox + shape.xs[i] * s, oy + shape.ys[i] * s)
            val w = strokeWidth.dp.toPx()
            val mph = shape.mph
            if (mph != null) {
                for (i in 1 until shape.size) {
                    drawLine(bands.getValue(SpeedBand.of(mph[i].toDouble())), pt(i - 1), pt(i), w, StrokeCap.Round)
                }
            } else {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(pt(0).x, pt(0).y)
                    for (i in 1 until shape.size) lineTo(pt(i).x, pt(i).y)
                }
                drawPath(
                    path,
                    accent,
                    style = Stroke(w, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
                )
            }
            drawCircle(start, 3.dp.toPx(), pt(0))
            drawCircle(bg, 4.5.dp.toPx(), pt(shape.size - 1))
            drawCircle(accent, 3.5.dp.toPx(), pt(shape.size - 1))
        }
    }
}

/** "Stopped <2 · City 2–22 · Suburban 22–55 · Highway 55+ mph" with colour swatches. */
@Composable
internal fun SpeedLegend(system: String, modifier: Modifier = Modifier) {
    com.pitstop.ui.history.detail.SpeedLegendRow(system, modifier)
}
