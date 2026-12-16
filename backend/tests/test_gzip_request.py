"""GzipRequestMiddleware: gzip request bodies are inflated before routes."""

from __future__ import annotations

import gzip
import json

from fastapi import FastAPI, Request
from fastapi.testclient import TestClient

from pitstop.gzip_request import GzipRequestMiddleware


def _client(max_inflated: int = 1024 * 1024) -> TestClient:
    app = FastAPI()
    app.add_middleware(GzipRequestMiddleware, max_inflated=max_inflated)

    @app.post("/echo")
    async def echo(request: Request) -> dict:
        return {
            "body": await request.json(),
            "encoding": request.headers.get("content-encoding"),
            "length": request.headers.get("content-length"),
        }

    return TestClient(app)


def test_gzip_body_is_inflated() -> None:
    raw = json.dumps({"frames": list(range(500))}).encode()
    r = _client().post(
        "/echo",
        content=gzip.compress(raw),
        headers={"content-encoding": "gzip", "content-type": "application/json"},
    )
    assert r.status_code == 200
    assert r.json()["body"]["frames"][-1] == 499
    assert r.json()["encoding"] is None
    assert r.json()["length"] == str(len(raw))


def test_plain_body_passes_through() -> None:
    r = _client().post("/echo", json={"a": 1})
    assert r.status_code == 200
    assert r.json()["body"] == {"a": 1}


def test_invalid_gzip_is_400() -> None:
    r = _client().post(
        "/echo", content=b"not gzip", headers={"content-encoding": "gzip"}
    )
    assert r.status_code == 400


def test_oversized_inflation_is_413() -> None:
    bomb = gzip.compress(b"0" * 10_000)
    r = _client(max_inflated=1_000).post(
        "/echo", content=bomb, headers={"content-encoding": "gzip"}
    )
    assert r.status_code == 413
