"""WiCAN byte-layout guard. Same vectors as the phone's WicanLayoutGuardTest."""

from __future__ import annotations

from pitstop.workers.wican_layout import CUSTOM_METRICS, WicanLayoutGuard

# The 2026-12-23 17:37:44 snapshot, and a good one from 2026-11-24.
SHIFTED = {"engine_rpm": 1100.0, "gear_position": 0.0, "atf_temp": -37.0,
           "active_cylinders": 0.0, "odometer_dash": 0.0, "fuel_level_l": 0.34}
GOOD = {"engine_rpm": 900.0, "gear_position": 0.0, "atf_temp": 12.0,
        "active_cylinders": 6.0, "odometer_dash": 81069.0, "fuel_level_l": 55.2}


def test_shifted_snapshot_is_rejected_and_good_one_passes() -> None:
    g = WicanLayoutGuard()
    assert g.shifted("v", SHIFTED)
    assert not g.shifted("v", GOOD)


def test_first_partial_snapshot_is_judged_by_the_atf_alone() -> None:
    assert WicanLayoutGuard().shifted("v", {"atf_temp": -36.0, "gear_position": 0.0})


def test_verdict_holds_for_a_snapshot_with_nothing_to_check() -> None:
    g = WicanLayoutGuard()
    assert g.shifted("v", SHIFTED)
    assert g.shifted("v", {"fuel_level_l": 0.34})
    assert not g.shifted("other", {"fuel_level_l": 40.0})


def test_one_impossible_reading_is_enough() -> None:
    assert WicanLayoutGuard().shifted("v", {**GOOD, "odometer_dash": 0.0})


def test_profiles_without_the_checked_readings_are_untouched() -> None:
    assert not WicanLayoutGuard().shifted("v", {"engine_rpm": 800.0, "intake_air_temp": 20.0})


def test_standard_readings_are_never_in_the_dropped_set() -> None:
    standard = {"engine_rpm", "vehicle_speed", "coolant_temp", "fuel_level", "odometer"}
    assert not CUSTOM_METRICS & standard
