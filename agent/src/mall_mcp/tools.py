"""Expose only order arguments to the model. Forward credentials out of band."""

import logging
from typing import Annotated, Any, Literal
from urllib.parse import quote

import httpx
from mcp.server.fastmcp import Context, FastMCP
from pydantic import Field

from core import settings
from core.trace import trace_headers

logger = logging.getLogger("uvicorn.error")

AfterSaleType = Literal["after_sale", "refund_only", "return_refund"]
AfterSaleReason = Literal[
    "wrong_item", "missing_item", "damage", "other", "not_received", "no_longer_needed", "quality_issue"
]
OrderStatus = Literal["pending", "shipped", "completed", "cancelled"]
# 订单引用可以是完整订单号或前八位十六进制字符，由 Java 在授权范围内匹配。
OrderRef = Annotated[str, Field(pattern=r"^[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12})?$")]


async def mall_request(ctx: Context, method: str, path: str, **kwargs: Any) -> dict[str, Any]:
    # FastMCP 自动注入 ctx。Agent 传来的本轮凭证在请求头里，工具参数只包含业务数据。
    request = ctx.request_context.request
    credentials = settings.MALL_TOOLS_SECRET
    token = request.headers.get("X-Mall-Context") if request is not None else None
    if not token or not credentials or not credentials.get_secret_value().strip():
        return {"error": "access_denied"}
    # 复用 server.py 在服务启动时创建的 HTTP 客户端，请求 Java 的内部接口。
    # 通过带外请求头同时透传本轮会话令牌 X-Mall-Context 与服务间共享密钥 Bearer，向大模型隐藏敏感凭证。
    client = ctx.request_context.lifespan_context
    route = "/internal/mall-tools/" + path
    logger.info("FastMCP calling Java %s %s", method, route)
    try:
        response = await client.request(
            method,
            route,
            headers={
                **trace_headers(),
                "X-Mall-Context": token,
                "Authorization": "Bearer " + credentials.get_secret_value(),
            },
            **kwargs,
        )
    except httpx.RequestError:
        # 网络连接或超时异常统一映射为 service_unavailable，触发调用方平滑降级到本地订单快照。
        return {"error": "service_unavailable"}
    # 鉴权失败与网关暂不可用分别映射为结构化错误码，区分权限拦截与可降级故障。
    if response.status_code in (401, 403):
        return {"error": "access_denied"}
    if response.status_code in (502, 503, 504):
        return {"error": "service_unavailable"}
    if response.status_code >= 400:
        # 业务校验拒绝（如状态不符、重复申请）保留 Java 返回的 detail 说明，供模型如实告知顾客。
        if response.status_code in (400, 404, 409):
            try:
                return {"error": "request_rejected", "message": response.json().get("detail")}
            except (ValueError, AttributeError):
                return {"error": "request_rejected"}
        return {"error": "request_failed"}
    return response.json()


def register_tools(server: FastMCP) -> None:
    # 装饰器以函数名注册工具，并从参数类型生成对外的参数定义。
    @server.tool()
    async def list_my_orders(
        ctx: Context,
        keyword: Annotated[str, Field(max_length=100)] | None = None,
        status: OrderStatus | None = None,
        page: Annotated[int, Field(ge=1, le=2147483647)] = 1,
        page_size: Annotated[int, Field(ge=1, le=30)] = 8,
    ) -> dict[str, Any]:
        """List the authenticated customer's orders by product, shop, or status."""
        params = {"page": page, "pageSize": page_size, "keyword": keyword, "status": status}
        return await mall_request(ctx, "GET", "orders", params={
            key: value for key, value in params.items() if value is not None
        })

    # 按完整订单号或 8 位短单号前缀读取单笔订单详情及商品明细行。
    @server.tool()
    async def get_order_status(ctx: Context, order_ref: OrderRef) -> dict[str, Any]:
        """Read an order by order number or its unique eight-character prefix."""
        return await mall_request(ctx, "GET", "orders/" + quote(order_ref, safe=""))

    @server.tool()
    async def check_refund_eligibility(ctx: Context, order_ref: OrderRef) -> dict[str, Any]:
        """Read cancellation and after-sale eligibility for an owned order."""
        # MCP 的 order_ref 参数放入 Java 接口路径，一次查询取得取消状态和逐件售后资格。
        return await mall_request(ctx, "GET", "orders/" + quote(order_ref, safe="") + "/eligibility")

    # 创建待发货订单取消草案（不直接改库，由前端渲染确认卡片交由顾客二次确认提交）。
    @server.tool()
    async def prepare_order_cancellation(
        ctx: Context, order_ref: OrderRef, reason: Annotated[str, Field(min_length=1, max_length=200)]
    ) -> dict[str, Any]:
        """Prepare a confirmation card for a pending order cancellation."""
        return await mall_request(ctx, "POST", "action-drafts/cancel-order", json={
            "orderRef": order_ref, "reason": reason,
        })

    # 按商品明细行（lineNumber）与售后类型创建售后申请确认草案。
    @server.tool()
    async def prepare_after_sale_application(
        ctx: Context, order_ref: OrderRef, line_number: Annotated[int, Field(ge=1)],
        after_sale_type: AfterSaleType, reason: AfterSaleReason,
        description: Annotated[str, Field(min_length=1, max_length=500)],
    ) -> dict[str, Any]:
        """Prepare a confirmation card for the selected item and after-sale type."""
        return await mall_request(ctx, "POST", "action-drafts/after-sale", json={
            "orderRef": order_ref, "lineNumber": line_number, "afterSaleType": after_sale_type,
            "reason": reason, "description": description,
        })
