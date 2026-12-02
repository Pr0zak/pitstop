package com.pitstop.ui.theme

import androidx.compose.ui.graphics.Color
import com.pitstop.domain.VehicleSignals

/**
 * The four tire-corner colours, shared by every tire chart on the phone and
 * matching the web's Tires charts: FL blue, FR orange, RL green, RR magenta.
 */
internal val TIRE_CORNER_COLOR_BY_CORNER: Map<VehicleSignals.Corner, Color> = mapOf(
    VehicleSignals.Corner.FL to Color(0xFF2F81F7),
    VehicleSignals.Corner.FR to Color(0xFFF97316),
    VehicleSignals.Corner.RL to Color(0xFF3FB950),
    VehicleSignals.Corner.RR to Color(0xFFD946EF),
)

/** The same colours keyed by series name ("FL", "FR", "RL", "RR"). */
internal val TIRE_CORNER_COLORS: Map<String, Color> =
    TIRE_CORNER_COLOR_BY_CORNER.mapKeys { it.key.label }
