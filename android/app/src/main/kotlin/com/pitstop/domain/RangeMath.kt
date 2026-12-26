package com.pitstop.domain

import com.pitstop.http.FillupDto
import com.pitstop.http.TripDto
import com.pitstop.http.VehicleDto
import java.time.OffsetDateTime

/** Where the mpg a range estimate multiplies by came from. */
enum class RangeBasisSource(val label: String) {
    /** sum(distance) / sum(fuel) over trips in the last 30 days that measured fuel. */
    RecentTrips("last 30 days"),

    /** Mean of the last few full-tank fillup MPGs. */
    RecentFillups("recent fill-ups"),
}

data class RangeBasis(val mpg: Double, val source: RangeBasisSource)

/**
 * Fuel in the tank, always in US gallons so the range math has one unit.
 * [pct] and [usGallons] are independent: a vehicle with no tank size still
 * has a percentage, and the estimator's litres give gallons without one.
 */
data class FuelSnapshot(
    val pct: Double?,
    val usGallons: Double?,
    val tankUsGallons: Double?,
    /** When the fuel figure was produced (estimate update or sensor sample). */
    val readingAtMs: Long?,
    /**
     * True when the figure is server-picked and deliberately stable (the
     * cluster reading or the hybrid estimator) — a live BLE slosh sample
     * must never overlay it ([RangeMath.withLiveLevel]).
     */
    val isEstimate: Boolean = false,
    val source: FuelSource = if (isEstimate) FuelSource.Estimate else FuelSource.Sensor,
) {
    /** "from cluster · 2m ago" / "estimated · 3h ago" / "2h ago"; null when unknown. */
    fun caption(nowMs: Long): String? = listOfNotNull(
        source.label,
        readingAtMs?.let { VehicleSignals.ageLabel(it, nowMs) },
    ).joinToString(" · ").ifEmpty { null }
}

/** The dash's own litres as this phone read them from the car, and when. */
data class DashFuel(val liters: Double, val atMs: Long)

/** Where "fuel in tank" came from; the server picks Cluster vs Estimate. */
enum class FuelSource(val label: String?) {
    /** Instrument-cluster litres (the dash gauge's own figure). */
    Cluster("from cluster"),
    /** The backend's hybrid estimator (ADR-019). */
    Estimate("estimated"),
    /** Raw smoothed fuel_level % — old servers / nothing else available. */
    Sensor(null),
}

data class RangeEstimate(
    val fuel: FuelSnapshot,
    val basis: RangeBasis?,
    /** Miles to empty; null when either the fuel or the mpg is unknown. */
    val rangeMi: Double?,
) {
    val low: Boolean get() = rangeMi != null && rangeMi < RangeMath.LOW_RANGE_MI
}

/**
 * Range to empty = fuel left × recent economy. The ONE place the phone does
 * this arithmetic — Home, the Fuel hub, the widget and the car tile all
 * call it, so they can't disagree about how far the tank goes.
 */
object RangeMath {
    const val LOW_RANGE_MI = 50.0
    const val BASIS_WINDOW_DAYS = 30L

    /** Below this much measured driving the trip basis is too noisy to use. */
    const val MIN_BASIS_MILES = 20.0

    /** Fillups averaged for the fallback basis. */
    const val FILLUP_BASIS_COUNT = 3

    private const val L_TO_US_GAL = 0.264172

    /** Within this much of its full mark the gauge counts as pinned (server: CLUSTER_PIN_MARGIN_L). */
    private const val DASH_PIN_MARGIN_L = 1.0
    private const val UK_GAL_TO_US_GAL = 1.20095
    private const val KM_TO_MI = 0.621371

    /** An mpg outside this band is a data fault, not a basis. */
    private val PLAUSIBLE_MPG = 5.0..80.0

    /**
     * Tank size in US gallons. `tank1_capacity` is what the user typed into
     * Fuelio, in the vehicle's `fuel_unit` (0 = L, 1 = US gal, 2 = UK gal);
     * `tank_capacity_l` is the estimator's litres and the fallback.
     */
    fun tankUsGallons(tank1Capacity: Double?, fuelUnit: Int?, tankCapacityL: Double?): Double? {
        tank1Capacity?.takeIf { it > 0 }?.let { t ->
            return when (fuelUnit) {
                0 -> t * L_TO_US_GAL
                2 -> t * UK_GAL_TO_US_GAL
                else -> t
            }
        }
        return tankCapacityL?.takeIf { it > 0 }?.let { it * L_TO_US_GAL }
    }

    /**
     * The litres shown as 100 %: where the car's own gauge reads full
     * (69.5 L in the Pilot's 73.8 L tank), else the tank size. For percent
     * only; gallons and range use the real quantity.
     */
    fun fullMarkL(v: VehicleDto): Double? =
        v.fuelFullL?.takeIf { it > 0 } ?: v.tankCapacityL?.takeIf { it > 0 }

    /**
     * Fuel state from a vehicle row: the hybrid estimator when it has been
     * seeded, else the smoothed sensor reading from `latest.fuel_level`.
     */
    fun fuelSnapshot(v: VehicleDto): FuelSnapshot {
        val tankGal = tankUsGallons(v.tank1Capacity, v.fuelUnit, v.tankCapacityL)
        val estimateL = v.fuelLevelEstimateL
        val tankL = v.tankCapacityL?.takeIf { it > 0 }
        // 1) The server's display pick (cluster or estimate) — rendered as
        //    given, never re-derived here (web parity).
        val displayL = v.fuelDisplayL
        val displaySource = when (v.fuelDisplaySource) {
            "cluster" -> FuelSource.Cluster
            "estimate" -> FuelSource.Estimate
            else -> null
        }
        if (displayL != null && displaySource != null) {
            return FuelSnapshot(
                pct = fullMarkL(v)?.let { (displayL / it * 100.0).coerceIn(0.0, 100.0) },
                usGallons = (displayL * L_TO_US_GAL).coerceAtLeast(0.0),
                tankUsGallons = tankGal,
                readingAtMs = v.fuelDisplayAt?.let(::isoToMs),
                isEstimate = true,
                source = displaySource,
            )
        }
        // 2) Older server (no fuel_display_*): the estimator as before.
        // 3) Nothing server-picked: the raw-sensor path.
        if (estimateL != null && tankL != null) {
            return FuelSnapshot(
                pct = (estimateL / (fullMarkL(v) ?: tankL) * 100.0).coerceIn(0.0, 100.0),
                usGallons = (estimateL * L_TO_US_GAL).coerceAtLeast(0.0),
                tankUsGallons = tankGal,
                readingAtMs = v.fuelLevelEstimateUpdatedAt?.let(::isoToMs),
                isEstimate = true,
            )
        }
        val sensor = v.latest["fuel_level"]
        val pct = sensor?.valueNum?.coerceIn(0.0, 100.0)
        return FuelSnapshot(
            pct = pct,
            usGallons = if (pct != null && tankGal != null) tankGal * pct / 100.0 else null,
            tankUsGallons = tankGal,
            readingAtMs = sensor?.time?.let(::isoToMs),
        )
    }

    /**
     * [fuelSnapshot] with this phone's own newest dash reading ([dash]) laid
     * over it. The phone may hold hours of driving the server has not been
     * sent (Local-only), so the newer of the two wins. The exceptions are the
     * server's own (`services/fuel_state.py`, fuel_display): a value outside
     * the tank is a bad decode, and a gauge resting at its full mark can't
     * contradict a higher figure from a fill-up.
     */
    fun fuelSnapshot(v: VehicleDto, dash: DashFuel?): FuelSnapshot {
        val server = fuelSnapshot(v)
        if (dash == null) return server
        if (server.readingAtMs != null && dash.atMs <= server.readingAtMs) return server
        val tankL = v.tankCapacityL?.takeIf { it > 0 }
        if (dash.liters < 0.0 || (tankL != null && dash.liters > tankL * 1.05)) return server
        val gal = dash.liters * L_TO_US_GAL
        // A full mark equal to the tank size is the fallback, not a known ceiling.
        val ceilingL = v.fuelFullL?.takeIf { it > 0 && (tankL == null || it < tankL) }
        val pinned = ceilingL != null && dash.liters >= ceilingL - DASH_PIN_MARGIN_L
        if (pinned && server.isEstimate && (server.usGallons ?: 0.0) > gal) return server
        return FuelSnapshot(
            pct = fullMarkL(v)?.let { (dash.liters / it * 100.0).coerceIn(0.0, 100.0) } ?: server.pct,
            usGallons = gal,
            tankUsGallons = server.tankUsGallons,
            readingAtMs = dash.atMs,
            isEstimate = true,
            source = FuelSource.Cluster,
        )
    }

    /**
     * Overlay a live BLE fuel_level sample. Only on the sensor path and only
     * when it is newer — the estimator is deliberately stable between
     * events and a live slosh reading must not jostle it (Home parity).
     */
    fun withLiveLevel(s: FuelSnapshot, livePct: Double?, liveAtMs: Long?): FuelSnapshot {
        if (s.isEstimate || livePct == null || liveAtMs == null) return s
        if (s.readingAtMs != null && liveAtMs <= s.readingAtMs) return s
        val pct = livePct.coerceIn(0.0, 100.0)
        return s.copy(
            pct = pct,
            usGallons = s.tankUsGallons?.let { it * pct / 100.0 } ?: s.usGallons,
            readingAtMs = liveAtMs,
        )
    }

    /**
     * mpg over the trips in the last [BASIS_WINDOW_DAYS] days that measured
     * fuel: total distance over total fuel, so a long trip weighs what it
     * burned rather than counting the same as a driveway shuffle. Null below
     * [MIN_BASIS_MILES] of measured driving or outside a plausible band.
     */
    fun tripBasisMpg(trips: List<TripDto>, nowMs: Long): Double? {
        val cutoff = nowMs - BASIS_WINDOW_DAYS * 86_400_000L
        var km = 0.0
        var litres = 0.0
        var n = 0
        for (t in trips) {
            val d = t.distanceKm ?: continue
            val f = t.fuelUsedL ?: continue
            if (d <= 0.0 || f <= 0.0) continue
            val at = isoToMs(t.startedAt) ?: continue
            if (at < cutoff || at > nowMs + 60_000L) continue
            km += d
            litres += f
            n++
        }
        if (n < 2 || km * KM_TO_MI < MIN_BASIS_MILES || litres <= 0.0) return null
        val mpg = (km * KM_TO_MI) / (litres * L_TO_US_GAL)
        return mpg.takeIf { it in PLAUSIBLE_MPG }
    }

    /** Mean of the last [FILLUP_BASIS_COUNT] full, unbroken-chain fillup MPGs. */
    fun fillupBasisMpg(fillups: List<FillupDto>): Double? {
        val recent = fillups
            .sortedByDescending { it.fillupDate }
            .filter { it.isFull && !it.isMissed }
            .mapNotNull { f -> (f.mpg ?: f.mpgReported)?.takeIf { it in PLAUSIBLE_MPG } }
            .take(FILLUP_BASIS_COUNT)
        return if (recent.isEmpty()) null else recent.average()
    }

    fun basis(trips: List<TripDto>?, fillups: List<FillupDto>?, nowMs: Long): RangeBasis? {
        trips?.let { tripBasisMpg(it, nowMs) }?.let { return RangeBasis(it, RangeBasisSource.RecentTrips) }
        fillups?.let { fillupBasisMpg(it) }?.let { return RangeBasis(it, RangeBasisSource.RecentFillups) }
        return null
    }

    fun estimate(fuel: FuelSnapshot, basis: RangeBasis?): RangeEstimate {
        val gal = fuel.usGallons
        val range = if (gal != null && basis != null) gal * basis.mpg else null
        return RangeEstimate(fuel = fuel, basis = basis, rangeMi = range)
    }

    /** Range from a raw percentage — for the car tile and the widget, which
     *  only have the live gauge reading and a cached basis. */
    fun rangeFromPct(pct: Double?, tankUsGallons: Double?, mpg: Double?): Double? {
        if (pct == null || tankUsGallons == null || mpg == null) return null
        return tankUsGallons * pct.coerceIn(0.0, 100.0) / 100.0 * mpg
    }

    private fun isoToMs(iso: String): Long? =
        runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
}
