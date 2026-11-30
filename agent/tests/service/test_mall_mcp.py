import asyncio
import socket

import httpx
import pytest
import uvicorn
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from pydantic import SecretStr
from starlette.responses import JSONResponse
from starlette.routing import Route

from core import settings
from core.trace import TRACE_HEADER, trace_id
from customer_support.mall_mcp_client import call_tool
from mall_mcp.server import create_app


@pytest.mark.asyncio
async def test_streamable_http_lists_tools_and_preserves_context(monkeypatch):
    expected_trace = "agent-trace_123"
    callback_trace_ids = []
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        base = f"http://127.0.0.1:{listener.getsockname()[1]}"
        monkeypatch.setattr(settings, "MALL_JAVA_BASE_URL", base)
        monkeypatch.setattr(settings, "MALL_MCP_URL", base + "/mcp")
        monkeypatch.setattr(settings, "MALL_TOOLS_SECRET", SecretStr("internal-test-key"))

        async def java_tools(request):
            assert request.headers["Authorization"] == "Bearer internal-test-key"
            if request.headers["X-Mall-Context"] != "scoped":
                return JSONResponse({}, status_code=401)
            assert request.query_params["page"] == "6"
            callback_trace_ids.append(request.headers.get(TRACE_HEADER))
            return JSONResponse({"orders": [], "moreOrders": False, "page": 6})

        app = create_app()
        app.routes.append(Route("/internal/mall-tools/orders", java_tools))
        uv = uvicorn.Server(uvicorn.Config(app, log_level="error"))
        task = asyncio.create_task(uv.serve(sockets=[listener]))
        try:
            async with asyncio.timeout(3):
                while not uv.started:
                    await asyncio.sleep(0.01)
            async with (
                httpx.AsyncClient() as http,
                streamable_http_client(base + "/mcp", http_client=http) as (read, write, _),
                ClientSession(read, write) as session,
            ):
                await session.initialize()
                tools = (await session.list_tools()).tools
                assert {"list_my_orders", "get_order_status", "check_refund_eligibility"} <= {
                    tool.name for tool in tools
                }
                for tool in tools:
                    assert not {"customerId", "shopId", "threadId", "refundCents"} & set(
                        tool.inputSchema["properties"]
                    )
            context = trace_id.set(expected_trace)
            try:
                assert await call_tool("scoped", "list_my_orders", {"page": 6}) == {
                    "orders": [], "moreOrders": False, "page": 6
                }
                assert await call_tool("untrusted", "list_my_orders", {}) == {"error": "access_denied"}
            finally:
                trace_id.reset(context)
            assert callback_trace_ids == [expected_trace]
        finally:
            uv.should_exit = True
            await task
    assert await call_tool("scoped", "list_my_orders", {}) == {"error": "service_unavailable"}


@pytest.mark.parametrize(("message", "expected"), [
    ("可以帮我申请仅退款吗？没收到货。", True),
    ("帮我退掉那单笔筒，拍错了。", True),
    ("这单可以申请售后吗？", False),
    ("申请退款有什么条件？", False),
    ("请不要帮我申请退款。", False),
])
def test_application_routing_requires_an_explicit_request(message, expected):
    from customer_support.mall_tools import MallChat, requests_application

    chat = MallChat(thread_id="thread", request_id="turn", message=message, enabled_shops=[], orders=[])
    assert requests_application(chat) is expected


@pytest.mark.asyncio
async def test_only_service_unavailability_falls_back_to_order_snapshot(monkeypatch):
    from types import SimpleNamespace

    from customer_support import mall_mcp_client
    from customer_support.mall_tools import MallChat, Order, get_order_status

    number = "550e8400-e29b-41d4-a716-446655440000"
    chat = MallChat(
        thread_id="thread", request_id="turn", message="发货了吗", context_token="lease",
        enabled_shops=[], selected_order_number=number,
        orders=[Order(number=number, shop_id="shop", shop_name="店铺", status="pending")],
    )
    runtime = SimpleNamespace(context=chat)
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)

    async def denied(*_):
        return {"error": "access_denied"}

    monkeypatch.setattr(mall_mcp_client, "call_tool", denied)
    content, cards = await get_order_status.coroutine(runtime)
    assert content == {"result": "access_denied"}
    assert cards.selected_order_number is None

    async def unavailable(*_):
        return {"error": "service_unavailable"}

    monkeypatch.setattr(mall_mcp_client, "call_tool", unavailable)
    content, cards = await get_order_status.coroutine(runtime)
    assert content["order_number"] == number
    assert cards.selected_order_number == number


@pytest.mark.asyncio
async def test_live_lookup_preserves_user_prefix_for_server_side_disambiguation(monkeypatch):
    from types import SimpleNamespace

    from customer_support import mall_mcp_client
    from customer_support.mall_tools import MallChat, get_order_status

    full = "550e8400-e29b-41d4-a716-446655440000"
    chat = MallChat(thread_id="thread", request_id="turn", message=f"{full[:8]} 发货了吗",
                    context_token="lease", enabled_shops=[], orders=[])
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)

    async def lookup(_token, name, args):
        assert name == "get_order_status"
        assert args["order_ref"] == full[:8]
        return {"orders": []}

    monkeypatch.setattr(mall_mcp_client, "call_tool", lookup)
    await get_order_status.coroutine(SimpleNamespace(context=chat), order_ref=full)


@pytest.mark.asyncio
async def test_current_order_disambiguates_this_item_from_multiple_purchases(monkeypatch):
    from types import SimpleNamespace

    from customer_support.mall_tools import MallChat, Order, OrderItem, get_order_status, read_order

    focused = "550e8400-e29b-41d4-a716-446655440000"
    other = "220e8400-e29b-41d4-a716-446655440000"
    orders = [Order(number=number, shop_id="b", shop_name="山岚杂货", status="pending",
                    items=[OrderItem(name="青釉陶瓷马克杯", variant=variant, quantity=1)])
              for number, variant in [(focused, "300 mL"), (other, "420 mL")]]
    chat = MallChat(thread_id="thread", request_id="turn", message="我买的这个杯子是多大容量的？",
                    focused_order_number=focused, context_token="lease", enabled_shops=[], orders=orders)
    assert read_order(chat)[1].selected_order_number == focused
    assert read_order(chat.model_copy(update={"message": f"查订单 {other}"}))[1].selected_order_number == other
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)

    async def lookup(_token, name, args):
        assert name == "get_order_status" and args["order_ref"] == focused
        return {"orders": [{"order": orders[0].model_dump(), "lines": [], "totalCents": 3200}]}

    monkeypatch.setattr("customer_support.mall_mcp_client.call_tool", lookup)
    for proposed in (None, other):
        data, cards = await get_order_status.coroutine(SimpleNamespace(context=chat), order_ref=proposed)
        assert cards.selected_order_number == focused
        assert data["items"][0]["variant"] == "300 mL"


@pytest.mark.asyncio
@pytest.mark.parametrize(("message", "prefix"), [
    ("第一个", "220e8400"),
    ("第２笔。", "550e8400"),
    ("第三个", None),
])
async def test_ordinal_lookup_uses_the_displayed_order_even_after_a_failed_attempt(
    monkeypatch, message, prefix,
):
    from types import SimpleNamespace

    from customer_support.mall_tools import HistoryTurn, MallChat, check_refund_eligibility

    chat = MallChat(
        thread_id="thread", request_id="turn", message=message, context_token="lease",
        enabled_shops=[], orders=[],
        history=[
            HistoryTurn(user="我买的杯子能退吗？", assistant=(
                "- 杯子 300 mL（单号 220e8400）\n- 杯子 420 mL（单号 550e8400）\n请选一笔。"
            )),
            HistoryTurn(user="第一个", assistant="系统未找到订单号 220e8400。"),
        ],
    )
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)

    async def lookup(_token, name, args):
        assert prefix is not None
        assert name == "check_refund_eligibility"
        assert args["order_ref"] == prefix
        return {"orders": [{
            "order": {"number": prefix + "-e29b-41d4-a716-446655440000",
                      "shopId": "shop", "shopName": "店铺", "status": "pending"},
            "lines": [], "totalCents": 6800,
        }]}

    monkeypatch.setattr("customer_support.mall_mcp_client.call_tool", lookup)
    content, cards = await check_refund_eligibility.coroutine(
        SimpleNamespace(context=chat), order_ref="220e8400-0000-0000-0000-000000000000",
    )
    if prefix:
        assert content["can_request_cancellation"] is True
        assert cards.selected_order_number == prefix + "-e29b-41d4-a716-446655440000"
    else:
        assert content["result"] == "choose_order"
        assert cards.selected_order_number is None


@pytest.mark.asyncio
@pytest.mark.parametrize("from_customer", [False, True])
async def test_live_lookup_can_recover_a_model_uuid_but_preserves_customer_input(
    monkeypatch, from_customer,
):
    from types import SimpleNamespace

    from customer_support.mall_tools import MallChat, Order, get_order_status

    number = "550e8400-e29b-41d4-a716-446655440000"
    proposed = "550e8400-0000-0000-0000-000000000000"
    order = Order(number=number, shop_id="shop", shop_name="店铺", status="pending")
    chat = MallChat(
        thread_id="thread", request_id="turn", context_token="lease", enabled_shops=[], orders=[order],
        message=f"{proposed} 发货了吗？" if from_customer else "这个杯子发货了吗？",
    )
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)
    calls = []

    async def lookup(_token, _name, args):
        reference = args["order_ref"]
        calls.append(reference)
        return {"orders": [] if reference == proposed else [{
            "order": order.model_dump(), "lines": [], "totalCents": 6800,
        }]}

    monkeypatch.setattr("customer_support.mall_mcp_client.call_tool", lookup)
    _, cards = await get_order_status.coroutine(SimpleNamespace(context=chat), order_ref=proposed)
    assert calls == ([proposed] if from_customer else [proposed, number[:8]])
    assert cards.selected_order_number == (None if from_customer else number)


@pytest.mark.asyncio
@pytest.mark.parametrize(("message", "line_number", "drafted"), [
    ("帮我申请仅退款，没收到货", 2, False),
    ("帮我给蓝色笔记本申请仅退款，没收到货", 1, True),
    ("帮我给蓝色笔记本申请仅退款，没收到货", 2, True),
])
async def test_multi_item_draft_validates_the_customer_selection(monkeypatch, message, line_number, drafted):
    from types import SimpleNamespace

    from customer_support import mall_mcp_client
    from customer_support.mall_tools import MallChat, prepare_after_sale_application

    number = "550e8400-e29b-41d4-a716-446655440000"
    chat = MallChat(thread_id="thread", request_id="turn", message=message,
                    context_token="lease", enabled_shops=[], orders=[])
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)
    monkeypatch.setattr(settings, "MALL_ACTION_DRAFTS_ENABLED", True)
    calls = []

    async def call(_token, name, arguments):
        calls.append(name)
        if name == "get_order_status":
            return {"orders": [{
                "order": {"number": number, "shopId": "shop", "shopName": "店铺", "status": "shipped"},
                "lines": [{"lineNumber": 1, "name": "咖啡杯"},
                          {"lineNumber": 2, "name": "笔记本", "variant": "蓝色"}],
                "totalCents": 6800,
            }]}
        assert arguments["line_number"] == 2
        return {"draftId": "draft", "kind": "after_sale", "orderNumber": number, "shopName": "店铺",
                "itemSummary": "蓝色笔记本", "afterSaleType": "refund_only", "refundCents": 4800,
                "reason": "not_received", "status": "pending", "expiresAt": 123456789}

    monkeypatch.setattr(mall_mcp_client, "call_tool", call)
    content, cards = await prepare_after_sale_application.coroutine(
        SimpleNamespace(context=chat), number, line_number, "refund_only", "not_received", "未收到货",
    )
    assert bool(cards.action_draft) is drafted
    if drafted:
        assert calls == ["get_order_status", "prepare_after_sale_application"]
    else:
        assert calls == ["get_order_status"]
        assert content["result"] == "choose_after_sale_item"
        assert content["items"] == ["咖啡杯", "笔记本（蓝色）"]


@pytest.mark.parametrize(
    ("message", "history", "expected"),
    [
        ("帮我退那个马克杯", [], 1),
        ("订单 550e8400 的马克杯没收到货，请帮我申请仅退款。", [], 1),
        ("退杯子", [], 1),
        ("仅退款，没收到货", [
            ("给蓝色笔记本申请售后", "请问您想申请仅退款、退货退款还是常规售后？"),
        ], 2),
        ("没收到货", [
            ("给蓝色笔记本申请售后", "请问您想申请仅退款、退货退款还是常规售后？"),
            ("帮我申请仅退款", "请提供申请原因。"),
        ], 2),
        ("帮我退蓝色笔记本和杯子", [], None),
        ("仅退款", [
            ("给蓝色笔记本申请售后", "请核对确认卡片，然后点击确认提交。"),
        ], None),
        ("对", [
            ("帮我退那个马克杯", "请确认是否要退马克杯？如无误，我会生成卡片，请核对后点击确认提交。"),
        ], 1),
    ],
)
def test_application_selection_accepts_aliases_and_related_history(message, history, expected):
    from customer_support.mall_tools import (
        HistoryTurn,
        LiveOrder,
        MallChat,
        _application_line,
        requests_application,
    )

    chat = MallChat(
        thread_id="thread", request_id="turn", message=message, enabled_shops=[], orders=[],
        history=[HistoryTurn(user=user, assistant=assistant) for user, assistant in history],
    )
    entry = LiveOrder.model_validate({
        "order": {"number": "550e8400-e29b-41d4-a716-446655440000",
                  "shopId": "shop", "shopName": "店铺", "status": "shipped"},
        "lines": [{"lineNumber": 1, "name": "砂岩釉陶瓷马克杯"},
                  {"lineNumber": 2, "name": "方格笔记本", "variant": "蓝色"}],
        "totalCents": 6800,
    })
    assert _application_line(chat, entry)[0] == expected
    assert requests_application(chat) is (message != "仅退款")


@pytest.mark.asyncio
@pytest.mark.parametrize(("message", "prior_user", "prior_prompt"), [
    ("我不要了", "第一个", "订单 550e8400 待发货。请告诉我取消原因。"),
    ("确定", "我不要了", "订单 550e8400 待发货。请回复确认您要提交这笔订单的取消申请。"),
    ("请帮我申请取消订单 550e8400，原因是我不要了", "你好", "您好。"),
])
async def test_cancellation_draft_uses_customer_reason_without_waiting_for_model(
    monkeypatch, message, prior_user, prior_prompt,
):
    from agents.mall_support_agent import run_mall_turn, stream_mall_turn
    from customer_support.mall_tools import HistoryTurn, MallChat, Order

    number = "550e8400-e29b-41d4-a716-446655440000"
    chat = MallChat(
        thread_id="thread", request_id="request", message=message, context_token="lease",
        enabled_shops=[], previous_order_number=number,
        orders=[Order(number=number, shop_id="shop", shop_name="店铺", status="pending")],
        history=[HistoryTurn(user=prior_user, assistant=prior_prompt)],
    )
    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)
    monkeypatch.setattr(settings, "MALL_ACTION_DRAFTS_ENABLED", True)
    monkeypatch.setattr("agents.mall_support_agent.mall_graph", lambda: pytest.fail("cancellation used Qwen"))

    async def call(token, tool, args):
        assert token == "lease" and tool == "prepare_order_cancellation"
        assert args["order_ref"] in (number, number[:8]) and args["reason"] == "我不要了"
        return {"draftId": "draft", "kind": "cancel_order", "orderNumber": number,
                "shopName": "店铺", "itemSummary": "马克杯和杯垫", "refundCents": 3900,
                "reason": "我不要了", "status": "pending", "expiresAt": 123456789}

    monkeypatch.setattr("customer_support.mall_mcp_client.call_tool", call)
    reply = await run_mall_turn(chat)
    assert reply.action_draft and reply.action_draft.status == "pending"
    assert reply.selected_order_number == number and "确认提交" in reply.reply
    events = [event async for event in stream_mall_turn(chat)]
    assert [event["type"] for event in events] == ["token", "done"]
    assert events[-1]["reply"]["actionDraft"]["orderNumber"] == number
    followup = chat.model_copy(update={"message": "确定", "history": [HistoryTurn(user=message, assistant=reply.reply)]})
    cue = await run_mall_turn(followup)
    assert cue.action_draft is None and "点击「确认提交」" in cue.reply


@pytest.mark.parametrize(("message", "last_user", "last_reply"), [
    ("确定", "我不要了", "请确认您是否想查看订单 550e8400。"),
    ("确定", "好的", "请确认提交订单 550e8400 的取消申请，原因是不想要了。"),
    ("请不要取消了，因为拍错了", "第一个", "请告诉我订单 550e8400 的取消原因。"),
    ("拍错了", "第一个", "请告诉我订单 220e8400 的取消原因。"),
])
def test_cancellation_draft_requires_matching_context_and_a_real_customer_reason(message, last_user, last_reply):
    from customer_support.mall_tools import HistoryTurn, MallChat, cancellation_request

    chat = MallChat(thread_id="thread", request_id="turn", message=message, enabled_shops=[], orders=[],
                    previous_order_number="550e8400-e29b-41d4-a716-446655440000",
                    history=[HistoryTurn(user=last_user, assistant=last_reply)])
    assert cancellation_request(chat) is None


@pytest.mark.asyncio
async def test_application_stream_emits_only_the_final_customer_reply(monkeypatch):
    from langchain_core.messages import AIMessage, AIMessageChunk, ToolMessage

    from agents.mall_support_agent import stream_mall_turn
    from customer_support.mall_tools import ApplicationItemChoices, MallChat

    monkeypatch.setattr(settings, "MALL_MCP_ENABLED", True)
    monkeypatch.setattr(settings, "MALL_ACTION_DRAFTS_ENABLED", True)

    class Graph:
        async def astream(self, *_args, **_kwargs):
            yield "messages", (AIMessageChunk(content="我先帮您处理"), {})
            yield "updates", {"model": {"messages": [AIMessage(content="", tool_calls=[
                {"name": "get_order_status", "args": {}, "id": "1"},
            ])]}}
            yield "updates", {"tools": {"messages": [
                ToolMessage(content="choose_after_sale_item", tool_call_id="1",
                            artifact=ApplicationItemChoices(items=["马克杯", "笔记本"])),
            ]}}
            yield "messages", (AIMessageChunk(content="这是模型生成的另一句"), {})
            yield "updates", {"model": {"messages": [AIMessage(content="这是模型生成的另一句")]}}

    chat = MallChat(thread_id="thread", request_id="turn", message="帮我申请仅退款",
                    context_token="lease", enabled_shops=[], orders=[])
    events = [event async for event in stream_mall_turn(chat, graph=Graph())]
    assert [event["type"] for event in events] == ["status", "token", "done"]
    assert events[1]["content"] == events[2]["reply"]["reply"]
    assert "马克杯、笔记本" in events[1]["content"]
