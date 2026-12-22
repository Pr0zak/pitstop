package com.pitstop.ui.history.detail

import androidx.compose.ui.graphics.Color
import com.pitstop.http.TripDetailDto
import com.pitstop.util.UnitFormat
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Centralised unit conversions — same constants the rest of the app uses.
private const val KM_TO_MI = 0.621371
private const val L_TO_GAL_US = 0.264172
private const val M_PER_S_TO_MPH = 2.23694

internal fun kphToMph(kph: Double): Double = kph * KM_TO_MI

internal fun kmToMi(km: Double): Double = km * KM_TO_MI

internal fun mpsToMph(mps: Double): Double = mps * M_PER_S_TO_MPH

internal fun cToF(c: Double): Double = c * 9.0 / 5.0 + 32.0

internal fun lToGal(l: Double): Double = l * L_TO_GAL_US

/**
 * WMO weather code → human label (mirrors the web frontend's
 * `WMO_CODE` map, sans emoji). Used in the trip narrative and the
 * weather snapshot card.
 */
internal fun wmoLabel(code: Int?): String? = when (code) {
    0 -> "clear"
    1 -> "mainly clear"
    2 -> "partly cloudy"
    3 -> "overcast"
    45, 48 -> "fog"
    51 -> "light drizzle"
    53 -> "drizzle"
    55 -> "heavy drizzle"
    61 -> "light rain"
    63 -> "rain"
    65 -> "heavy rain"
    71 -> "light snow"
    73 -> "snow"
    75 -> "heavy snow"
    77 -> "snow grains"
    80, 81 -> "rain showers"
    82 -> "violent showers"
    85, 86 -> "snow showers"
    95 -> "thunderstorm"
    96, 99 -> "thunderstorm with hail"
    else -> null
}

/**
 * The four shared speed buckets (web `speedColor` / `speedDistribution`,
 * phone route + heatmap + legends, backend /analytics/mpg-by-speed-class).
 * Cutoffs in m/s: stopped < 1, city < 10, suburban < 24.6 (55 mph),
 * highway >= 24.6 — the 2 / 22 / 55 mph cutoffs. Web and phone must use
 * the same numbers and the same four colours.
 *
 * Replaced the continuous HSL rainbow: red there meant "stopped" while red
 * means redline everywhere else, and the rainbow contradicted the
 * four-bucket distribution bar.
 */
internal const val SPEED_STOPPED_BELOW_MPS = 1.0
internal const val SPEED_CITY_BELOW_MPS = 10.0
internal const val SPEED_SUBURBAN_BELOW_MPS = 24.6

internal const val SPEED_COLOR_STOPPED = 0xFF8A909B.toInt()
internal const val SPEED_COLOR_CITY = 0xFF4D9DE0.toInt()
internal const val SPEED_COLOR_SUBURBAN = 0xFFE8B33C.toInt()
internal const val SPEED_COLOR_HIGHWAY = 0xFFFF5B3A.toInt()

/** Bucket index 0..3 (stopped, city, suburban, highway) for a speed in m/s. */
internal fun speedBucketIndex(speedMps: Double): Int = when {
    speedMps < SPEED_STOPPED_BELOW_MPS -> 0
    speedMps < SPEED_CITY_BELOW_MPS -> 1
    speedMps < SPEED_SUBURBAN_BELOW_MPS -> 2
    else -> 3
}

private val SPEED_BUCKET_COLORS = intArrayOf(
    SPEED_COLOR_STOPPED, SPEED_COLOR_CITY, SPEED_COLOR_SUBURBAN, SPEED_COLOR_HIGHWAY,
)

/** Speed (m/s) → its bucket's ARGB colour. Null / non-finite → the stopped grey. */
internal fun speedColor(speedMps: Double?): Int {
    if (speedMps == null || !speedMps.isFinite()) return SPEED_COLOR_STOPPED
    return SPEED_BUCKET_COLORS[speedBucketIndex(speedMps)]
}

/**
 * Density tiers for the combined-trips heatmap (MAP-2). Returns an
 * ARGB Int. Each polyline segment is coloured by how many GPS fixes
 * fell in the same ~11 m cell as the segment-start, mirroring the
 * web frontend's discrete colour ramp.
 */
internal fun densityColor(visitCount: Int): Int = when {
    visitCount <= 1 -> 0xFF475569.toInt()  // slate — rare
    visitCount <= 3 -> 0xFF06B6D4.toInt()  // cyan — occasional
    visitCount <= 8 -> 0xFF22C55E.toInt()  // green — regular
    visitCount <= 20 -> 0xFFEAB308.toInt() // yellow — frequent
    visitCount <= 50 -> 0xFFF97316.toInt() // orange — commute
    else -> 0xFFEF4444.toInt()             // red — heavy
}

/**
 * Legend entries for the four speed buckets, cutoffs in the user's unit:
 * imperial "Stopped <2", "City 2–22", "Suburban 22–55", "Highway 55+ mph";
 * metric 4 / 36 / 89 km/h. Derived from the m/s cutoffs so a legend can
 * never disagree with the colouring.
 */
internal fun speedBucketLegend(system: String): List<Pair<String, Int>> {
    val q = com.pitstop.util.UnitFormat.Quantity.SpeedKph
    fun n(mps: Double) = q.number(mps * 3.6, system, 0)
    val stop = n(SPEED_STOPPED_BELOW_MPS)
    val city = n(SPEED_CITY_BELOW_MPS)
    val sub = n(SPEED_SUBURBAN_BELOW_MPS)
    return listOf(
        "Stopped <$stop" to SPEED_COLOR_STOPPED,
        "City $stop–$city" to SPEED_COLOR_CITY,
        "Suburban $city–$sub" to SPEED_COLOR_SUBURBAN,
        "Highway $sub+ ${q.unit(system)}" to SPEED_COLOR_HIGHWAY,
    )
}

internal fun speedColorCompose(speedMps: Double?): Color = Color(speedColor(speedMps))

/**
 * Haversine distance in km between two lat/lon pairs. Used for
 * route-segment cumulative distance when needed.
 */
internal fun haversineKm(
    lat1: Double, lon1: Double,
    lat2: Double, lon2: Double,
): Double {
    val r = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).let { it * it } +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2).let { it * it }
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}

private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
private val SHORT_DATE_FMT = DateTimeFormatter.ofPattern("MMM d")

/** "6:33 AM" / "18:33" in the device zone; "—" when absent. */
internal fun fmtClockLocal(iso: String?, is24h: Boolean): String =
    iso?.let {
        runCatching {
            com.pitstop.util.DateLabel.time(OffsetDateTime.parse(it).atZoneSameInstant(LOCAL_ZONE), is24h)
        }.getOrNull()
    } ?: "—"

internal fun fmtShortDateLocal(iso: String?): String =
    iso?.let {
        runCatching {
            OffsetDateTime.parse(it).atZoneSameInstant(LOCAL_ZONE).format(SHORT_DATE_FMT)
        }.getOrNull()
    } ?: "—"

internal fun fmtDuration(durationS: Int?): String {
    val s = durationS ?: return "—"
    val m = s / 60
    val r = s % 60
    if (m >= 60) {
        val h = m / 60
        val mm = m % 60
        return "${h}h ${mm}m"
    }
    return if (m > 0) "${m}m ${r}s" else "${r}s"
}

internal fun localHourOf(iso: String): Int? = runCatching {
    OffsetDateTime.parse(iso).atZoneSameInstant(LOCAL_ZONE).hour
}.getOrNull()

/**
 * Auto-generated narrative for a trip, mirroring the web
 * `summarySentence` computed property. Each clause is independent —
 * skipped when its inputs are missing — so a stub trip with just a
 * duration still produces a sane line.
 */
internal fun tripNarrative(trip: TripDetailDto, system: String = "imperial"): String {
    val parts = mutableListOf<String>()

    // 1) "13-min morning drive" / "Brief drive"
    val minutes = trip.durationS?.let { (it / 60.0).roundToInt() }
    val todLabel = trip.startedAt.let { localHourOf(it) }?.let { h ->
        when {
            h >= 22 || h < 5 -> "late-night"
            h < 11 -> "morning"
            h < 17 -> "afternoon"
            else -> "evening"
        }
    }
    if (minutes != null) {
        if (minutes < 1) parts += "Brief drive"
        else parts += "${minutes}-min ${todLabel?.let { "$it " } ?: ""}drive"
    }

    // 2) Weather. "in 67°F clear conditions" — unit per the toggle.
    if (trip.weatherTempC != null) {
        val t = UnitFormat.Quantity.TempC.format(trip.weatherTempC, system, 0).replace(" ", "")
        val wmo = wmoLabel(trip.weatherCode)
        parts += "in $t${wmo?.let { " $it" } ?: ""} conditions"
    }

    // 3) Distance.
    if (trip.distanceKm != null && trip.distanceKm > 0) {
        parts += "${UnitFormat.distanceKm(trip.distanceKm, system)} covered"
    }

    // 4) Economy (only when the fuel reading is meaningful).
    val mpg = UnitFormat.mpgFrom(trip.distanceKm, trip.fuelUsedL?.takeIf { it > 0.4 })
    if (mpg != null && mpg in 1.0..100.0) {
        parts += "averaged ${UnitFormat.economy(mpg, system)}"
    }

    // 5) Top speed.
    if (trip.maxSpeedKph != null && trip.maxSpeedKph > 0) {
        parts += "peaked at ${UnitFormat.Quantity.SpeedKph.format(trip.maxSpeedKph, system, 0)}"
    }

    // 6) DTCs.
    val dtcs = trip.dtcs.size
    if (dtcs > 0) parts += "$dtcs trouble code${if (dtcs == 1) "" else "s"}"

    if (parts.isEmpty()) return ""
    // Join "in <weather>" clause without a separating comma so it
    // reads as part of the headline.
    val head = parts[0] + if (parts.size > 1 && parts[1].startsWith("in ")) " " + parts[1] else ""
    val rest = parts.drop(if (parts.size > 1 && parts[1].startsWith("in ")) 2 else 1)
    return if (rest.isEmpty()) "$head." else "$head, ${rest.joinToString(", ")}."
}

/**
 * Pivot the sparse per-metric `samples` list into one chronological
 * series per metric. Downsamples to `maxPoints` per series with
 * average-by-bucket so a 12-min trip with 360 samples renders just
 * as cleanly as a 4-hour interstate run.
 */
internal data class MetricSeries(
    val metric: String,
    val points: List<TimedPoint>,
)

internal data class TimedPoint(val tMillis: Long, val value: Double)

internal fun pivotSamples(
    samples: List<com.pitstop.http.TripSampleDto>,
    maxPoints: Int = 500,
    smoothWindow: Int = 1,
    /**
     * Discrete codes / counters (gear, cylinder count, misfire counters).
     * Never smoothed or averaged: a median over an even window, or a bucket
     * mean, invents states that never existed ("gear 4.5"). Downsampled by
     * the LAST value in each bucket instead — the same rule the backend
     * uses for these metrics (`_TRIP_SAMPLE_LAST_METRICS`).
     */
    discreteMetrics: Set<String> = emptySet(),
    /**
     * Derive an `acceleration` series (g) from successive vehicle_speed
     * points, like the web's "Accel (g)" lane. Off for callers that only
     * want the raw metrics (the Tires card).
     */
    deriveAcceleration: Boolean = false,
): Map<String, MetricSeries> {
    val byMetric = mutableMapOf<String, MutableList<TimedPoint>>()
    for (s in samples) {
        val v = s.valueNum ?: continue
        val tMs = runCatching {
            OffsetDateTime.parse(s.time).toInstant().toEpochMilli()
        }.getOrNull() ?: continue
        byMetric.getOrPut(s.metric) { mutableListOf() }
            .add(TimedPoint(tMs, v))
    }
    val out = mutableMapOf<String, MetricSeries>()
    var smoothedSpeed: List<TimedPoint>? = null
    for ((metric, pts) in byMetric) {
        pts.sortBy { it.tMillis }
        if (metric in discreteMetrics) {
            out[metric] = MetricSeries(metric, downsampleLast(pts, maxPoints))
            continue
        }
        // Apply spike-removal first (rolling median) so the
        // averaging downsample doesn't carry outliers forward into
        // its bucket means. Layering order is intentional:
        // median → downsample.
        val smoothed = rollingMedian(pts, smoothWindow)
        if (metric == SPEED_METRIC) smoothedSpeed = smoothed
        out[metric] = MetricSeries(metric, downsample(smoothed, maxPoints))
    }
    if (deriveAcceleration) {
        smoothedSpeed?.let { speed ->
            val accel = accelerationG(speed)
            if (accel.isNotEmpty()) {
                out[ACCELERATION_METRIC] =
                    MetricSeries(ACCELERATION_METRIC, downsample(accel, maxPoints))
            }
        }
    }
    return out
}

private const val SPEED_METRIC = "vehicle_speed"

/** Derived (client-side) metric: longitudinal acceleration in g. */
internal const val ACCELERATION_METRIC = "acceleration"

private const val STANDARD_GRAVITY = 9.80665

/**
 * dv/dt between successive speed points (km/h), in g — the web's
 * `accelByTs` rule: km/h → m/s, divided by the gap in seconds, then by
 * standard gravity. A point is emitted at the later sample's time; pairs
 * with a non-positive gap are skipped.
 */
internal fun accelerationG(speedKph: List<TimedPoint>): List<TimedPoint> {
    if (speedKph.size < 2) return emptyList()
    val out = ArrayList<TimedPoint>(speedKph.size - 1)
    for (i in 1 until speedKph.size) {
        val a = speedKph[i - 1]
        val b = speedKph[i]
        val dtS = (b.tMillis - a.tMillis) / 1000.0
        if (dtS <= 0.0) continue
        val dvMps = (b.value - a.value) / 3.6
        out += TimedPoint(b.tMillis, dvMps / dtS / STANDARD_GRAVITY)
    }
    return out
}

/** Bucketed downsample that keeps each bucket's LAST point (time and value). */
internal fun downsampleLast(points: List<TimedPoint>, maxPoints: Int): List<TimedPoint> {
    if (points.size <= maxPoints) return points
    val bucketSize = points.size.toDouble() / maxPoints
    val out = mutableListOf<TimedPoint>()
    var i = 0
    while (i < points.size) {
        val end = min(((out.size + 1) * bucketSize).toInt(), points.size)
        if (end <= i) break
        out += points[end - 1]
        i = end
    }
    return out
}

/**
 * Rolling-median spike filter. For each index `i`, replaces its
 * value with the median of values in `[i - W/2, i + W/2]` clipped to
 * the bounds of the input. The point timestamp is preserved as-is so
 * the chart's x-axis still reflects real capture time.
 *
 * Operates on array indices — gaps in time are not bridged. The
 * caller has already sorted by time when this runs from pivotSamples.
 * `window <= 1` returns the input unchanged.
 */
internal fun rollingMedian(points: List<TimedPoint>, window: Int): List<TimedPoint> {
    if (window <= 1 || points.size < 2) return points
    val half = window / 2
    val n = points.size
    val out = ArrayList<TimedPoint>(n)
    // Reusable scratch buffer; we copy slice values and sort to find
    // the median. Window sizes top out at ~15 so this is negligible.
    val scratch = DoubleArray(window)
    for (i in 0 until n) {
        val lo = max(0, i - half)
        val hi = min(n - 1, i + half)
        val len = hi - lo + 1
        for (k in 0 until len) scratch[k] = points[lo + k].value
        // Partial sort: only the first `len` slots matter.
        java.util.Arrays.sort(scratch, 0, len)
        val median = if (len % 2 == 1) {
            scratch[len / 2]
        } else {
            (scratch[len / 2 - 1] + scratch[len / 2]) / 2.0
        }
        out += TimedPoint(points[i].tMillis, median)
    }
    return out
}

private fun downsample(points: List<TimedPoint>, maxPoints: Int): List<TimedPoint> {
    if (points.size <= maxPoints) return points
    val bucketSize = points.size.toDouble() / maxPoints
    val out = mutableListOf<TimedPoint>()
    var i = 0
    while (i < points.size) {
        val end = min(((out.size + 1) * bucketSize).toInt(), points.size)
        if (end <= i) break
        var sum = 0.0
        var n = 0
        var tSum = 0L
        for (j in i until end) {
            sum += points[j].value
            tSum += points[j].tMillis
            n++
        }
        if (n > 0) out += TimedPoint(tSum / n, sum / n)
        i = end
    }
    return out
}

/**
 * Trip-summary speed split mirroring the web's `speedDistribution`.
 * Buckets in m/s: stopped <1, city <10, suburban <24.6, highway >=24.6
 * (24.6 m/s ≈ 55 mph — the typical US highway threshold; matches the
 * /analytics/mpg-by-speed-class backend cutoff).
 * Returns seconds in each bucket; empty when route is too sparse to
 * tell.
 */
internal data class SpeedBucket(
    val label: String,
    val color: Int,
    val seconds: Double,
)

internal fun speedDistribution(
    points: List<com.pitstop.http.RoutePointDto>,
): List<SpeedBucket> {
    if (points.size < 2) return emptyList()
    val buckets = mutableListOf(
        SpeedBucket("Stopped", SPEED_COLOR_STOPPED, 0.0),
        SpeedBucket("City", SPEED_COLOR_CITY, 0.0),
        SpeedBucket("Suburban", SPEED_COLOR_SUBURBAN, 0.0),
        SpeedBucket("Highway", SPEED_COLOR_HIGHWAY, 0.0),
    )
    for (i in 1 until points.size) {
        val ta = runCatching { OffsetDateTime.parse(points[i - 1].t).toInstant().toEpochMilli() }
            .getOrNull() ?: continue
        val tb = runCatching { OffsetDateTime.parse(points[i].t).toInstant().toEpochMilli() }
            .getOrNull() ?: continue
        val dt = (tb - ta) / 1000.0
        if (!dt.isFinite() || dt <= 0 || dt > 60) continue
        val sp = points[i - 1].speedMps ?: 0.0
        val idx = speedBucketIndex(sp)
        buckets[idx] = buckets[idx].copy(seconds = buckets[idx].seconds + dt)
    }
    return buckets
}

internal fun fmtMinutes(seconds: Double): String {
    if (seconds < 60) return "${seconds.roundToInt()}s"
    val m = (seconds / 60).roundToInt()
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

/** Find min + max in O(n) — used everywhere by the chart. */
internal fun List<TimedPoint>.bounds(): Pair<Double, Double>? {
    if (isEmpty()) return null
    var mn = first().value
    var mx = mn
    for (p in this) {
        if (p.value < mn) mn = p.value
        if (p.value > mx) mx = p.value
    }
    if (mn == mx) {
        // Degenerate — give the chart at least a 1-unit window so the
        // line draws as a horizontal mark rather than an undefined NaN.
        return mn - 0.5 to mx + 0.5
    }
    return mn to mx
}

/** Time bounds across all visible series. */
internal fun List<MetricSeries>.timeBounds(): Pair<Long, Long>? {
    var mn = Long.MAX_VALUE
    var mx = Long.MIN_VALUE
    for (s in this) for (p in s.points) {
        if (p.tMillis < mn) mn = p.tMillis
        if (p.tMillis > mx) mx = p.tMillis
    }
    return if (mn == Long.MAX_VALUE) null else mn to mx
}

/** Convenience — never let max == min so chart math doesn't divide by zero. */
internal fun safeRange(min: Double, max: Double): Pair<Double, Double> =
    if (max == min) (min - 0.5) to (max + 0.5) else min to max

@Suppress("unused")
private fun unusedKeepImport(): Pair<Double, Double> = max(0.0, 0.0) to 0.0

/** One "vs usual" line: "34 vs 31 mph (+10%)". */
internal data class Comparison(
    val label: String,
    val text: String,
    val deltaPct: Double,
    /** null = neutral (speed is not "better" when higher) or within 2 %. */
    val better: Boolean?,
)

/**
 * [value] and [usual] are already in the DISPLAY unit, so the % is the
 * change of the numbers shown and its sign matches them; [higherIsBetter]
 * says which way is good in that unit (false for L/100km).
 */
internal fun comparison(
    label: String,
    value: Double?,
    usual: Double?,
    higherIsBetter: Boolean?,
    fmt: (Double) -> Pair<String, String>,
): Comparison? {
    if (value == null || usual == null || usual <= 0.0) return null
    val (v, unit) = fmt(value)
    val (u, _) = fmt(usual)
    val pct = (value - usual) / usual * 100.0
    val rounded = kotlin.math.abs(pct).roundToInt()
    val sign = when {
        rounded == 0 -> "±"
        pct > 0 -> "+"
        else -> "−"
    }
    val text = "$v vs $u${if (unit.isBlank()) "" else " $unit"} ($sign$rounded%)"
    val better = higherIsBetter?.let { hib -> if (kotlin.math.abs(pct) < 2) null else (pct > 0) == hib }
    return Comparison(label, text, pct, better)
}

private val BUCKET_NUM = Regex("""\d+(\.\d+)?""")

/**
 * The server's distance-bucket label ("10-30 mi", "<2 mi", "100+ mi") in the
 * display unit, with an en dash: "10–30 mi" / "16–48 km".
 */
internal fun bucketLabelFor(label: String, system: String): String {
    val dashed = label.replace("-", "–")
    if (system == "imperial" || !label.trim().endsWith("mi")) return dashed
    return BUCKET_NUM.replace(dashed.removeSuffix("mi").trimEnd()) { m ->
        (m.value.toDouble() / KM_TO_MI).roundToInt().toString()
    } + " km"
}
