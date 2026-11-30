import json

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from langchain.agents.middleware import ModelRequest, ModelResponse
from langchain_core.language_models.fake_chat_models import FakeMessagesListChatModel
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage
from langchain_core.tracers.context import collect_runs
from langgraph.runtime import Runtime
from pydantic import SecretStr

from agents import mall_support_agent
from agents.mall_support_agent import deterministic_tool_routing
from core.trace import TRACE_HEADER, TraceIdMiddleware
from customer_support.mall_tools import MALL_TOOLS, MallChat, policy
from service import mall_internal

ORDER_A = "550e8400-e29b-41d4-a716-446655440000"
ORDER_B = "220e8400-e29b-41d4-a716-446655440000"
URL = "/internal/mall/chat"


def mock_client(monkeypatch):
    monkeypatch.setenv("MALL_AUTH_SECRET", "test-secret")
    monkeypatch.setenv("MALL_SUPPORT_MODE", "mock")
    app = FastAPI()
    app.add_middleware(TraceIdMiddleware)
    app.include_router(mall_internal.router)
    return TestClient(app, headers={"Authorization": "Bearer test-secret"})


def snapshot(message, **extra):
    return {
        "threadId": "thread",
        "requestId": "request",
        "message": message,
        "enabledShops": [
            {"shopId": "a", "shopName": "青屿文具"},
            {"shopId": "b", "shopName": "山岚杂货"},
        ],
        "orders": [
            {
                "number": ORDER_A,
                "shopId": "a",
                "shopName": "青屿文具",
                "status": "shipped",
                "itemNames": ["方格笔记本"],
                "carrier": "顺丰",
                "tracking": "TRACK-1",
                "activeAfterSales": ["方格笔记本（已受理）"],
            },
            {
                "number": ORDER_B,
                "shopId": "b",
                "shopName": "山岚杂货",
                "status": "pending",
                "itemNames": ["茶杯"],
            },
        ],
        **extra,
    }


def test_secret_is_required_even_without_configuration(monkeypatch):
    client = mock_client(monkeypatch)
    assert (
        client.post(
            URL, json=snapshot("我的订单"), headers={"Authorization": "Bearer wrong"}
        ).status_code
        == 401
    )
    monkeypatch.setenv("MALL_AUTH_SECRET", "")
    assert client.post(URL, json=snapshot("我的订单")).status_code == 401


def test_status_uses_explicit_order_and_only_carrier_snapshot(monkeypatch):
    client = mock_client(monkeypatch)
    result = client.post(
        URL, json=snapshot("这单现在到哪了？订单号 " + ORDER_A, focusedOrderNumber=ORDER_B)
    )
    assert result.status_code == 200
    payload = result.json()
    assert payload["selectedOrderNumber"] == ORDER_A
    assert "TRACK-1" in payload["reply"]
    assert "以承运商查询结果为准" in payload["reply"]
    missing = client.post(
        URL, json=snapshot("deadbeef 发货了吗", focusedOrderNumber=ORDER_A)
    ).json()
    assert "没有查到" in missing["reply"]
    assert "TRACK-1" not in missing["reply"]


@pytest.mark.parametrize("stream", [False, True])
def test_default_shop_answers_focused_order_from_live_tools_without_qwen(monkeypatch, stream):
    client = mock_client(monkeypatch)
    monkeypatch.setenv("MALL_SUPPORT_MODE", "qwen")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_API_KEY", SecretStr("test"))
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_BASE_URL", "https://example.test")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_MODEL", "test-qwen")
    monkeypatch.setattr(mall_internal.settings, "MALL_MCP_ENABLED", True)
    monkeypatch.setattr(mall_support_agent, "mall_graph", lambda: pytest.fail("basic lookup used Qwen"))

    payload = snapshot("这笔订单发货了吗？", shopId="a", focusedOrderNumber=ORDER_A, contextToken="test")
    payload["enabledShops"] = payload["enabledShops"][:1]
    payload["orders"] = payload["orders"][:1]

    async def lookup(context, name, arguments):
        assert context == "test" and name == "get_order_status"
        assert arguments == {"order_ref": ORDER_A}
        return {"orders": [{"order": payload["orders"][0], "lines": [], "totalCents": 1234}]}

    monkeypatch.setattr("customer_support.mall_mcp_client.call_tool", lookup)
    response = client.post(URL + ("/stream" if stream else ""), json=payload)
    assert response.status_code == 200
    if stream:
        events = [json.loads(line[6:]) for line in response.text.splitlines() if line.startswith("data: ")]
        assert [event["type"] for event in events] == ["token", "done"]
        reply = events[-1]["reply"]
    else:
        reply = response.json()
    assert reply["selectedOrderNumber"] == ORDER_A
    assert "已发货" in reply["reply"] and "TRACK-1" in reply["reply"]


def test_requires_shop_selection_when_ambiguous(monkeypatch):
    client = mock_client(monkeypatch)
    ambiguous = client.post(URL, json=snapshot("找人工")).json()
    assert ambiguous["handoff"] is None
    assert {shop["shopId"] for shop in ambiguous["shopChoices"]} == {"a", "b"}
    resolved = client.post(URL, json=snapshot("找人工", previousOrderNumber=ORDER_B)).json()
    assert resolved["handoff"] == {"shopId": "b", "orderNumber": ORDER_B}
    assert "青屿文具" not in resolved["reply"]


@pytest.mark.parametrize(
    ("shop", "number", "foreign"), [("a", ORDER_A, ORDER_B), ("b", ORDER_B, ORDER_A)]
)
def test_shop_chat_uses_only_its_orders_and_handoff(monkeypatch, shop, number, foreign):
    client = mock_client(monkeypatch)
    turn = snapshot("我的订单")
    turn["shopId"] = shop
    turn["enabledShops"] = [item for item in turn["enabledShops"] if item["shopId"] == shop]
    turn["orders"] = [item for item in turn["orders"] if item["shopId"] == shop]

    scoped = client.post(URL, json=turn)
    assert scoped.status_code == 200
    assert [choice["orderNumber"] for choice in scoped.json()["orderChoices"]] == [number]
    missing = client.post(URL, json={**turn, "message": "查询订单 " + foreign}).json()
    assert "没有查到" in missing["reply"]
    assert missing["selectedOrderNumber"] is None
    handoff = client.post(URL, json={**turn, "message": "转人工", "ordersTruncated": True}).json()
    assert handoff["handoff"] == {"shopId": shop, "orderNumber": number}

    platform = client.post(URL, json=snapshot("我的订单")).json()
    assert {choice["orderNumber"] for choice in platform["orderChoices"]} == {ORDER_A, ORDER_B}


@pytest.mark.parametrize("url", [URL, URL + "/stream"])
def test_shop_chat_rejects_out_of_scope_context_before_agent(monkeypatch, url):
    client = mock_client(monkeypatch)

    def unexpected(_chat):
        pytest.fail("The agent must not see a mixed-shop snapshot")

    monkeypatch.setattr(mall_internal, "mock_mall_turn", unexpected)
    turn = snapshot("我的订单", shopId="a")
    assert client.post(url, json=turn).status_code == 422
    turn["enabledShops"] = turn["enabledShops"][:1]
    assert client.post(url, json=turn).status_code == 422
    turn["orders"] = turn["orders"][:1]
    for key in ("focusedOrderNumber", "selectedOrderNumber", "previousOrderNumber"):
        assert client.post(url, json={**turn, key: ORDER_B}).status_code == 422


def test_accepted_after_sale_blocks_new_application(monkeypatch):
    client = mock_client(monkeypatch)
    result = client.post(
        URL, json=snapshot("这单可以申请售后吗", selectedOrderNumber=ORDER_A)
    ).json()
    assert "进行中的售后" in result["reply"]
    assert result["actionLinks"] == [{"kind": "order", "orderNumber": ORDER_A}]


class ScriptedQwen(FakeMessagesListChatModel):
    def bind_tools(self, tools, **kwargs):
        return self


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("message", "order_context", "numbers", "expected"),
    [
        ("七天无理由退货有什么条件？", {}, [ORDER_A], "search_policy"),
        ("七天无理由退货有什么条件？", {"previousOrderNumber": ORDER_A}, None, "search_policy"),
        ("退款，有什么条件？", {"previousOrderNumber": ORDER_A}, None, "search_policy"),
        ("我的订单退货政策是什么？", {}, [ORDER_A], "search_policy"),
        ("发票怎么开？", {"focusedOrderNumber": ORDER_A}, None, "search_policy"),
        ("青屿文具退货有什么条件？", {}, None, "search_policy"),
        ("登录商城后查询自己的订单还需要验证手机尾号吗？", {}, [], "search_policy"),
        ("查单需要报手机号后四位吗？", {}, [ORDER_A], "search_policy"),
        ("查单的时候是不是还得报手机号后四位？", {}, [ORDER_A], "search_policy"),
        ("手机号后4位能查单吗？", {}, [], "search_policy"),
        ("页面显示支付异常，应该立刻再下一单避免错过吗？", {}, [], "search_policy"),
        (f"{ORDER_A[:8]} 发货了吗？我手机号后四位是 1234。", {}, None, "get_order_status"),
        (
            f"{ORDER_A} 怎么取消订单？",
            {"focusedOrderNumber": ORDER_B},
            None,
            "check_refund_eligibility",
        ),
        (f"{ORDER_A[:8]} 发货了吗？", {}, None, "get_order_status"),
        (
            "第一个",
            {"history": [{"user": "我买的杯子能退吗？", "assistant":
                          f"- 300 mL（单号 {ORDER_B[:8]}）\n- 420 mL（单号 {ORDER_A[:8]}）"}]},
            [],
            "check_refund_eligibility",
        ),
        ("这单能退吗？", {}, [ORDER_A], "check_refund_eligibility"),
        ("刚才那单到哪了？", {"previousOrderNumber": ORDER_A}, None, "get_order_status"),
        ("怎么取消订单？", {"focusedOrderNumber": ORDER_A}, None, "check_refund_eligibility"),
        ("怎么取消订单？", {}, [ORDER_A], "search_policy"),
        ("怎么取消订单？", {"previousOrderNumber": ORDER_A}, None, "search_policy"),
        ("能退吗？", {"selectedOrderNumber": ORDER_A}, None, "check_refund_eligibility"),
        ("青屿文具的订单发货了吗？", {}, None, "get_order_status"),
        ("方格笔记本发货了吗？", {}, None, "get_order_status"),
        ("发货了吗？", {}, [ORDER_A], None),
        ("这单发货了吗？", {}, None, None),
        ("deadbeef 这单怎么取消订单？", {"focusedOrderNumber": ORDER_A}, None, None),
        (f"{ORDER_A[:8]} 发货了吗？", {}, [ORDER_A, ORDER_A[:-1] + "1"], None),
        ("这单能取消吗？平台的取消规则是什么？", {"focusedOrderNumber": ORDER_A}, None, None),
        ("发货了吗？顺便问下退货规则", {"focusedOrderNumber": ORDER_A}, None, None),
        ("这单能退吗？找人工客服", {"focusedOrderNumber": ORDER_A}, None, "transfer_to_human"),
    ],
)
async def test_qwen_mall_first_tool_routing(message, order_context, numbers, expected):
    payload = snapshot(message, **order_context)
    if numbers is not None:
        payload["orders"] = [
            {**order, "number": number} for order, number in zip(payload["orders"], numbers)
        ]
    request = ModelRequest(
        model=ScriptedQwen(responses=[AIMessage(content="unused")]),
        messages=[HumanMessage(content=message)],
        tools=MALL_TOOLS,
        runtime=Runtime(context=MallChat.model_validate(payload)),
    )

    async def handler(updated):
        assert updated.tool_choice == expected
        assert [tool.name for tool in updated.tools] == (
            [expected] if expected else [tool.name for tool in MALL_TOOLS]
        )
        return ModelResponse(result=[AIMessage(content="ok")])

    await deterministic_tool_routing.awrap_model_call(request, handler)


@pytest.mark.parametrize("query", ["人工客服入口 商城消息页", "商城消息页按店铺转接人工客服"])
def test_platform_handoff_guidance_uses_its_own_policy(query):
    chat = MallChat.model_validate(
        snapshot("人工客服的公开联系入口在哪里，能否从商城消息页按店铺咨询？")
    )
    result, cards = policy(query, chat)
    assert result["references"] == [
        {"title": "客服升级与工单", "content": "消息页支持按店铺转接人工客服。"}
    ]
    assert [citation.title for citation in cards.citations] == ["客服升级与工单"]
    assert cards.handoff is None


def test_model_chooses_tool_and_its_final_text_is_returned(monkeypatch):
    client = mock_client(monkeypatch)
    monkeypatch.setenv("MALL_SUPPORT_MODE", "qwen")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_API_KEY", SecretStr("test"))
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_BASE_URL", "https://example.test")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_MODEL", "test-qwen")
    seen = []

    class RecordingQwen(ScriptedQwen):
        def _generate(self, messages, *args, **kwargs):
            seen.append(messages)
            return super()._generate(messages, *args, **kwargs)

    model = RecordingQwen(
        responses=[
            AIMessage(
                content="",
                tool_calls=[{"name": "get_order_status", "args": {}, "id": "order-tool"}],
            ),
            AIMessage(content="您刚才那一单里是方格笔记本。"),
        ]
    )
    graph = mall_support_agent.build_mall_support_graph(model)
    monkeypatch.setattr(mall_support_agent, "mall_graph", lambda: graph)

    result = client.post(
        URL,
        json=snapshot(
            "里面是什么内容",
            previousOrderNumber=ORDER_A,
            history=[{"user": "这单发货了吗", "assistant": "这单已经发货。"}],
        ),
    ).json()

    assert result["reply"] == "您刚才那一单里是方格笔记本。"
    assert result["selectedOrderNumber"] == ORDER_A
    assert any(message.content == "这单发货了吗" for message in seen[0])
    response = next(message for message in seen[1] if isinstance(message, ToolMessage))
    assert "方格笔记本" in response.text and "茶杯" not in response.text


def test_handoff_tool_does_not_treat_a_shipping_question_as_a_transfer_request():
    from customer_support.mall_tools import MallChat, prepare_handoff

    chat = MallChat.model_validate(snapshot("商家什么时候发货", focusedOrderNumber=ORDER_A))
    _, cards = prepare_handoff(chat)
    assert cards.handoff is None


def test_colloquial_ruler_query_resolves_recent_same_spec_but_keeps_shipping_ambiguous():
    from customer_support.mall_tools import MallChat, list_orders, prepare_handoff, read_order

    latest = {
        "number": ORDER_A,
        "shopId": "a",
        "shopName": "青屿文具",
        "status": "pending",
        "createdAt": 20,
        "items": [{"name": "透明直尺 15 厘米", "variant": None, "quantity": 1}],
    }
    older = {**latest, "number": "ee1f0065-b570-490f-a8e5-1be19cb77012", "createdAt": 10}
    cup = {
        "number": ORDER_B,
        "shopId": "b",
        "shopName": "山岚杂货",
        "status": "shipped",
        "items": [{"name": "砂岩釉陶瓷马克杯", "variant": "300 mL", "quantity": 2}],
    }
    orders = [older, cup, latest]
    chat = MallChat.model_validate(
        snapshot("我的尺子是什么规格的", orders=orders, previousOrderNumber=ORDER_B)
    )
    result, cards = list_orders(chat, "尺子")
    assert result["exact_match"] is True
    assert result["orders"][0]["items"] == latest["items"]
    assert cards.selected_order_number == ORDER_A
    assert read_order(chat)[1].selected_order_number == ORDER_A
    cup_query = MallChat.model_validate(snapshot("杯子多大", orders=orders))
    assert read_order(cup_query)[0]["items"] == cup["items"]
    unexpected_variant = {
        **cup,
        "number": "ea2f0065-b570-490f-a8e5-1be19cb77012",
        "items": [{"name": "砂岩釉陶瓷马克杯", "variant": "420 mL", "quantity": 1}],
    }
    differs = MallChat.model_validate(snapshot("杯子是什么规格", orders=[cup, unexpected_variant]))
    assert len(read_order(differs)[1].order_choices) == 2
    shipping = MallChat.model_validate(snapshot("尺子发货了吗", orders=orders))
    assert len(read_order(shipping)[1].order_choices) == 2
    handoff = MallChat.model_validate(snapshot("我的尺子怎么查规格，转人工", orders=orders))
    assert prepare_handoff(handoff)[1].handoff.order_number == ORDER_A
    pure_handoff = MallChat.model_validate(
        snapshot("人工", orders=orders, previousOrderNumber=ORDER_A, focusedOrderNumber=ORDER_B)
    )
    assert prepare_handoff(pure_handoff)[1].handoff.order_number == ORDER_A


def test_semantic_fallback_exposes_recent_owned_items_and_model_can_confirm_match(monkeypatch):
    from customer_support.mall_tools import MallChat, list_orders

    raw = snapshot("我买过的签字笔是什么规格")
    raw["orders"][0].update(
        createdAt=10, items=[{"name": "莫兰迪色按动中性笔 5 支装", "variant": None, "quantity": 1}]
    )
    raw["orders"][1]["createdAt"] = 20
    result, cards = list_orders(MallChat.model_validate(raw), "签字笔")
    assert result["exact_match"] is False
    assert [order["order_number"] for order in result["orders"]] == [ORDER_B, ORDER_A]
    assert cards.selected_order_number is None and not cards.order_choices

    client = mock_client(monkeypatch)
    monkeypatch.setenv("MALL_SUPPORT_MODE", "qwen")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_API_KEY", SecretStr("test"))
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_BASE_URL", "https://example.test")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_MODEL", "test-qwen")
    graph = mall_support_agent.build_mall_support_graph(
        ScriptedQwen(
            responses=[
                AIMessage(
                    content="",
                    tool_calls=[
                        {"name": "list_my_orders", "args": {"keyword": "签字笔"}, "id": "list"}
                    ],
                ),
                AIMessage(
                    content="",
                    tool_calls=[
                        {"name": "get_order_status", "args": {"order_ref": ORDER_A}, "id": "detail"}
                    ],
                ),
                AIMessage(content="您购买的是莫兰迪色按动中性笔，5 支装。"),
            ]
        )
    )
    monkeypatch.setattr(mall_support_agent, "mall_graph", lambda: graph)
    response = client.post(URL, json=raw)
    assert response.status_code == 200
    assert response.json()["selectedOrderNumber"] == ORDER_A
    assert "5 支装" in response.json()["reply"]

    for answer, expected in (
        (f"您买的是莫兰迪色按动中性笔 5 支装，订单号 {ORDER_A}。", ORDER_A),
        (f"您买的是莫兰迪色按动中性笔 5 支装（单号 {ORDER_A[:8]}）。", ORDER_A),
        (
            f"最接近的是订单 {ORDER_A} 的莫兰迪色按动中性笔 5 支装。\n\n其余订单未找到签字笔。",
            ORDER_A,
        ),
        (f"无法确认，请您选择 {ORDER_A} 或 {ORDER_B}。", None),
        (f"您指的是莫兰迪色按动中性笔 5 支装，订单号 {ORDER_A} 吗？", None),
    ):
        graph = mall_support_agent.build_mall_support_graph(
            ScriptedQwen(
                responses=[
                    AIMessage(
                        content="",
                        tool_calls=[
                            {"name": "list_my_orders", "args": {"keyword": "签字笔"}, "id": "list"}
                        ],
                    ),
                    AIMessage(content=answer),
                ]
            )
        )
        response = client.post(URL, json=raw)
        assert response.status_code == 200
        assert response.json()["selectedOrderNumber"] == expected


def test_stream_endpoint_emits_status_tokens_and_done(monkeypatch):
    client = mock_client(monkeypatch)
    monkeypatch.setenv("MALL_SUPPORT_MODE", "qwen")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_API_KEY", SecretStr("test"))
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_BASE_URL", "https://example.test")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_MODEL", "test-qwen")
    graph = mall_support_agent.build_mall_support_graph(
        ScriptedQwen(
            responses=[
                AIMessage(
                    content="",
                    tool_calls=[{"name": "get_order_status", "args": {}, "id": "order-tool"}],
                ),
                AIMessage(content="订单已发货，商品是方格笔记本。"),
            ]
        )
    )
    monkeypatch.setattr(mall_support_agent, "mall_graph", lambda: graph)

    response = client.post(URL + "/stream", json=snapshot("发货了吗", focusedOrderNumber=ORDER_A))
    assert response.status_code == 200
    assert "text/event-stream" in response.headers["content-type"]
    events = [
        json.loads(line.removeprefix("data: "))
        for line in response.text.splitlines()
        if line.startswith("data: ")
    ]
    assert any(event["type"] == "status" for event in events)
    assert "".join(event["content"] for event in events if event["type"] == "token") == (
        "订单已发货，商品是方格笔记本。"
    )
    done = next(event for event in events if event["type"] == "done")
    assert done["reply"]["selectedOrderNumber"] == ORDER_A
    assert done["reply"]["reply"] == "订单已发货，商品是方格笔记本。"

    missing_scope = snapshot(
        "发货了吗",
        focusedOrderNumber=ORDER_A,
        policyScope={"shopId": "a", "versionId": ORDER_B},
    )
    streamed = client.post(URL + "/stream", json=missing_scope)
    streamed_done = next(
        json.loads(line.removeprefix("data: "))
        for line in streamed.text.splitlines()
        if line.startswith("data: ") and '"done"' in line
    )
    assert streamed_done["reply"]["policyUnavailable"] is True


@pytest.mark.parametrize(
    ("suffix", "trace", "traffic", "mode"),
    [
        ("/stream", "storefront-request", "runtime", "stream"),
        ("/stream", "eval-v3-orders-id-run", "eval_v3", "stream"),
        ("", "eval-v3-rag-run", "eval_v3", "sync"),
    ],
)
def test_mall_graph_traces_keep_request_and_traffic_metadata(monkeypatch, suffix, trace, traffic, mode):
    client = mock_client(monkeypatch)
    monkeypatch.setenv("MALL_SUPPORT_MODE", "qwen")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_API_KEY", SecretStr("test"))
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_BASE_URL", "https://example.test")
    monkeypatch.setattr(mall_internal.settings, "DASHSCOPE_MODEL", "test-qwen")
    graph = mall_support_agent.build_mall_support_graph(
        ScriptedQwen(responses=[AIMessage(content="测试回复")])
    )
    monkeypatch.setattr(mall_support_agent, "mall_graph", lambda: graph)

    with collect_runs() as collector:
        response = client.post(URL + suffix, json=snapshot("您好"), headers={TRACE_HEADER: trace})

    assert response.status_code == 200
    assert response.headers[TRACE_HEADER] == trace
    run = next(run for run in collector.traced_runs if run.name == "mall-support")
    assert set(run.tags) >= {"mall-support", mode, "platform", f"env:{traffic}"}
    metadata = run.extra["metadata"]
    assert metadata["trace_id"] == trace
    assert metadata["request_id"] == "request"
    assert metadata["shop_id"] is None
    assert metadata["mode"] == mode
    assert metadata["traffic"] == traffic


def test_shop_policy_versions_are_scoped_and_immutable(monkeypatch, tmp_path):
    from uuid import uuid4

    monkeypatch.setenv("MALL_POLICY_INDEX_DIR", str(tmp_path))
    client = mock_client(monkeypatch)
    a1, a2, b1 = (str(uuid4()) for _ in range(3))

    def build(shop, version, shipping, answer):
        return client.put("/internal/mall/policy-index", json={
            "scope": {"shopId": shop, "versionId": version},
            "content": {
                "shipping": shipping, "carrier": "", "freeShipping": "", "afterSales": "",
                "faqs": [
                    {"question": "可以随单放留言卡吗", "answer": answer},
                    {"question": "如何取消订单", "answer": "随时都可以取消"},
                ],
            },
        })

    assert build("a", a1, "当日发货", "提供短留言").status_code == 204
    assert build("a", a2, "一天内发货", "提供长留言").status_code == 204
    assert build("b", b1, "两天内发货", "暂无留言卡").status_code == 204
    assert build("a", a1, "覆盖旧版", "错误配置").status_code == 503

    def ask(shop, version, question, scoped=True):
        payload = snapshot(question, policyScope={"shopId": shop, "versionId": version}, orders=[])
        if scoped:
            payload["shopId"] = shop
            payload["enabledShops"] = [item for item in payload["enabledShops"] if item["shopId"] == shop]
        response = client.post(URL, json=payload)
        assert response.status_code == 200, response.text
        return response.json()

    assert ask("a", a1, "这家店多久发货")["reply"] == "当日发货"
    answer = ask("a", a2, "可以随单放留言卡吗")
    assert answer["reply"] == "提供长留言"
    assert answer["citations"] == [{
        "title": "可以随单放留言卡吗", "source": "青屿文具 · 店铺政策", "shopId": "a", "versionId": a2,
    }]
    assert ask("a", a1, "可以随单放留言卡吗")["reply"] == "提供短留言"
    assert ask("b", b1, "山岚杂货可以随单放留言卡吗", scoped=False)["reply"] == "暂无留言卡"
    assert ask("b", a1, "一般多久发货")["policyUnavailable"]
    protected = ask("a", a2, "如何取消订单")
    assert protected["citations"][0]["source"] == "平台政策"
    assert "待发货" in protected["reply"]


def test_shop_dense_search_uses_only_requested_version(monkeypatch, tmp_path):
    from uuid import uuid4

    from customer_support import shop_policy

    class Embeddings:
        def embed_documents(self, texts):
            return [[1.0, 0.0] for _ in texts]

        def embed_query(self, text):
            return [1.0, 0.0]

    monkeypatch.setenv("MALL_POLICY_INDEX_DIR", str(tmp_path))
    monkeypatch.setattr(shop_policy, "embeddings", Embeddings)
    for shop in ("a", "b"):
        scope = shop_policy.PolicyScope(shop_id=shop, version_id=uuid4())
        shop_policy.build_index(shop_policy.PolicyBuild(
            scope=scope,
            content=shop_policy.Content(shipping="", carrier="", free_shipping="", after_sales="",
                                       faqs=[shop_policy.FAQ(question="可加卡片吗", answer=shop)]),
        ), dense=True)
        if shop == "a":
            target = scope
    assert [hit["content"] for hit in shop_policy.search(target, "贺词", dense=True)] == ["a"]


def test_product_context_is_for_the_linked_shop_only(monkeypatch):
    client = mock_client(monkeypatch)
    turn = snapshot("这款商品的规格是什么", shopId="a", orders=[])
    turn["enabledShops"] = turn["enabledShops"][:1]
    turn["product"] = {
        "id": "product-a", "shopId": "a", "name": "青屿直尺",
        "description": "长度 15 厘米。", "variants": [],
    }
    answer = client.post(URL, json=turn)
    assert answer.status_code == 200
    assert "长度 15 厘米" in answer.json()["reply"]

    turn["product"]["shopId"] = "b"
    assert client.post(URL, json=turn).status_code == 422


@pytest.mark.asyncio
@pytest.mark.parametrize(("message", "expected"), [
    ("蓝色笔记本没收到货，帮我申请仅退款。", "prepare_after_sale_application"),
    ("蓝色笔记本没收到货，帮我申请售后。", None),
])
async def test_after_sale_lookup_routes_to_preparation_only_with_type_and_reason(message, expected):
    from customer_support.mall_tools import ApplicationItemSelected

    request = ModelRequest(
        model=ScriptedQwen(responses=[AIMessage(content="unused")]),
        messages=[HumanMessage(content=message), ToolMessage(
            content="selected_after_sale_line", tool_call_id="lookup",
            artifact=ApplicationItemSelected(line_number=2, selected_order_number=ORDER_A),
        )],
        tools=MALL_TOOLS,
        runtime=Runtime(context=MallChat.model_validate(snapshot(message))),
    )

    async def handler(updated):
        assert updated.tool_choice == expected
        return ModelResponse(result=[AIMessage(content="ok")])

    await deterministic_tool_routing.awrap_model_call(request, handler)
