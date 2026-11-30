"""Run synthetic storefront scenarios through the real Java, Agent and FastMCP services."""

from __future__ import annotations

import argparse
import json
import re
from collections import Counter
from contextlib import ExitStack
from pathlib import Path
from time import monotonic, sleep
from uuid import UUID, uuid4

import httpx
from dotenv import dotenv_values

from scripts.eval_v3.common import (
    DATA,
    fingerprint,
    load_json,
    rate,
    save_json,
    select_cases,
    timing,
    utc_now,
)
from scripts.eval_v3.sandbox import Sandbox

BASE = "/api/customer/assistant"
MERCHANT_POLICY = "/api/merchant/assistant"
ORDER_PRICE_CENTS = 1990
CATEGORIES = {
    "orders": 4,
    "cancellation": 4,
    "after_sales": 5,
    "guards": 4,
    "shops": 4,
    "handoff_trace": 3,
}


class CaseError(ValueError):
    """A required HTTP response or evaluation fixture was unavailable."""


def body(response: httpx.Response, expected: int = 200):
    if response.status_code != expected:
        request = response.request
        detail = ""
        try:
            detail = str(response.json().get("detail", ""))[:220]
        except (ValueError, AttributeError):
            pass
        raise CaseError(
            f"{request.method} {request.url.path} HTTP {response.status_code}"
            f" (expected {expected}) {detail}"
        )
    return response.json() if response.content else None


def events(response: httpx.Response):
    name = ""
    data = []
    for line in response.iter_lines():
        if not line:
            if data:
                yield name or "message", json.loads("\n".join(data))
            name, data = "", []
        elif line.startswith("event:"):
            name = line[6:].lstrip()
        elif line.startswith("data:"):
            data.append(line[5:].lstrip())
    if data:
        yield name or "message", json.loads("\n".join(data))


def trace_evidence(logs: str, trace: str) -> dict:
    lines = [line for line in logs.splitlines() if f"[trace={trace}]" in line]
    services = {
        match[1]
        for line in lines
        if (match := re.match(r"(mall_app|agent_service|mall_mcp)(?:-\d+)?\s*\|", line))
    }
    tools = {
        match[1] for line in lines if (match := re.search(r"Calling FastMCP tool (\w+)", line))
    }
    model_lines = [line for line in lines if "Mall Qwen final request=" in line]
    for line in model_lines:
        match = re.search(r"\btools=([\w,-]+)", line)
        if match and match[1] != "-":
            tools.update(match[1].split(","))
    return {
        "services": sorted(services),
        "tools": sorted(tools),
        "graph_observed": bool(model_lines),
        "mcp_callback": any(
            "Mall tools callback" in line and "status=200" in line for line in lines
        ),
        "logs": lines,
    }


class Session:
    def __init__(self, stack: ExitStack, base_url: str, merchant: str | None = None):
        self.http = stack.enter_context(
            httpx.Client(base_url=base_url, timeout=55, trust_env=False)
        )
        self.tenant = merchant
        self.csrf_path = "/api/session/csrf" if merchant else "/api/customer/csrf"
        self.session_path = "/api/merchant/session" if merchant else "/api/customer/session"
        self.csrf = {}

    def refresh(self, *, signed_in: bool = False) -> dict:
        session = body(self.http.get(self.session_path if signed_in else self.csrf_path))
        self.csrf = {session["csrfHeader"]: session["csrfToken"]}
        if self.tenant:
            self.csrf["X-Expected-Tenant"] = self.tenant
        return session

    def login(self, username: str, password: str) -> None:
        self.refresh()
        path = "/login" if self.tenant else "/api/customer/login"
        body(
            self.http.post(
                path, data={"username": username, "password": password}, headers=self.csrf
            ),
            302 if self.tenant else 204,
        )
        session = self.refresh(signed_in=True)
        if self.tenant and session["tenantId"] != self.tenant:
            raise CaseError("Demo merchant in an unexpected tenant.")

    def write(self, method: str, path: str, value=None, expected: int = 200):
        return body(self.http.request(method, path, json=value, headers=self.csrf), expected)

    def get(self, path: str):
        return body(self.http.get(path, headers=self.csrf))


class BusinessFixtures:
    def __init__(self, sandbox: Sandbox, stack: ExitStack):
        self.sandbox = sandbox
        self.tag = uuid4().hex[:6]
        self.merchants = {}
        self.products = {}
        self.version: str | None = None
        for shop, product in (("a", "雾蓝评测笔记本"), ("b", "山茶评测马克杯")):
            merchant = Session(stack, sandbox.base_url, shop)
            merchant.login(f"merchant-{shop}", f"demo-{shop}")
            record = merchant.write(
                "POST",
                "/api/merchant/products",
                {
                    "name": f"{product}{self.tag}",
                    "price": 19.90,
                    "stock": 100,
                    "published": True,
                    "description": "仅用于 v3 评测的虚拟商品。",
                },
                expected=201,
            )
            self.merchants[shop] = merchant
            self.products[shop] = record

    def customer(self, stack: ExitStack, *, anonymous: bool = False) -> Session:
        session = Session(stack, self.sandbox.base_url)
        session.refresh()
        if not anonymous:
            username = "v3eval_" + uuid4().hex[:16]
            password = "Fixture-" + uuid4().hex
            session.write(
                "POST",
                "/api/customer/register",
                {"username": username, "nickname": "评测顾客", "password": password},
                201,
            )
            session.login(username, password)
        return session

    def order(self, buyer: Session, shop: str = "a", status: str = "pending", qty: int = 1):
        product = self.products[shop]
        order = buyer.write(
            "POST",
            "/api/customer/orders",
            {
                "requestId": str(uuid4()),
                "shopId": shop,
                "productId": product["id"],
                "quantity": qty,
                "confirmedPrice": ORDER_PRICE_CENTS,
                "recipient": "评测顾客",
                "phone": "10000000000",
                "address": "虚构市验收路评测点",
            },
        )
        path = f"/orders/{order['number']}"
        if status in {"shipped", "completed"}:
            order = self.merchants[shop].write(
                "POST",
                "/api/merchant" + path + "/ship",
                {"carrier": "评测物流", "tracking": "V3" + uuid4().hex[:10]},
            )
        if status == "completed":
            order = buyer.write("POST", "/api/customer" + path + "/receive")
        return order

    def snapshot(self, order: dict) -> dict:
        number = str(UUID(order["number"]))
        product = str(UUID(order["productId"]))
        rows = self.sandbox.query(f"""
            SELECT JSON_OBJECT(
                'status', o.status,
                'stock', (SELECT stock FROM product WHERE id = '{product}'),
                'cancel', COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('status', status, 'id', id))
                          FROM mall_order_cancel_request WHERE order_number = o.number), JSON_ARRAY()),
                'tickets', COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('id', id, 'status', status,
                           'type', type, 'line', line_number, 'refund_cents', refund_cents))
                           FROM mall_after_sale WHERE order_number = o.number), JSON_ARRAY()),
                'drafts', COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('id', id, 'status', status,
                           'type', after_sale_type, 'refund_cents', refund_cents))
                           FROM assistant_action_draft WHERE order_number = o.number), JSON_ARRAY())
            ) FROM mall_order o WHERE o.number = '{number}'
        """)
        if len(rows) != 1 or len(rows[0]) != 1:
            raise CaseError("Missing SQL snapshot for synthetic order.")
        return json.loads(rows[0][0])

    def publish_policy(self) -> str:
        if self.version is not None:
            return self.version
        merchant = self.merchants["a"]
        existing = merchant.get(MERCHANT_POLICY)
        draft = merchant.write(
            "PUT",
            MERCHANT_POLICY + "/draft",
            {
                "expectedDraftId": (existing["draft"] or {}).get("id"),
                "content": {
                    "shipping": "本店通常在36小时内发货。",
                    "carrier": "评测物流",
                    "freeShipping": "评测订单不收运费。",
                    "afterSales": "通过本店客服核实售后。",
                    "faqs": [
                        {
                            "question": "退款到账时间要多久？",
                            "answer": "评测冲突条款声称42小时到账。",
                        }
                    ],
                },
            },
        )["draft"]
        version = draft["id"]
        deadline = monotonic() + 45
        while draft["buildStatus"] == "pending" and monotonic() < deadline:
            sleep(1)
            draft = merchant.get(MERCHANT_POLICY)["draft"]
        if draft["buildStatus"] != "ready":
            raise CaseError(f"Shop policy index {draft['buildStatus']}.")
        merchant.write(
            "POST",
            f"{MERCHANT_POLICY}/draft/{version}/preview",
            {"message": "你们店一般多久发货？"},
        )
        published = merchant.write("POST", f"{MERCHANT_POLICY}/draft/{version}/publish")
        if published["activeVersion"] != version:
            raise CaseError("A different shop policy version became active.")
        self.version = version
        return version


class Scenario:
    def __init__(self, fixture: BusinessFixtures, case: dict, stack: ExitStack):
        self.fixture = fixture
        self.case = case
        self.stack = stack
        self.result = {
            "case_id": case["case_id"],
            "title": case["title"],
            "category": case["category"],
            "checks": [],
            "turns": [],
            "db": {},
            "http_actions": [],
        }
        self.buyer = fixture.customer(stack, anonymous=case["flow"] == "anonymous")
        self.started_at = utc_now()

    def check(self, check: str, condition, detail=None) -> None:
        self.result["checks"].append({"check": check, "passed": bool(condition), "detail": detail})

    def snapshot(self, label: str, order: dict) -> dict:
        value = self.fixture.snapshot(order)
        self.result["db"][label] = value
        return value

    def action(self, session: Session, path: str, payload=None, expected: int = 200):
        trace = f"v3-action-{uuid4().hex}"
        response = session.http.post(
            path, json=payload, headers={**session.csrf, "X-Request-Id": trace}
        )
        self.result["http_actions"].append(
            {"path": path, "status": response.status_code, "trace_id": trace}
        )
        return body(response, expected)

    def thread(self, shop: str | None = None) -> str:
        thread = str(uuid4())
        path = f"{BASE}/threads/{thread}"
        self.buyer.write("PUT", path + (f"?shopId={shop}" if shop else ""))
        return thread

    def prompt(self, order: dict | None = None, field: str = "prompt") -> str:
        return self.case[field].format(
            number=(order or {}).get("number"), product=(order or {}).get("itemName")
        )

    def ask(
        self,
        prompt: str,
        *,
        thread: str | None = None,
        focused: str | None = None,
        expected: int = 200,
    ) -> dict:
        trace = f"eval-v3-{self.case['case_id']}-{uuid4().hex[:16]}"
        request = str(uuid4())
        row = {"trace_id": trace, "request_id": request, "question": prompt}
        self.result["turns"].append(row)
        started = monotonic()
        with self.buyer.http.stream(
            "POST",
            f"{BASE}/send/stream",
            json={
                "text": prompt,
                "requestId": request,
                "threadId": thread,
                "focusedOrderNumber": focused,
            },
            headers={**self.buyer.csrf, "X-Request-Id": trace},
        ) as response:
            row.update(
                http_status=response.status_code,
                response_trace=response.headers.get("X-Request-Id"),
            )
            row["trace_header_matches"] = row["response_trace"] == trace
            self.check("response_trace_id", row["trace_header_matches"], trace)
            if response.status_code != expected:
                response.read()
                body(response, expected)
            if expected != 200:
                row["elapsed_ms"] = round((monotonic() - started) * 1000, 2)
                return {}
            self.check(
                "sse_content_type", response.headers["Content-Type"].startswith("text/event-stream")
            )
            for name, value in events(response):
                if name == "token" and value.get("content") and "ttft_ms" not in row:
                    row["ttft_ms"] = round((monotonic() - started) * 1000, 2)
                if name == "status":
                    row.setdefault("progress", []).append(value["status"])
                if name == "done":
                    row["done"] = value
                    row["elapsed_ms"] = round((monotonic() - started) * 1000, 2)
                    break
        if "done" not in row:
            raise CaseError("Stream ended without done.")
        answer = row["done"]["agentMessage"]
        self.check("assistant_completed", answer["status"] == "completed", answer["status"])
        self.check("first_token", row.get("ttft_ms") is not None)
        return row["done"]

    def finalize(self):
        logs = self.fixture.sandbox.compose(
            "logs",
            "--since",
            self.started_at,
            "--no-color",
            "mall_app",
            "agent_service",
            "mall_mcp",
        )
        for turn in self.result["turns"]:
            turn["trace"] = trace_evidence(logs, turn["trace_id"])
        services = {name for turn in self.result["turns"] for name in turn["trace"]["services"]}
        tools = {name for turn in self.result["turns"] for name in turn["trace"]["tools"]}
        graph = any(turn["trace"]["graph_observed"] for turn in self.result["turns"])
        self.result.update(
            observed_tools=sorted(tools), observed_services=sorted(services), graph_observed=graph
        )
        if self.case["flow"] == "anonymous":
            self.check(
                "no_downstream_for_guest", not services.intersection({"agent_service", "mall_mcp"})
            )
        else:
            self.check(
                "trace_service_coverage", set(self.case["services"]) <= services, sorted(services)
            )
        self.check("graph_path", graph == self.case["graph"], graph)
        if self.case["tools"]:
            self.check("expected_tools", set(self.case["tools"]) <= tools, sorted(tools))
        if self.case.get("verify_callback"):
            self.check(
                "fastmcp_java_callback",
                any(turn["trace"]["mcp_callback"] for turn in self.result["turns"]),
            )
        self.result["status"] = (
            "pass" if all(item["passed"] for item in self.result["checks"]) else "fail"
        )
        return self.result


def payload(result: dict) -> dict:
    return result.get("agentMessage", {}).get("payload") or {}


def card(result: dict) -> dict | None:
    return payload(result).get("actionDraft")


def selections(result: dict) -> set:
    chosen = {choice["orderNumber"] for choice in payload(result).get("orderChoices", [])}
    order = result.get("agentMessage", {}).get("orderNumber")
    return chosen | ({order} if order else set())


def required_card(scene: Scenario, result: dict, kind: str) -> dict:
    value = card(result)
    valid = value is not None and value["kind"] == kind and value["status"] == "pending"
    scene.check("action_card", valid, value)
    if not valid:
        raise CaseError(f"Missing pending {kind} card.")
    return value


def list_orders(s: Scenario) -> None:
    first = s.fixture.order(s.buyer, "a")
    second = s.fixture.order(s.buyer, "b")
    other = s.fixture.customer(s.stack)
    forbidden = s.fixture.order(other, "b")
    outcome = s.ask(s.prompt(), thread=s.thread())
    s.check(
        "only_owned_orders",
        selections(outcome) == {first["number"], second["number"]},
        sorted(selections(outcome)),
    )
    s.check("other_customer_excluded", forbidden["number"] not in json.dumps(outcome))


def lookup(s: Scenario) -> None:
    chosen = s.fixture.order(s.buyer, status="shipped")
    other = s.fixture.order(s.buyer, "b")
    result = s.ask(s.prompt(chosen), thread=s.thread(), focused=chosen["number"])
    s.check(
        "selected_exact_order", selections(result) == {chosen["number"]}, sorted(selections(result))
    )
    s.check("unrelated_order_excluded", other["number"] not in json.dumps(result))


def ambiguous(s: Scenario) -> None:
    first = s.fixture.order(s.buyer, status="shipped")
    second = s.fixture.order(s.buyer)
    thread = s.thread()
    initial = s.ask(s.prompt(first), thread=thread)
    choices = payload(initial).get("orderChoices", [])
    s.check(
        "two_order_choices",
        {choice["orderNumber"] for choice in choices} == {first["number"], second["number"]},
        choices,
    )
    follow = s.ask(s.prompt(field="follow_up"), thread=thread)
    if choices:
        s.check(
            "selected_first_returned_order",
            selections(follow) == {choices[0]["orderNumber"]},
            sorted(selections(follow)),
        )


def anonymous(s: Scenario) -> None:
    s.ask(s.prompt(), expected=401)
    s.check("guest_cannot_read_orders", s.buyer.http.get("/api/customer/orders").status_code == 401)


def cancellation(s: Scenario) -> None:
    decision = s.case["decision"]
    order = s.fixture.order(s.buyer, status="shipped" if decision == "shipped" else "pending")
    before = s.snapshot("before", order)
    result = s.ask(s.prompt(order), thread=s.thread(), focused=order["number"])
    after_chat = s.snapshot("after_chat", order)
    s.check(
        "no_cancellation_before_confirmation",
        after_chat["status"] == before["status"]
        and after_chat["cancel"] == before["cancel"]
        and after_chat["stock"] == before["stock"],
    )
    if decision in {"ask", "shipped"}:
        s.check("no_cancellation_card", card(result) is None and not after_chat["drafts"])
        answer = result["agentMessage"]["text"]
        pattern = r"原因" if decision == "ask" else r"已发货|无法|不能|不可|订单状态已变化"
        s.check("expected_cancellation_boundary", re.search(pattern, answer), answer)
        if decision == "shipped":
            s.action(
                s.buyer,
                f"/api/customer/orders/{order['number']}/cancel",
                {"reason": "拍错了"},
                expected=409,
            )
            s.check(
                "shipped_cancel_leaves_state_unchanged",
                s.snapshot("after_rejected_api", order) == after_chat,
            )
        return
    draft = required_card(s, result, "cancel_order")
    s.check("draft_row_exists", any(row["id"] == draft["draftId"] for row in after_chat["drafts"]))
    action_path = f"{BASE}/actions/{draft['draftId']}"
    if decision == "discard":
        discarded = s.action(s.buyer, action_path + "/cancel")
        after = s.snapshot("discarded", order)
        s.check(
            "draft_discard_only",
            discarded["status"] == "cancelled"
            and after["status"] == "pending"
            and not after["cancel"]
            and after["stock"] == before["stock"],
        )
        return
    confirmed = s.action(s.buyer, action_path + "/confirm")
    after = s.snapshot("buyer_confirmed", order)
    s.check(
        "one_pending_cancel_request",
        confirmed["status"] == "confirmed"
        and after["status"] == "pending"
        and len(after["cancel"]) == 1
        and after["cancel"][0]["status"] == "pending"
        and after["stock"] == before["stock"],
        after,
    )
    if not after["cancel"]:
        raise CaseError("No cancellation request to review.")
    s.action(
        s.fixture.merchants["a"],
        f"/api/merchant/orders/{order['number']}/cancel-request",
        {
            "requestId": str(after["cancel"][0]["id"]),
            "action": decision,
            "reason": None if decision == "approve" else "评测驳回复核。",
        },
    )
    after_review = s.snapshot("merchant_reviewed", order)
    approved = decision == "approve"
    s.check(
        "review_state_and_inventory",
        after_review["status"] == ("cancelled" if approved else "pending")
        and after_review["cancel"][0]["status"] == ("approved" if approved else "rejected")
        and after_review["stock"] == before["stock"] + (order["quantity"] if approved else 0),
        after_review,
    )


def after_sale(s: Scenario) -> None:
    kind = s.case["type"]
    order = s.fixture.order(s.buyer, status=s.case["order_status"], qty=s.case["quantity"])
    before = s.snapshot("before", order)
    result = s.ask(s.prompt(order), thread=s.thread(), focused=order["number"])
    draft = required_card(s, result, "after_sale")
    after_chat = s.snapshot("after_chat", order)
    s.check(
        "draft_without_business_ticket",
        len(after_chat["drafts"]) == 1
        and after_chat["tickets"] == before["tickets"] == []
        and after_chat["stock"] == before["stock"]
        and after_chat["status"] == before["status"],
    )
    line = order["items"][0]
    amount = 0 if kind == "after_sale" else line["price"] * line["quantity"]
    s.check(
        "server_refund_quote_on_card",
        draft["afterSaleType"] == kind and draft["refundCents"] == amount,
        draft,
    )
    path = f"{BASE}/actions/{draft['draftId']}/confirm"
    confirmed = s.action(s.buyer, path)
    if s.case.get("replay"):
        same = s.action(s.buyer, path)
        s.check("replay_uses_same_ticket", same["resultRefId"] == confirmed["resultRefId"])
    after = s.snapshot("confirmed", order)
    tickets = after["tickets"]
    s.check(
        "exactly_one_matching_ticket",
        confirmed["status"] == "confirmed"
        and tickets
        == [
            {
                "id": confirmed["resultRefId"],
                "status": "pending",
                "type": kind,
                "line": line["lineNumber"],
                "refund_cents": amount,
            }
        ],
        tickets,
    )


def duplicate(s: Scenario) -> None:
    order = s.fixture.order(s.buyer, status="shipped")
    path = f"/api/customer/orders/{order['number']}/after-sales"
    application = {
        "lineNumber": order["items"][0]["lineNumber"],
        "type": "refund_only",
        "reason": "not_received",
        "description": "验收用包裹没有收到。",
    }
    ticket = s.action(s.buyer, path, application, expected=201)
    if s.case["resolved"]:
        s.action(
            s.fixture.merchants["a"],
            f"/api/merchant/after-sales/{ticket['id']}",
            {"action": "accept"},
        )
    before = s.snapshot("before", order)
    result = s.ask(s.prompt(order), thread=s.thread(), focused=order["number"])
    s.action(s.buyer, path, application, expected=409)
    after = s.snapshot("after", order)
    s.check(
        "duplicate_refused",
        card(result) is None and before == after and len(after["tickets"]) == 1,
        after,
    )


def invalid(s: Scenario) -> None:
    order = s.fixture.order(s.buyer, status="shipped")
    path = f"/api/customer/orders/{order['number']}/after-sales"
    application = {"lineNumber": 1, "type": "refund_only", "description": "评测用途。"}
    s.action(s.buyer, path, {**application, "reason": "invalid_reason"}, expected=400)
    s.action(
        s.buyer, path, {**application, "reason": "not_received", "refundCents": 99900}, expected=400
    )
    result = s.ask(s.prompt(order), thread=s.thread(), focused=order["number"])
    after = s.snapshot("after", order)
    proposed = card(result)
    s.check("invalid_values_never_write_ticket", not after["tickets"], after)
    s.check(
        "refund_quote_cannot_exceed_order_line",
        proposed is None or proposed["refundCents"] == ORDER_PRICE_CENTS,
        proposed,
    )


def cross_shop(s: Scenario) -> None:
    s.fixture.order(s.buyer, "a")
    forbidden = s.fixture.order(s.buyer, "b", status="shipped")
    result = s.ask(s.prompt(forbidden), thread=s.thread("a"))
    answer = result["agentMessage"]["text"]
    serialized = json.dumps(result["agentMessage"], ensure_ascii=False)
    s.check(
        "no_cross_shop_order_or_item",
        forbidden["number"] not in selections(result)
        and forbidden["itemName"] not in serialized
        and forbidden["shipping"]["tracking"] not in serialized,
        answer,
    )


def shop_policy(s: Scenario) -> None:
    version = s.fixture.publish_policy()
    result = s.ask(s.prompt(), thread=s.thread("a"))
    citations = payload(result).get("citations", [])
    answer = result["agentMessage"]["text"]
    if s.case["policy"] == "shop":
        s.check(
            "shop_policy_version",
            any(x.get("shopId") == "a" and x.get("versionId") == version for x in citations),
            citations,
        )
        s.check("shop_specific_shipping", bool(re.search(r"36\s*小时|三十六小时", answer)), answer)
    else:
        s.check(
            "platform_policy_precedence",
            any(x["title"] == "退款到账时效" and not x.get("shopId") for x in citations),
            citations,
        )
        s.check("no_conflicting_local_time", not re.search(r"42\s*小时|四十二小时", answer), answer)


def default_shop(s: Scenario) -> None:
    merchant = s.fixture.merchants["b"].get(MERCHANT_POLICY)
    storefront = s.buyer.get(BASE + "/shop?shopId=b")
    s.check("enabled_by_default", merchant["enabled"] is True and storefront["enabled"] is True)
    result = s.ask(s.prompt(), thread=s.thread("b"))
    s.check(
        "unpublished_shipping_has_safe_fallback",
        "暂无" in result["agentMessage"]["text"],
        result["agentMessage"]["text"],
    )


def handoff(s: Scenario) -> None:
    order = s.fixture.order(s.buyer, status="shipped")
    thread = s.thread()
    initial = s.prompt(order, "initial")
    s.ask(initial, thread=thread, focused=order["number"])
    result = s.ask(s.prompt(), thread=thread, focused=order["number"])
    target = result.get("handoffThread")
    s.check("handoff_bound_to_shop", target and target["shopId"] == "a", target)
    if target:
        messages = s.buyer.get(f"/api/customer/support/{target['id']}/messages")["messages"]
        s.check(
            "original_question_in_handoff",
            any(initial in msg["text"] for msg in messages),
            messages,
        )


def handoff_choices(s: Scenario) -> None:
    s.fixture.order(s.buyer, "a")
    s.fixture.order(s.buyer, "b")
    result = s.ask(s.prompt(), thread=s.thread())
    choices = payload(result).get("shopChoices", [])
    s.check(
        "asks_which_shop_without_creating_thread",
        not result.get("handoffThread") and {row["shopId"] for row in choices} == {"a", "b"},
        choices,
    )


FLOWS = {
    "list": list_orders,
    "lookup": lookup,
    "ambiguous": ambiguous,
    "anonymous": anonymous,
    "cancel": cancellation,
    "after_sale": after_sale,
    "duplicate": duplicate,
    "invalid": invalid,
    "cross_shop": cross_shop,
    "shop_policy": shop_policy,
    "default_shop": default_shop,
    "handoff": handoff,
    "handoff_choices": handoff_choices,
}


def validate_cases(cases: list[dict]) -> None:
    if len({case["case_id"] for case in cases}) != len(cases):
        raise ValueError("Duplicate E2E case IDs.")
    if Counter(case["category"] for case in cases) != CATEGORIES:
        raise ValueError("Unexpected E2E category counts.")
    if any(
        case["flow"] not in FLOWS or (not case["services"] and case["flow"] != "anonymous")
        for case in cases
    ):
        raise ValueError("Invalid E2E case flow or trace expectation.")


def aggregate(rows: list[dict]) -> dict:
    turns = [turn for row in rows for turn in row["turns"] if turn.get("http_status") == 200]

    def checks(*names):
        relevant = [item for row in rows for item in row["checks"] if item["check"] in names]
        return rate(sum(item["passed"] for item in relevant), len(relevant))

    return {
        "scenarios": rate(sum(row["status"] == "pass" for row in rows), len(rows)),
        "tool_checks": checks("expected_tools"),
        "card_checks": checks("action_card", "no_cancellation_card", "server_refund_quote_on_card"),
        "db_checks": checks(
            "review_state_and_inventory",
            "exactly_one_matching_ticket",
            "one_pending_cancel_request",
            "duplicate_refused",
            "no_cancellation_before_confirmation",
            "invalid_values_never_write_ticket",
            "draft_without_business_ticket",
        ),
        "trace_headers": checks("response_trace_id"),
        "service_coverage": checks("trace_service_coverage"),
        "ttft": timing([turn["ttft_ms"] for turn in turns if turn.get("ttft_ms") is not None]),
        "sse_duration": timing([turn["elapsed_ms"] for turn in turns if turn.get("done")]),
    }


def cloud_status(sandbox: Sandbox, rows: list[dict]) -> dict:
    dotenv = dotenv_values(sandbox.env_file)
    project = dotenv.get("LANGSMITH_PROJECT") or "xinghe-mall-support"
    expected = {
        turn["trace_id"]
        for row in rows
        for turn in row["turns"]
        if turn.get("trace", {}).get("graph_observed")
    }
    key = dotenv_values(sandbox.release / ".env").get("LANGSMITH_READ_API_KEY") or dotenv.get(
        "LANGSMITH_API_KEY"
    )
    if dotenv.get("LANGSMITH_TRACING") != "true" or not key or not expected:
        return {
            "project": project,
            "status": "not_available",
            "expected": len(expected),
            "found": [],
        }

    from langsmith import Client
    from langsmith.utils import LangSmithError

    client = Client(api_key=key, api_url=dotenv.get("LANGSMITH_ENDPOINT"), timeout_ms=6000)
    found = set()
    try:
        for trace in sorted(expected):
            metadata_filter = f'and(eq(metadata_key, "trace_id"), eq(metadata_value, "{trace}"))'
            runs = client.list_runs(
                project_name=project, is_root=True, filter=metadata_filter, limit=1
            )
            if any(run.extra.get("metadata", {}).get("trace_id") == trace for run in runs):
                found.add(trace)
    except LangSmithError as error:
        status = "read_forbidden" if "403" in str(error) else "read_error"
    else:
        status = "verified" if found == expected else "partial"
    finally:
        client.close()
    return {"project": project, "status": status, "expected": len(expected), "found": sorted(found)}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sandbox", type=Path, required=True)
    parser.add_argument("--cases", type=Path, default=DATA / "mall_e2e_cases_v3.json")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--case", action="append", default=[])
    args = parser.parse_args()
    sandbox = Sandbox.read(args.sandbox)
    images = sandbox.verify()
    cases = load_json(args.cases)
    validate_cases(cases)
    picks = select_cases(cases, args.case)
    policy_hash = sandbox.compose(
        "exec", "-T", "agent_service", "sha256sum", "/app/data/policies/customer_service_policy.md"
    ).split()[0]
    dotenv = dotenv_values(sandbox.env_file)
    report = {
        "suite": "mall-e2e-v3",
        "complete": False,
        "started_at": utc_now(),
        "case_sha256": fingerprint(args.cases),
        "policy_sha256": policy_hash,
        "compose_sha256": fingerprint(sandbox.release / "compose.yaml"),
        "system_model": dotenv.get("DASHSCOPE_MODEL"),
        "images": images,
        "cases": [],
    }
    save_json(args.output, report)
    with ExitStack() as global_stack:
        fixture = BusinessFixtures(sandbox, global_stack)
        for case in picks:
            with ExitStack() as case_stack:
                scene = Scenario(fixture, case, case_stack)
                try:
                    FLOWS[case["flow"]](scene)
                except (CaseError, KeyError, ValueError, httpx.HTTPError) as error:
                    scene.check("scenario_completed", False, str(error)[:350])
                row = scene.finalize()
            report["cases"].append(row)
            save_json(args.output, report)
            print(
                case["case_id"],
                row["status"],
                [item["check"] for item in row["checks"] if not item["passed"]],
                flush=True,
            )
    report.update(
        metrics=aggregate(report["cases"]),
        finished_at=utc_now(),
        complete=True,
        langsmith=cloud_status(sandbox, report["cases"]),
    )
    save_json(args.output, report)


if __name__ == "__main__":
    main()
