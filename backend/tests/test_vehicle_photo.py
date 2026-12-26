"""The optional vehicle photo: found only with a valid layout beside it."""

from __future__ import annotations

import json

import pytest

from pitstop.api import vehicle_photo as vp

WHEEL = {"tread": [0.5, 0.7, 0.07, 0.2], "rim": [0.54, 0.7, 0.05, 0.17]}
LAYOUT = {"faces": "left", "front": WHEEL, "rear": WHEEL, "hood": [0.16, 0.35]}


@pytest.fixture
def photos(tmp_path, monkeypatch):
    monkeypatch.setattr(vp.settings, "car_photos_dir", str(tmp_path))
    return tmp_path


def test_needs_both_files(photos) -> None:
    assert vp._read_layout("car") is None
    (photos / "car.png").write_bytes(b"png")
    assert vp._read_layout("car") is None
    (photos / "car.json").write_text(json.dumps(LAYOUT))
    out = vp._read_layout("car")
    assert out is not None
    assert out.faces == "left"
    assert out.far_front == []


def test_version_follows_either_file(photos) -> None:
    (photos / "car.png").write_bytes(b"one")
    (photos / "car.json").write_text(json.dumps(LAYOUT))
    first = vp._read_layout("car").version
    assert vp._read_layout("car").version == first
    (photos / "car.png").write_bytes(b"two")
    second = vp._read_layout("car").version
    (photos / "car.json").write_text(json.dumps({**LAYOUT, "faces": "right"}))
    assert len({first, second, vp._read_layout("car").version}) == 3


@pytest.mark.parametrize("bad", ["not json", "[]", json.dumps({**LAYOUT, "hood": [2, 0]})])
def test_bad_layout_is_no_photo(photos, bad) -> None:
    (photos / "car.png").write_bytes(b"png")
    (photos / "car.json").write_text(bad)
    assert vp._read_layout("car") is None


def test_slug_cannot_leave_the_folder(photos) -> None:
    inner = photos / "in"
    inner.mkdir()
    vp.settings.car_photos_dir = str(inner)
    (photos / "car.png").write_bytes(b"png")
    (photos / "car.json").write_text(json.dumps(LAYOUT))
    assert vp._find("../car") is None
    assert vp._find("") is None


def test_endpoints_need_the_query_token() -> None:
    for route in vp.router.routes:
        assert vp.require_query_token in [d.call for d in route.dependant.dependencies]
