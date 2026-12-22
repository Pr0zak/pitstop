"""Pure unit tests for the recomputed-MPG function.

The expectation set in Task #16: F, P, F, P, P, F should produce 3 MPG values
(one per full fillup), with the partial-fill volumes rolled into the next
full's denominator.
"""

from __future__ import annotations

from datetime import datetime, timedelta
from uuid import uuid4

from pitstop.api.fillups import compute_recomputed_mpg


def _row(idx: int, days: int, odo: float, vol: float, full: bool) -> dict:
    return {
        "id": uuid4(),
        "fillup_date": datetime(2024, 1, 1) + timedelta(days=days),
        "odo": odo,
        "fuel_volume": vol,
        "is_full": full,
    }


def test_partial_fills_rolled_forward() -> None:
    # F  (10000 mi, 12 gal)        — first full, no MPG (no prior anchor)
    # P  (10300 mi, 5 gal)          — no MPG; volume rolls forward
    # F  (10600 mi, 7 gal)          — MPG = (10600-10000) / (5+7) = 50.0
    # P  (10900 mi, 6 gal)          — None
    # P  (11200 mi, 6 gal)          — None
    # F  (11500 mi, 13 gal)         — MPG = (11500-10600) / (6+6+13) = 36.0
    rows = [
        _row(1, 0,  10000, 12, full=True),
        _row(2, 5,  10300,  5, full=False),
        _row(3, 10, 10600,  7, full=True),
        _row(4, 15, 10900,  6, full=False),
        _row(5, 20, 11200,  6, full=False),
        _row(6, 25, 11500, 13, full=True),
    ]
    out = compute_recomputed_mpg(rows)

    full_rows_in_order = [r for r in rows if r["is_full"]]
    # First full: None (no anchor before).
    assert out[full_rows_in_order[0]["id"]] is None
    # Second full: distance 600 over rolled-up 12 gal.
    assert out[full_rows_in_order[1]["id"]] == 50.0
    # Third full: distance 900 over rolled-up 25 gal.
    assert out[full_rows_in_order[2]["id"]] == 36.0
    # Partials all None.
    for r in rows:
        if not r["is_full"]:
            assert out[r["id"]] is None


def test_only_partials_no_mpg() -> None:
    rows = [
        _row(1, 0, 10000, 5, full=False),
        _row(2, 5, 10100, 5, full=False),
    ]
    out = compute_recomputed_mpg(rows)
    assert all(v is None for v in out.values())


def test_negative_distance_is_dropped() -> None:
    # If the user enters a backward odo (data entry error), don't produce a
    # bogus value — drop to None.
    rows = [
        _row(1, 0,  10000, 10, full=True),
        _row(2, 5,   9800,  8, full=True),  # odo went down
    ]
    out = compute_recomputed_mpg(rows)
    rows_full = [r for r in rows if r["is_full"]]
    assert out[rows_full[0]["id"]] is None
    assert out[rows_full[1]["id"]] is None


def test_missed_partial_is_not_a_baseline() -> None:
    rows = [
        _row(1, 0, 10000, 12, full=True),
        _row(2, 5, 10300, 5, full=False) | {"is_missed": True},
        _row(3, 10, 10400, 14, full=True),
        _row(4, 15, 10700, 15, full=True),
    ]
    out = compute_recomputed_mpg(rows)
    # The tank level after a partial fill is unknown, so the next full fill
    # has no MPG; the one after it does.
    assert out[rows[2]["id"]] is None
    assert out[rows[3]["id"]] == 20.0


def test_mpg_by_grade_with_alternating_grades() -> None:
    from pitstop.api.analytics import mpg_by_burned_grade

    # A steady 20 mpg car alternating two grades.
    rows = [
        _row(i, i * 5, 10000 + 300 * i, 15, full=True) | {"fuel_type": 100 + 2 * (i % 2)}
        for i in range(6)
    ]
    out = mpg_by_burned_grade(rows)
    assert out == {100: [20.0, 20.0, 20.0], 102: [20.0, 20.0]}


def test_mpg_by_grade_skips_mixed_and_unknown_tanks() -> None:
    from pitstop.api.analytics import mpg_by_burned_grade

    rows = [
        _row(1, 0, 10000, 15, full=True) | {"fuel_type": 100},
        _row(2, 5, 10100, 5, full=False) | {"fuel_type": 102},  # mixes the tank
        _row(3, 10, 10300, 10, full=True) | {"fuel_type": None},  # unknown grade
        _row(4, 15, 10600, 15, full=True) | {"fuel_type": 100},
        _row(5, 20, 10900, 15, full=True) | {"fuel_type": 102},
    ]
    assert mpg_by_burned_grade(rows) == {100: [20.0]}
