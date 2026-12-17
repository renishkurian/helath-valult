"""Gzip for JSON/HTML API responses, without touching streams or binary files.

Starlette's GZipMiddleware (0.38) also compresses streamed responses, which
holds back Server-Sent Events until the gzip buffer fills, and it re-compresses
images / encrypted downloads for no gain. This only compresses text-like content
types (never text/event-stream) and leaves everything else byte-for-byte. List endpoints shrink
5-10x, which matters over a Cloudflare tunnel or mobile data to a Pi.
"""
from __future__ import annotations

import gzip

from starlette.datastructures import Headers, MutableHeaders
from starlette.types import ASGIApp, Message, Receive, Scope, Send

_COMPRESSIBLE = (
    "application/json",
    "text/html",
    "text/plain",
    "text/css",
    "text/csv",
    "application/javascript",
    "text/javascript",
    "application/manifest+json",
    "image/svg+xml",
)


class JsonGZipMiddleware:
    def __init__(
        self,
        app: ASGIApp,
        minimum_size: int = 1024,
        compresslevel: int = 5,
        max_buffer: int = 16 * 1024 * 1024,
    ) -> None:
        self.app = app
        self.max_buffer = max_buffer
        self.minimum_size = minimum_size
        self.compresslevel = compresslevel

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or "gzip" not in Headers(scope=scope).get("accept-encoding", ""):
            await self.app(scope, receive, send)
            return

        start: Message | None = None
        passthrough = False
        sent_start = False
        chunks: list[bytes] = []
        buffered = 0

        async def flush_uncompressed(final: Message) -> None:
            nonlocal passthrough, sent_start
            passthrough = True
            sent_start = True
            await send(start)
            if chunks:
                await send({"type": "http.response.body", "body": b"".join(chunks), "more_body": True})
                chunks.clear()
            await send(final)

        async def wrapped_send(message: Message) -> None:
            nonlocal start, passthrough, sent_start, buffered
            if message["type"] == "http.response.start":
                headers = Headers(raw=message["headers"])
                ctype = headers.get("content-type", "").split(";")[0].strip().lower()
                if headers.get("content-encoding") or ctype not in _COMPRESSIBLE:
                    # SSE (text/event-stream), files, images: never touched.
                    passthrough = True
                    sent_start = True
                    await send(message)
                else:
                    start = message  # decide once the whole body is in
                return
            if message["type"] != "http.response.body" or passthrough:
                await send(message)
                return

            assert start is not None
            # Bodies arrive in chunks even for plain JSON, because
            # BaseHTTPMiddleware re-streams every response. Text bodies are
            # already fully in memory there, so collect them, up to a cap.
            body: bytes = message.get("body", b"")
            chunks.append(body)
            buffered += len(body)
            if message.get("more_body", False):
                if buffered > self.max_buffer:
                    await flush_uncompressed({"type": "http.response.body", "body": b"", "more_body": True})
                return
            body = b"".join(chunks)
            chunks.clear()
            headers = MutableHeaders(raw=start["headers"])
            if len(body) >= self.minimum_size:
                body = gzip.compress(body, compresslevel=self.compresslevel)
                headers["Content-Encoding"] = "gzip"
                headers["Content-Length"] = str(len(body))
                headers.add_vary_header("Accept-Encoding")
            sent_start = True
            await send(start)
            await send({"type": "http.response.body", "body": body, "more_body": False})

        await self.app(scope, receive, wrapped_send)
        if start is not None and not sent_start:
            await send(start)
            await send({"type": "http.response.body", "body": b"".join(chunks), "more_body": False})
