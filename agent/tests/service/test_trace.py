import asyncio
import logging
from uuid import UUID

import httpx
import pytest
from fastapi import FastAPI
from fastapi.responses import StreamingResponse

from core.trace import TRACE_HEADER, TraceIdFilter, TraceIdMiddleware, trace_headers, trace_id


@pytest.mark.asyncio
async def test_concurrent_streams_keep_their_request_id_in_headers_and_logs():
    app = FastAPI()
    app.add_middleware(TraceIdMiddleware)

    @app.get("/stream")
    async def stream():
        async def generate():
            assert trace_headers() == {TRACE_HEADER: trace_id.get()}
            await asyncio.sleep(0)
            record = logging.LogRecord("test", logging.INFO, "", 0, "stream", (), None)
            assert TraceIdFilter().filter(record)
            yield record.trace_id

        return StreamingResponse(generate())

    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
        ids = ["First-trace_1", "x" * 64]
        responses = await asyncio.gather(*[
            client.get("/stream", headers={TRACE_HEADER: request_id}) for request_id in ids
        ])
        assert [(response.headers[TRACE_HEADER], response.text) for response in responses] == [
            (request_id, request_id) for request_id in ids
        ]

    assert trace_headers() == {}
    record = logging.LogRecord("test", logging.INFO, "", 0, "outside", (), None)
    assert TraceIdFilter().filter(record)
    assert record.trace_id == "-"


@pytest.mark.asyncio
@pytest.mark.parametrize("incoming", [None, b"", b"bad id", b"bad\r\nid", b"\xff", b"x" * 65])
async def test_missing_or_invalid_id_is_replaced_with_a_uuid(incoming):
    app = FastAPI()
    app.add_middleware(TraceIdMiddleware)

    @app.get("/")
    async def echo():
        return {"trace_id": trace_id.get()}

    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
        headers = [] if incoming is None else [(TRACE_HEADER.encode(), incoming)]
        response = await client.get("/", headers=headers)

    generated = response.headers[TRACE_HEADER]
    assert str(UUID(generated)) == generated == response.json()["trace_id"]
    assert trace_headers() == {}


@pytest.mark.asyncio
async def test_context_is_reset_after_a_request_error():
    async def fail(_scope, _receive, _send):
        assert trace_id.get() == "failing-request"
        raise RuntimeError("test failure")

    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=TraceIdMiddleware(fail)), base_url="http://test"
    ) as client:
        with pytest.raises(RuntimeError, match="test failure"):
            await client.get("/", headers={TRACE_HEADER: "failing-request"})

    assert trace_headers() == {}
