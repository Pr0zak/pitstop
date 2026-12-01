package com.pitstop.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Data-visualisation colours: chart series, the speed-bucket ramp and the
 * heatmap legends. These are NOT theme roles — a chart line has to stay the
 * same hue in every theme so the legend chip and the line keep matching —
 * but they live here, beside the theme, so no screen carries its own hex.
 *
 * Values match the web frontend's chart palette so a trip reads the same on
 * both clients.
 */
object ChartPalette {
    // ── Trip timeline series ────────────────────────────────────────
    val speed = Color(0xFF2F81F7)
    val rpm = Color(0xFFF59E0B)
    val load = Color(0xFFEAB308)
    val coolant = Color(0xFFEF4444)
    val fuel = Color(0xFF22C55E)
    val throttle = Color(0xFF14B8A6)
    val intake = Color(0xFF94A3B8)
    val maf = Color(0xFF06B6D4)
    val map = Color(0xFFA78BFA)
    val battery = Color(0xFFF472B6)
    val fuelRate = Color(0xFFF97316)
    val exhaust = Color(0xFFA3E635)
    val catB1 = Color(0xFFFB7185)
    val catB2 = Color(0xFFE879F9)
    val cmdAfr = Color(0xFF38BDF8)
    val o2 = Color(0xFF818CF8)
    val fuelRail = Color(0xFF34D399)
    val odometer = Color(0xFF8B949E)
    val brake = Color(0xFFEF4444)
    // Added for web parity (TripDetailView TRIP_SERIES strokes).
    val accel = Color(0xFFFB923C)
    val atf = Color(0xFFFBBF24)
    val gear = Color(0xFF818CF8)
    val cylinders = Color(0xFF4ADE80)
    /** One per cylinder 1..6, a pastel ramp so six lines stay apart. */
    val misfire = listOf(
        Color(0xFFFDA4AF), Color(0xFFFDBA74), Color(0xFFFDE047),
        Color(0xFF86EFAC), Color(0xFF93C5FD), Color(0xFFC4B5FD),
    )
    val dashFuel = Color(0xFFFDBA74)
    val outside = Color(0xFF67E8F9)
    val stftB1 = Color(0xFF34D399)
    val stftB2 = Color(0xFFA7F3D0)
    val ltftB1 = Color(0xFFF9A8D4)
    val ltftB2 = Color(0xFFFBCFE8)
    val evapPurge = Color(0xFFBEF264)

    /** Single-series accent for stat-strip bars / sparklines. */
    val accent = Color(0xFFF97316)

    /** Empty-day stub in the 14-day distance bars. */
    val idleBar = Color(0xFF3A3F47)

    // ── Speed buckets (2 / 22 / 55 mph cutoffs, shared with web) ────
    // Same hex as SPEED_COLOR_* in TripDetailHelpers.kt and the web's
    // speedColor. Mid-tone on purpose so one set reads on both the dark
    // and light map styles — no per-theme variants.
    val speedStop = Color(0xFF8A909B)
    val speedCity = Color(0xFF4D9DE0)
    val speedSuburb = Color(0xFFE8B33C)
    val speedHighway = Color(0xFFFF5B3A)

    /** Stopped, City, Suburban, Highway — legend order. */
    val speedBuckets = listOf(speedStop, speedCity, speedSuburb, speedHighway)

    // ── Heatmap legends ─────────────────────────────────────────────
    /** Visit-count ramp: 1×, 3, 8, 20, 50, 50+. */
    val density = listOf(
        Color(0xFF475569), Color(0xFF06B6D4), Color(0xFF22C55E),
        Color(0xFFEAB308), Color(0xFFF97316), Color(0xFFEF4444),
    )
}
