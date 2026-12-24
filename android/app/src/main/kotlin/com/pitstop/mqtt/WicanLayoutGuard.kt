package com.pitstop.mqtt

/**
 * Rejects the WiCAN's custom readings when it decodes the wrong bytes.
 *
 * Firmware 6.0.0-beta.15 renumbered the bytes a custom AutoPID row addresses,
 * and rows written for beta.2 kept publishing values from the wrong place:
 * dash odometer 0, 0 cylinders, ATF -38 °C, misfire counts in the thousands
 * (Live screen, 2026-12-23). Each value alone can look possible, so the whole
 * set is judged by the readings that cannot be. The verdict holds until a
 * snapshot arrives whose checked readings are all possible, because the WiCAN
 * fills its snapshot in over a second or two.
 *
 * Mirrors the backend's `workers/wican_layout.py`.
 */
class WicanLayoutGuard {
    private var shifted = false

    /** True when this snapshot's [CUSTOM_METRICS] must be dropped. */
    @Synchronized
    fun shifted(readings: Map<String, Double>): Boolean {
        val checked = CHECKS.mapNotNull { (metric, range) -> readings[metric]?.let { it in range } }
        if (checked.isNotEmpty()) shifted = !checked.all { it }
        return shifted
    }

    companion object {
        /** Everything the WiCAN reads through a custom row on this profile. */
        val CUSTOM_METRICS: Set<String> = buildSet {
            addAll(
                listOf(
                    "gear_position", "atf_temp", "active_cylinders", "odometer_dash",
                    "fuel_level_l", "ambient_air_temp_f", "oil_life_pct", "brake_pressure",
                    "intake_air_temp", "engine_fuel_rate", "engine_exhaust_flow",
                ),
            )
            for (corner in listOf("fl", "fr", "rl", "rr")) {
                add("tire_pressure_$corner")
                add("tire_temp_$corner")
            }
            for (n in 1..6) add("misfire_count_$n")
        }

        private val CHECKS: Map<String, ClosedFloatingPointRange<Double>> = mapOf(
            "odometer_dash" to 1.0..1_000_000.0,
            "active_cylinders" to 1.0..6.0,
            "atf_temp" to -34.0..215.0,
        )
    }
}
