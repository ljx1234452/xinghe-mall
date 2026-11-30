"""Independent MCP server for the Java mall's internal tools."""

import os
from contextlib import asynccontextmanager

import httpx
from mcp.server.fastmcp import FastMCP
from mcp.server.transport_security import TransportSecuritySettings
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse

from core import settings
from core.trace import TraceIdMiddleware
from mall_mcp.tools import register_tools


@asynccontextmanager
async def mall_lifespan(_server: FastMCP):
    # base_url 指向 Java 后端，下面的 host 和 port 配置 MCP 自己的监听地址。
    async with httpx.AsyncClient(
        base_url=settings.MALL_JAVA_BASE_URL, timeout=3.5, trust_env=False
    ) as client:
        yield client


# 启用无状态 Streamable HTTP + JSON 响应模式：每次工具调用均携带独立请求头凭证，服务端不驻留会话状态；
# DNS 重绑定防护按配置校验 Host，本地启动默认只允许回环地址。
server = FastMCP(
    "Xinghe Mall",
    host=settings.MALL_MCP_HOST,
    port=settings.MALL_MCP_PORT,
    stateless_http=True,
    json_response=True,
    lifespan=mall_lifespan,
    transport_security=TransportSecuritySettings(
        enable_dns_rebinding_protection=True,
        allowed_hosts=settings.MALL_MCP_ALLOWED_HOSTS,
        allowed_origins=["http://127.0.0.1:*", "http://localhost:*"],
    ),
)
# 工具在这里完成注册，之后 __main__.py 才启动服务监听。
register_tools(server)


# 探活端点：返回当前进程 PID，供 FastAPI 宿主进程核验受管 MCP 子进程是否就绪。
@server.custom_route("/health", methods=["GET"])
async def health(_request: Request) -> JSONResponse:
    return JSONResponse({"pid": os.getpid()})


def create_app() -> Starlette:
    app = server.streamable_http_app()
    app.add_middleware(TraceIdMiddleware)
    return app
