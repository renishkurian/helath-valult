"""JsonGZipMiddleware: compress JSON, never SSE / binary / tiny bodies."""
import gzip

from fastapi import FastAPI
from fastapi.responses import JSONResponse, Response, StreamingResponse
from fastapi.testclient import TestClient
from starlette.middleware.base import BaseHTTPMiddleware

from app.compression import JsonGZipMiddleware


def _app() -> FastAPI:
    app = FastAPI()

    @app.get("/big")
    def big():
        return JSONResponse({"rows": ["same text again"] * 500})

    @app.get("/tiny")
    def tiny():
        return {"ok": True}

    @app.get("/events")
    def events():
        def gen():
            for i in range(3):
                yield f"data: {i}\n\n"
        return StreamingResponse(gen(), media_type="text/event-stream")

    @app.get("/file")
    def file():
        return Response(b"\x89PNG" + b"\x00" * 5000, media_type="image/png")

    # Same shape as main.py: a BaseHTTPMiddleware re-streams every response.
    class Passthrough(BaseHTTPMiddleware):
        async def dispatch(self, request, call_next):
            return await call_next(request)

    app.add_middleware(Passthrough)
    app.add_middleware(JsonGZipMiddleware, minimum_size=1024)
    return app


client = TestClient(_app())
GZ = {"Accept-Encoding": "gzip"}


def _raw(path: str, headers: dict) -> tuple[bytes, dict]:
    with client.stream("GET", path, headers=headers) as r:
        return b"".join(r.iter_raw()), dict(r.headers)


def test_large_json_is_gzipped_through_basehttpmiddleware():
    raw, headers = _raw("/big", GZ)
    assert headers.get("content-encoding") == "gzip"
    assert int(headers["content-length"]) == len(raw)
    assert b"same text again" in gzip.decompress(raw)
    assert "accept-encoding" in headers.get("vary", "").lower()


def test_no_gzip_without_accept_encoding():
    raw, headers = _raw("/big", {"Accept-Encoding": "identity"})
    assert "content-encoding" not in headers
    assert raw.startswith(b'{"rows"')


def test_small_json_left_alone():
    raw, headers = _raw("/tiny", GZ)
    assert "content-encoding" not in headers
    assert raw == b'{"ok":true}'


def test_sse_and_binary_pass_through_untouched():
    raw, headers = _raw("/events", GZ)
    assert "content-encoding" not in headers
    assert raw == b"data: 0\n\ndata: 1\n\ndata: 2\n\n"
    raw, headers = _raw("/file", GZ)
    assert "content-encoding" not in headers
    assert raw.startswith(b"\x89PNG") and len(raw) == 5004
