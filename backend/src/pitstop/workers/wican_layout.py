"""Reject the WiCAN's custom readings when it decodes the wrong bytes.

Firmware 6.0.0-beta.15 renumbered the bytes a custom AutoPID row addresses:
``B0`` became the first byte after the CAN id, so every frame's ISO-TP
counter byte is now counted. Rows written for beta.2 kept publishing, one or
more bytes off: gear 0, ATF -38 C, 0 of 6 cylinders, dash odometer 0,
0.34 L of fuel, and misfire counts in the thousands (2026-11-30 to
2026-12-23). Each value alone can look possible, so the whole set is judged
by the readings that cannot be: a dash odometer of 0, a cylinder count
outside 1-6, or an ATF temperature no running car has.

The verdict holds until a snapshot arrives whose checked readings are all
possible, because the WiCAN fills its snapshot in over a second or two.
Mirrors the phone's ``WicanLayoutGuard``.
"""

from __future__ import annotations

from collections.abc import Hashable, Mapping

# Everything the WiCAN reads through a custom row on this profile.
CUSTOM_METRICS: frozenset[str] = frozenset({
    "gear_position", "atf_temp", "active_cylinders", "odometer_dash",
    "fuel_level_l", "ambient_air_temp_f", "oil_life_pct", "brake_pressure",
    "intake_air_temp", "engine_fuel_rate", "engine_exhaust_flow",
    *(f"tire_{kind}_{corner}" for kind in ("pressure", "temp")
      for corner in ("fl", "fr", "rl", "rr")),
    *(f"misfire_count_{n}" for n in range(1, 7)),
})

# Metric -> lowest and highest possible reading. A shifted ATF byte is the
# frame counter's neighbour, 2-5 raw, which decodes to -38..-35.
_CHECKS: dict[str, tuple[float, float]] = {
    "odometer_dash": (1.0, 1_000_000.0),
    "active_cylinders": (1.0, 6.0),
    "atf_temp": (-34.0, 215.0),
}


class WicanLayoutGuard:
    def __init__(self) -> None:
        self._shifted: set[Hashable] = set()

    def shifted(self, vehicle: Hashable, readings: Mapping[str, float | None]) -> bool:
        """True when this snapshot's :data:`CUSTOM_METRICS` must be dropped."""
        checked = [
            lo <= value <= hi
            for metric, (lo, hi) in _CHECKS.items()
            if (value := readings.get(metric)) is not None
        ]
        if checked:
            if all(checked):
                self._shifted.discard(vehicle)
            else:
                self._shifted.add(vehicle)
        return vehicle in self._shifted
