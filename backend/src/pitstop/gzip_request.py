"""Accept gzip-compressed request bodies (`Content-Encoding: gzip`).

The phone gzips drive uploads: a long drive is a 2 MB JSON body, which
stalled past the client's timeout over cellular through the subnet
router (2026-12-15). JSON of this shape shrinks to roughly a tenth.

This is a plain ASGI middleware so every route sees an ordinary JSON
body and needs no change. It reads the whole compressed body, inflates
it with a hard cap on the inflated size (a small gzip body can expand
to gigabytes), and replays it downstream with the `Content-Encoding`
header removed and `Content-Length` corrected. Requests without that
header pass through untouched.
"""

from __future__ import annotations

import zlib
from typing import Any

# Largest inflated body accepted. The biggest real drive so far is about
# 2 MB of JSON; this leaves ample room while refusing a gzip bomb.
MAX_INFLATED_BYTES = 64 * 1024 * 1024


class GzipRequestMiddleware:
    def __init__(self, app: Any, max_inflated: int = MAX_INFLATED_BYTES) -> None:
        self.app = app
        self.max_inflated = max_inflated

    async def __call__(self, scope: dict, receive: Any, send: Any) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        headers = scope.get("headers") or []
        encoding = b""
        for name, value in headers:
            if name == b"content-encoding":
                encoding = value.strip().lower()
                break
        if encoding != b"gzip":
            await self.app(scope, receive, send)
            return

        compressed = bytearray()
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            compressed += message.get("body", b"")
            if not message.get("more_body", False):
                break

        try:
            # wbits 16+MAX_WBITS = expect a gzip header and trailer.
            inflater = zlib.decompressobj(16 + zlib.MAX_WBITS)
            body = inflater.decompress(bytes(compressed), self.max_inflated + 1)
            if len(body) > self.max_inflated or inflater.unconsumed_tail:
                await _plain(send, 413, b"inflated request body too large")
                return
            if not inflater.eof:
                await _plain(send, 400, b"truncated gzip request body")
                return
        except zlib.error:
            await _plain(send, 400, b"invalid gzip request body")
            return

        new_headers = [
            (n, v)
            for n, v in headers
            if n not in (b"content-encoding", b"content-length")
        ]
        new_headers.append((b"content-length", str(len(body)).encode()))
        scope = dict(scope, headers=new_headers)

        sent = False

        async def replay() -> dict:
            nonlocal sent
            if not sent:
                sent = True
                return {"type": "http.request", "body": body, "more_body": False}
            return await receive()

        await self.app(scope, replay, send)


async def _plain(send: Any, status: int, text: bytes) -> None:
    await send(
        {
            "type": "http.response.start",
            "status": status,
            "headers": [
                (b"content-type", b"text/plain; charset=utf-8"),
                (b"content-length", str(len(text)).encode()),
            ],
        }
    )
    await send({"type": "http.response.body", "body": text})
