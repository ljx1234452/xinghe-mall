"""Correlate HTTP and streaming requests across the mall services."""

import logging
import re
from contextvars import ContextVar
from copy import deepcopy
from uuid import uuid4

from starlette.datastructures import Headers, MutableHeaders
from starlette.types import ASGIApp, Message, Receive, Scope, Send
from uvicorn.config import LOGGING_CONFIG

TRACE_HEADER = "X-Request-Id"
trace_id: ContextVar[str | None] = ContextVar("trace_id", default=None)
_VALID_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")


def trace_headers() -> dict[str, str]:
    current = trace_id.get()
    return {TRACE_HEADER: current} if current is not None else {}


class TraceIdMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        incoming = Headers(scope=scope).get(TRACE_HEADER)
        current = incoming if incoming and _VALID_ID.fullmatch(incoming) else str(uuid4())
        token = trace_id.set(current)

        async def send_with_trace(message: Message) -> None:
            if message["type"] == "http.response.start":
                MutableHeaders(scope=message)[TRACE_HEADER] = current
            await send(message)

        try:
            await self.app(scope, receive, send_with_trace)
        finally:
            trace_id.reset(token)


class TraceIdFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        record.trace_id = trace_id.get() or "-"
        return True


def trace_logging_config(root_level: int = logging.WARNING) -> dict:
    config = deepcopy(LOGGING_CONFIG)
    config["filters"] = {"trace_id": {"()": TraceIdFilter}}
    for formatter in config["formatters"].values():
        formatter["fmt"] += " [trace=%(trace_id)s]"
    for handler in config["handlers"].values():
        handler["filters"] = ["trace_id"]
    config["root"] = {"handlers": ["default"], "level": root_level}
    return config
