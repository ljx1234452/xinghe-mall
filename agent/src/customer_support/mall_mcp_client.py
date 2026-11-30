"""Call MCP with credentials scoped to the current mall turn."""

import asyncio
import logging
from typing import Any

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client

from core import settings
from core.trace import trace_headers

logger = logging.getLogger("uvicorn.error")


def _transport_error(exc: BaseException) -> str:
    # streamable_http_client 内部使用 TaskGroup，异常会被包装为 BaseExceptionGroup；
    # 递归拆包后优先保留 access_denied，全为暂态网络错误时才归类为 service_unavailable 以允许快照降级。
    if isinstance(exc, BaseExceptionGroup):
        errors = {_transport_error(inner) for inner in exc.exceptions}
        if "access_denied" in errors:
            return "access_denied"
        return "service_unavailable" if errors == {"service_unavailable"} else "request_failed"
    if isinstance(exc, httpx.HTTPStatusError):
        code = exc.response.status_code
        if code in (401, 403):
            return "access_denied"
        if code in (502, 503, 504):
            return "service_unavailable"
    if isinstance(exc, (httpx.RequestError, TimeoutError)):
        return "service_unavailable"
    return "request_failed"


async def call_tool(context_token: str, name: str, arguments: dict[str, Any]) -> dict[str, Any]:
    # 为单轮工具调用建立短期 Streamable HTTP MCP 会话，通过请求头带外注入本轮 X-Mall-Context 令牌。
    timeout = settings.MALL_MCP_TIMEOUT_SECONDS
    logger.info("Calling FastMCP tool %s", name)
    try:
        async with (
            asyncio.timeout(timeout),
            httpx.AsyncClient(
                headers={"X-Mall-Context": context_token, **trace_headers()},
                timeout=timeout,
                trust_env=False,
            ) as http,
            streamable_http_client(settings.MALL_MCP_URL, http_client=http) as (read, write, _),
            ClientSession(read, write) as session,
        ):
            await session.initialize()
            result = await session.call_tool(name, arguments)
            # FastMCP 在 json_response 模式下将字典返回值封装在 structuredContent 中。
            if not result.isError and result.structuredContent is not None:
                return result.structuredContent
    except Exception as exc:
        return {"error": _transport_error(exc)}
    return {"error": "request_failed"}
