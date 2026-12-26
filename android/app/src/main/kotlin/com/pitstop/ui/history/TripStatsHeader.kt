package com.pitstop.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pitstop.domain.DriveSummary
import com.pitstop.http.TripDto
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.util.UnitFormat
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Days in the headline totals and the bars. */
private const val WEEK_DAYS = 7

/**
 * Distance for the last 7 days, big, with drive time and average speed
 * beside it, over one labelled bar per day.
 *
 * Aggregation runs in miles (the unit-tested [computeTripStats]); the
 * render converts through [UnitFormat] so it follows the imperial/metric
 * toggle like every other number on the tab.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TripWeekHero(stats: TripStats, modifier: Modifier = Modifier) {
    val system = LocalUnitSystem.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val dist = UnitFormat.Quantity.DistanceMi
    Column(modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row {
                Text(
                    dist.number(stats.weekDistanceMi, system, 0),
                    style = MaterialTheme.typography.displayLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.alignByBaseline(),
                )
                Text(
                    " ${dist.unit(system)}",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Normal,
                    color = muted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Column(Modifier.align(Alignment.Bottom).padding(bottom = 6.dp), horizontalAlignment = Alignment.End) {
                Text("${DriveSummary.durationLabel(stats.weekDurationS.toInt())} driving", style = MaterialTheme.typography.titleMedium)
                // mph is miles per hour, so the distance conversion applies unchanged.
                stats.weekAvgMph?.let {
                    Text(
                        "${dist.number(it, system, 0)} ${UnitFormat.Quantity.SpeedKph.unit(system)} average",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val max = stats.days.maxOfOrNull { it.distanceMi } ?: 0.0
            stats.days.forEachIndexed { i, d ->
                DayBar(d, max, today = i == stats.days.lastIndex, Modifier.weight(1f))
            }
        }
    }
}

/** One day: its distance, a bar, its weekday. Today is in the accent colour; a day without driving is a stub with a dash. */
@Composable
private fun DayBar(d: DayDistance, max: Double, today: Boolean, modifier: Modifier = Modifier) {
    val system = LocalUnitSystem.current
    val driven = d.distanceMi > 0.0
    val dist = UnitFormat.Quantity.DistanceMi
    val color = if (today) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val weight = if (today) FontWeight.SemiBold else FontWeight.Medium
    val full = d.date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
    Column(
        modifier.clearAndSetSemantics {
            contentDescription = "$full: " + if (driven) dist.format(d.distanceMi, system, 0) else "no driving"
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            when {
                !driven -> "–"
                // A short hop is not "0".
                dist.convert(d.distanceMi, system) < 1 -> "<1"
                else -> dist.number(d.distanceMi, system, 0)
            },
            style = MaterialTheme.typography.bodySmall, fontWeight = weight, color = color, maxLines = 1,
        )
        Box(
            Modifier
                .width(26.dp)
                .height((BAR_MAX * (if (max > 0) d.distanceMi / max else 0.0).toFloat()).coerceAtLeast(3.dp))
                .background(
                    when {
                        !driven -> MaterialTheme.colorScheme.outlineVariant
                        today -> MaterialTheme.colorScheme.primary
                        // Mixed with the background, not made see-through.
                        else -> lerp(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.primary, 0.4f)
                    },
                    RoundedCornerShape(5.dp),
                ),
        )
        Text(
            d.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US),
            style = MaterialTheme.typography.bodySmall, fontWeight = weight, color = color, maxLines = 1,
        )
    }
}

private val BAR_MAX = 72.dp

// ── Stat computation (pure — unit-tested in TripStatsTest) ────────────

data class DayDistance(val date: LocalDate, val distanceMi: Double)

data class TripStats(
    val weekDistanceMi: Double = 0.0,
    val weekDurationS: Long = 0L,
    val weekAvgMph: Double? = null,
    val days: List<DayDistance> = emptyList(),
) {
    /** Nothing to show when no trip in the charted window carried a
     *  distance — an all-zero card is just noise. */
    val isEmpty: Boolean
        get() = days.none { it.distanceMi > 0.0 } && weekDistanceMi <= 0.0
}

/**
 * Aggregate trips into the header's numbers.
 *
 * Trip timestamps are bucketed by LOCAL date via `atZoneSameInstant` —
 * never by the UTC date. A 22:00 local drive is the next day in UTC,
 * which is exactly the bug that put trips in the wrong bucket in
 * v0.1.181.
 */
fun computeTripStats(
    trips: List<TripDto>,
    today: LocalDate,
    zone: ZoneId,
): TripStats {
    val weekStart = today.minusDays((WEEK_DAYS - 1).toLong())

    val perDay = HashMap<LocalDate, Double>()
    var weekMi = 0.0
    var weekDur = 0L

    for (t in trips) {
        val date = localDateOf(t.startedAt, zone) ?: continue
        val mi = UnitFormat.Quantity.DistanceKm.convert(t.distanceKm ?: 0.0, "imperial")
        if (!date.isBefore(weekStart) && !date.isAfter(today)) {
            perDay[date] = (perDay[date] ?: 0.0) + mi
            weekMi += mi
            weekDur += (t.durationS ?: 0).toLong()
        }
    }

    val days = (0 until WEEK_DAYS).map { i ->
        val d = weekStart.plusDays(i.toLong())
        DayDistance(d, perDay[d] ?: 0.0)
    }

    // Distance-over-time, not the mean of per-trip averages: a 2-minute
    // crawl out of the driveway shouldn't weigh as much as a 2-hour
    // highway run.
    val avg = if (weekDur > 0L) weekMi / (weekDur / 3600.0) else null

    return TripStats(
        weekDistanceMi = weekMi,
        weekDurationS = weekDur,
        weekAvgMph = avg,
        days = days,
    )
}

/** Parse an ISO-8601 trip timestamp to its LOCAL calendar date. Returns
 *  null on anything unparseable so one bad row can't sink the header. */
internal fun localDateOf(iso: String, zone: ZoneId): LocalDate? = runCatching {
    OffsetDateTime.parse(iso).atZoneSameInstant(zone).toLocalDate()
}.getOrNull()
