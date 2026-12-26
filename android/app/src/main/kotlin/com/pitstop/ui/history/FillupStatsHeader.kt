package com.pitstop.ui.history

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pitstop.http.CostPerMilePointDto
import com.pitstop.http.FillupDto
import com.pitstop.http.MonthlySpendPointDto
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.ext
import com.pitstop.util.UnitFormat
import kotlin.math.abs
import kotlin.math.pow

/** How many recent fillups the sparkline plots. */
private const val SPARK_TANKS = 12

/**
 * Three figures under the tank: the average of the last tanks, what a mile
 * costs and what this month's fuel came to.
 *
 * MPG stats deliberately skip `is_missed` fillups — a missed fill
 * breaks the odometer chain, so its computed MPG is meaningless. This
 * mirrors the backend rule that any MPG aggregation must read
 * `is_missed` (see CLAUDE.md; several /analytics endpoints once
 * produced bogus MPG by omitting it).
 */
@Composable
internal fun FillupStatsRow(stats: FillupStats, modifier: Modifier = Modifier) {
    if (stats.isEmpty) return
    val system = LocalUnitSystem.current
    val digits = UnitFormat.COST_PER_DISTANCE_DIGITS
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatFigure(
            value = UnitFormat.economyNumber(stats.tankAvg, system),
            unit = UnitFormat.economyUnit(system),
            caption = when (stats.spark.size) {
                0 -> "no full tanks yet"
                1 -> "last tank"
                else -> "last ${stats.spark.size} tanks"
            },
            modifier = Modifier.weight(1.1f),
        )
        StatFigure(
            value = UnitFormat.money(UnitFormat.costPerDistanceValue(stats.costPerMi, system), digits),
            unit = UnitFormat.perDistanceUnit(system),
            caption = stats.costPerMiDelta?.let { d ->
                val v = UnitFormat.costPerDistanceValue(d, system) ?: d
                val than = stats.costPerMiPrevLabel ?: "last month"
                when {
                    roundsToZero(v, digits) -> "same as $than"
                    v > 0 -> "${UnitFormat.money(v, digits)} more than $than"
                    else -> "${UnitFormat.money(-v, digits)} less than $than"
                }
            },
            modifier = Modifier.weight(1.2f),
        )
        StatFigure(
            value = UnitFormat.money(stats.monthSpend, 0),
            unit = stats.monthLabel.orEmpty(),
            caption = stats.monthFills?.let { "$it fill-up${if (it == 1) "" else "s"}" },
            modifier = Modifier.weight(0.9f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatFigure(value: String, unit: String, caption: String?, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.semantics(mergeDescendants = true) {}) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.alignByBaseline(),
            )
            Text(unit, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.alignByBaseline())
        }
        caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
    }
}

/** The sparkline's max (top) and min (bottom), small and muted, beside it. */
@Composable
internal fun SparkRange(values: List<Double>, modifier: Modifier = Modifier) {
    if (values.isEmpty()) return
    Column(modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
        Text("%.1f".format(values.max()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("%.1f".format(values.min()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ── Stat computation (pure, unit-tested via FillupStatsTest) ──────────

data class FillupStats(
    val lastMpg: Double? = null,
    val mpgDelta: Double? = null,
    val costPerMi: Double? = null,
    val costPerMiDelta: Double? = null,
    val monthSpend: Double? = null,
    val monthSpendDelta: Double? = null,
    val monthLabel: String? = null,
    /** Month each delta compares against ("Aug"), so "▼ $2" says vs what. */
    val monthPrevLabel: String? = null,
    val costPerMiPrevLabel: String? = null,
    /** Economy of the most recent tanks, oldest first. */
    val spark: List<Double> = emptyList(),
    /** Fill-ups in the month of [monthSpend]. */
    val monthFills: Int? = null,
) {
    /** Average of [spark]: the mark on every fill-up's bar. */
    val tankAvg: Double? get() = spark.takeIf { it.isNotEmpty() }?.average()

    val isEmpty: Boolean
        get() = lastMpg == null && costPerMi == null && monthSpend == null
}

fun computeFillupStats(
    fillups: List<FillupDto>,
    costPerMile: List<CostPerMilePointDto>,
    monthlySpend: List<MonthlySpendPointDto>,
): FillupStats {
    // `fillups` arrives newest-first from the API.
    val valid = fillups.filter { !it.isMissed && it.mpg != null && it.mpg > 0 }
    val lastMpg = valid.firstOrNull()?.mpg
    val avg = valid.mapNotNull { it.mpg }.takeIf { it.isNotEmpty() }?.average()
    val mpgDelta = if (lastMpg != null && avg != null) lastMpg - avg else null

    // Oldest-first for the sparkline so it reads left→right in time.
    val spark = valid.take(SPARK_TANKS).mapNotNull { it.mpg }.reversed()

    // Analytics endpoints return points oldest-first; the last entry
    // with a non-null value is the most recent real month.
    val cpmPoints = costPerMile.filter { it.costPerMi != null }
    val costPerMi = cpmPoints.lastOrNull()?.costPerMi
    val costPerMiPrevPoint = cpmPoints.dropLast(1).lastOrNull()
    val costPerMiPrev = costPerMiPrevPoint?.costPerMi
    val costPerMiDelta = if (costPerMi != null && costPerMiPrev != null) costPerMi - costPerMiPrev else null

    val spendPoints = monthlySpend.filter { it.fuel > 0 }
    val monthSpend = spendPoints.lastOrNull()?.fuel
    val monthPrevPoint = spendPoints.dropLast(1).lastOrNull()
    val monthPrev = monthPrevPoint?.fuel
    val monthSpendDelta = if (monthSpend != null && monthPrev != null) monthSpend - monthPrev else null
    val monthLabel = spendPoints.lastOrNull()?.month?.let { monthShortLabel(it) }

    return FillupStats(
        lastMpg = lastMpg,
        mpgDelta = mpgDelta,
        costPerMi = costPerMi,
        costPerMiDelta = costPerMiDelta,
        monthSpend = monthSpend,
        monthSpendDelta = monthSpendDelta,
        monthLabel = monthLabel,
        monthPrevLabel = monthPrevPoint?.month?.let { monthShortLabel(it) },
        costPerMiPrevLabel = costPerMiPrevPoint?.period?.let { monthShortLabel(it) },
        spark = spark,
        monthFills = spendPoints.lastOrNull()?.month?.let { m ->
            fillups.count { com.pitstop.domain.FuelCharts.localDate(it.fillupDate, java.time.ZoneId.systemDefault())?.toString()?.startsWith(m.take(7)) == true }
                .takeIf { it > 0 }
        },
    )
}

/** "2026-07" → "Jul". Returns the raw string if it isn't the expected
 *  shape, so a backend format change degrades to a label, not a crash. */
internal fun monthShortLabel(month: String): String {
    val parts = month.split("-")
    if (parts.size < 2) return month
    val idx = parts[1].toIntOrNull() ?: return month
    val names = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    )
    return names.getOrNull(idx - 1) ?: month
}

/** True when [delta] shows as zero at [decimals] places, so it reads as "same as", never "$0.000 more than". */
private fun roundsToZero(delta: Double, decimals: Int): Boolean =
    kotlin.math.round(abs(delta) * 10.0.pow(decimals)) == 0.0
