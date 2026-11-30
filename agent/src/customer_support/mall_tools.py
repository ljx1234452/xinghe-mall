"""Read-only tools for the authenticated mall snapshot."""

import re
import unicodedata
from collections.abc import Callable, Iterator
from datetime import datetime, timedelta, timezone
from typing import Any, Literal, NamedTuple, Self

from langchain.tools import ToolRuntime, tool
from pydantic import BaseModel, ConfigDict, Field, model_validator
from pydantic.alias_generators import to_camel

from core import settings
from customer_support import mall_mcp_client, shop_policy
from customer_support.policy import load_policy_sections
from customer_support.rag import get_policy_knowledge_base
from mall_mcp.tools import AfterSaleReason, AfterSaleType


class MallModel(BaseModel):
    # 与 Java 后端内部接口约定 camelCase JSON 字段映射，并拒绝未声明的额外字段。
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")


class Shop(MallModel):
    shop_id: str
    shop_name: str


class OrderItem(MallModel):
    name: str
    variant: str | None = None
    quantity: int = Field(ge=1)


class Order(Shop):
    number: str
    status: Literal["pending", "shipped", "completed", "cancelled"]
    item_names: list[str] = Field(default_factory=list)
    items: list[OrderItem] = Field(default_factory=list)
    created_at: int | None = None
    carrier: str | None = None
    tracking: str | None = None
    shipped_at: int | None = None
    cancellation_pending: bool = False
    eligible_items: list[str] = Field(default_factory=list)
    active_after_sales: list[str] = Field(default_factory=list)
    refunded_items: list[str] = Field(default_factory=list)


class HistoryTurn(MallModel):
    user: str
    assistant: str


class ProductContext(MallModel):
    id: str
    shop_id: str
    name: str
    description: str | None = None
    variants: list[str]


class MallChat(MallModel):
    thread_id: str
    request_id: str
    message: str = Field(min_length=1, max_length=500)
    focused_order_number: str | None = None
    selected_order_number: str | None = None
    previous_order_number: str | None = None
    enabled_shops: list[Shop]
    orders: list[Order]
    orders_truncated: bool = False
    history: list[HistoryTurn] = Field(default_factory=list, max_length=4)
    shop_id: str | None = Field(default=None, min_length=1, max_length=32)

    policy_scope: shop_policy.PolicyScope | None = None
    product: ProductContext | None = None
    # 本轮 Java 签发的短期上下文凭证仅在内存中使用，禁止序列化输出或进入日志 repr。
    context_token: str | None = Field(default=None, repr=False, exclude=True)

    @model_validator(mode="after")
    def validate_shop_scope(self) -> Self:
        # 严格校验店铺会话越权边界：店铺级对话只能携带该店自身的商品、政策作用域与名下订单快照。
        if self.policy_scope is not None and self.policy_scope.shop_id not in {
            shop.shop_id for shop in self.enabled_shops
        }:
            raise ValueError("Policy scope must belong to an enabled shop")
        if self.product is not None and self.product.shop_id != self.shop_id:
            raise ValueError("Product must belong to the shop chat")
        if self.shop_id is None:
            return self
        if [shop.shop_id for shop in self.enabled_shops] != [self.shop_id]:
            raise ValueError("Shop-scoped chats require exactly their own enabled shop")
        if any(order.shop_id != self.shop_id for order in self.orders):
            raise ValueError("Order is outside the shop chat scope")
        numbers = {order.number for order in self.orders}
        references = (
            self.focused_order_number,
            self.selected_order_number,
            self.previous_order_number,
        )
        if any(ref is not None and ref not in numbers for ref in references):
            raise ValueError("Order reference is outside the shop chat snapshot")
        return self


class OrderChoice(Shop):
    order_number: str
    label: str


class ActionLink(MallModel):
    kind: Literal["order", "after-sale"]
    order_number: str


class Citation(MallModel):
    title: str
    source: str
    shop_id: str | None = None
    version_id: str | None = None


class Handoff(MallModel):
    shop_id: str
    order_number: str | None = None


class ActionDraftCard(MallModel):
    draft_id: str
    kind: Literal["cancel_order", "after_sale"]
    order_number: str
    shop_name: str
    item_summary: str
    after_sale_type: AfterSaleType | None = None
    refund_cents: int = Field(ge=0)
    reason: str
    description: str | None = None
    status: Literal["pending", "confirmed", "cancelled", "expired"]
    expires_at: int
    result_ref_id: str | None = None
    refund_succeeded: bool = False


class MallCards(MallModel):
    # 前端结构化交互卡片载荷（通过 LangChain ToolMessage.artifact 传递，与给模型的文本事实分离）。
    order_choices: list[OrderChoice] = Field(default_factory=list)
    shop_choices: list[Shop] = Field(default_factory=list)
    action_links: list[ActionLink] = Field(default_factory=list)
    citations: list[Citation] = Field(default_factory=list)
    selected_order_number: str | None = None
    handoff: Handoff | None = None
    suggest_human: bool = False
    policy_unavailable: bool = False
    action_draft: ActionDraftCard | None = None


class MallReply(MallCards):
    reply: str


class ApplicationItemSelected(MallCards):
    # 标记顾客已唯一定位待申请售后的商品明细行，供路由中间件第二跳直接触发 prepare 工具。
    line_number: int


class ApplicationItemChoices(MallCards):
    # 多件可售后商品无法消歧时携带候选名称列表，最终由 _finalize_reply 生成统一追问话术。
    items: list[str]


class SemanticOrderFallback(MallCards):
    # 关键词精确匹配无果时记录回退展示的近期订单号，供模型语义命中后补齐订单详情卡片。
    candidate_order_numbers: list[str]


UUID = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
ORDER_REF = re.compile(rf"(?<![0-9a-f])({UUID}|[0-9a-f]{{8}})(?![0-9a-f])", re.I)
STATUS = {"pending": "待发货", "shipped": "已发货", "completed": "已完成", "cancelled": "已取消"}


# content_and_artifact 双返回类型：(模型可见业务字典, 前端渲染所需的 MallCards 卡片对象)。
ToolResult = tuple[dict[str, Any], MallCards]
ORDER_LIST_LIMIT = 8
_PRODUCT_STEM = re.compile(r"([\u3400-\u9fff])(?:子|儿)$")
_COLLOQUIAL_PRODUCTS = re.compile(r"([尺杯本篮盒袋瓶垫盘碗罐盖夹筒包勺刷盆壶袜帽凳绳])(?:子|儿)")
_QUESTION_WORDS = re.compile(
    r"我的|我买(?:的|过)?|买过的?|想问(?:一下)?|请问|问一下|是什么|是哪[个种款]?|"
    r"多少|多长|多大|什么|哪个|哪款|规格|尺寸|容量|型号|颜色|发货|物流|运单|"
    r"订单|商品|可以|帮我|查询|查一下|怎么样|怎么|了[吗么]?|吗|呢|呀|啊"
)
_SPEC_QUESTION = re.compile(r"规格|尺寸|容量|型号|颜色|多长|多大|多少(?:毫[米升]|厘米|页)")
_ORDER_SPECIFIC = re.compile(r"发货|物流|运单|退款|退货|售后|取消|签收|地址|哪一单|哪笔|订单状态")
_FOCUSED_ITEM = re.compile(r"^(?:请问)?(?:我买的)?这(?:个|款|只|件)")
_ORDER_POSITION = re.compile(
    r"第\s*([一二三四五六七八九十]|[1-9][0-9]?)\s*(?:个(?:订单)?|笔(?:订单)?|单)(?:吧|呢)?[。!?]*"
)
_LIST_ROW = re.compile(r"^\s*(?:[-*•]\s+|[0-9]+(?:[.)]\s+|、\s*))")


class OrderListSelection(NamedTuple):
    reference: str | None
    question: str


def _normalize(text: str) -> str:
    return unicodedata.normalize("NFKC", text).casefold()


def _compact(text: str) -> str:
    return re.sub(r"[^\w]|_", "", _normalize(text))


def _spans(text: str) -> set[str]:
    return {
        word[i : i + 2]
        for word in re.findall(r"[\u3400-\u9fff]+", text)
        for i in range(len(word) - 1)
    }


def _item_names(order: Order) -> list[str]:
    return [
        f"{item.name} {item.variant}" if item.variant else item.name for item in order.items
    ] or order.item_names


def _product_label_score(query: str, *, keyword: bool) -> Callable[[str], int]:
    # 口语化商品名称打分器：剥离疑问虚词与“杯子->杯 / 尺子->尺”等儿化/后缀词干，按 4~1 分层评估匹配度。
    text = _normalize(query)
    compact = _compact(text)
    if not compact:
        return lambda _label: 0
    terms = {_compact(term) for term in _QUESTION_WORDS.split(text)}
    terms.discard("")
    stems = set(_COLLOQUIAL_PRODUCTS.findall(text))
    if keyword:
        stem = _PRODUCT_STEM.sub(r"\1", compact)
        if stem != compact or len(stem) == 1:
            stems.add(stem)
        terms.add(compact)
    overlaps = set().union(*(_spans(term) for term in terms))

    def label_score(label: str) -> int:
        name = _compact(label)
        if len(name) > 1 and name in compact:
            return 4
        if any(len(term) >= 2 and term in name for term in terms):
            return 3
        if any(stem in name for stem in stems):
            return 2
        return int(bool(overlaps & _spans(name)))

    return label_score


def _product_matches(
    orders: list[Order], query: str, *, keyword: bool, spec_question: bool
) -> list[Order]:
    # 在候选订单中按商品名与款式（variant 命中得最高 5 分）打分筛选最高分订单集合。
    compact = _compact(query)
    if not compact:
        return []
    label_score = _product_label_score(query, keyword=keyword)
    stem = _PRODUCT_STEM.sub(r"\1", compact)
    has_colloquial_product = bool(_COLLOQUIAL_PRODUCTS.search(_normalize(query))) or (
        keyword and (stem != compact or len(stem) == 1)
    )

    def item_score(item: OrderItem) -> int:
        score = label_score(item.name)
        if (score or not has_colloquial_product) and item.variant:
            variant = _compact(item.variant)
            if len(variant) > 1 and variant in compact:
                return 5
        return score

    def score(order: Order) -> tuple[int, set[tuple[str, str | None]]]:
        if keyword and compact in _compact(order.shop_name):
            return 4, set()
        if not order.items:
            return max((label_score(label) for label in order.item_names), default=0), set()
        matches = [(item_score(item), item) for item in order.items]
        best = max(value for value, _ in matches)
        return best, {(item.name, item.variant) for value, item in matches if value == best}

    ranked = [(score(order), order) for order in orders]
    best = max((match[0] for match, _ in ranked), default=0)
    winners = [(items, order) for (value, items), order in ranked if value == best] if best else []
    # 纯问商品规格且同店多笔订单买的是完全相同的单品与款式时，直接取最新一笔作参考，免去多余追问。
    if spec_question and len(winners) > 1:
        first_items, first_order = winners[0]
        if len(first_items) == 1 and all(
            items == first_items and order.shop_id == first_order.shop_id
            for items, order in winners
        ):
            return [max((order for _, order in winners), key=lambda order: order.created_at or 0)]
    return [order for _, order in winners]


def _by_reference(orders: list[Order], reference: str) -> list[Order]:
    reference = reference.strip().lower()
    if not ORDER_REF.fullmatch(reference):
        return []
    return [order for order in orders if order.number.lower().startswith(reference)]


def order_list_selection(chat: MallChat) -> OrderListSelection | None:
    position = _ORDER_POSITION.fullmatch(_normalize(chat.message).strip())
    if chat.selected_order_number or position is None:
        return None
    ordinal = position[1]
    index = int(ordinal) if ordinal.isascii() else "一二三四五六七八九十".index(ordinal) + 1
    for turn in reversed(chat.history):
        rows = [
            ORDER_REF.findall(line.lower()) for line in turn.assistant.splitlines()
            if _LIST_ROW.match(line)
        ]
        if len(rows) >= 2 and all(len(row) == 1 for row in rows):
            refs = [row[0] for row in rows]
            if len(set(refs)) == len(refs):
                return OrderListSelection(refs[index - 1] if index <= len(refs) else None, turn.user)
        # An earlier selection may have failed. Stay within that list's follow-ups.
        if not _ORDER_POSITION.fullmatch(_normalize(turn.user).strip()):
            break
    return None


def _known_order_prefix(chat: MallChat, reference: str) -> str | None:
    # Recover only a model-supplied UUID whose prefix occurs in the customer's snapshot.
    if len(reference) == 36 and ORDER_REF.fullmatch(reference):
        prefix = reference[:8]
        if _by_reference(chat.orders, prefix):
            return prefix
    return None


def _focused_item_order(chat: MallChat) -> list[Order]:
    if not chat.focused_order_number or not _FOCUSED_ITEM.search(_compact(chat.message)):
        return []
    text = _compact(chat.message)
    named_shops = {order.shop_id for order in chat.orders if _compact(order.shop_name) in text}
    eligible = [order for order in chat.orders if not named_shops or order.shop_id in named_shops]
    matches = _product_matches(eligible, chat.message, keyword=False, spec_question=False)
    return _by_reference(matches, chat.focused_order_number)


def order_candidates(
    chat: MallChat,
    order_ref: str | None = None,
    *,
    keyword: str | None = None,
    use_context: bool = True,
    prefer_previous: bool = False,
    fallback_to_all: bool = True,
) -> list[Order]:
    # 订单定位优先级：前端点选卡片 > 消息中显式单号 > 工具参数单号 > 店铺/商品名口语匹配 > 页面关联/上轮订单。
    if chat.selected_order_number and use_context:
        return _by_reference(chat.orders, chat.selected_order_number)
    references = ORDER_REF.findall(chat.message)
    if references:
        return [
            order
            for order in chat.orders
            if any(order.number.lower().startswith(ref.lower()) for ref in references)
        ]
    if use_context and (selection := order_list_selection(chat)):
        return _by_reference(chat.orders, selection.reference) if selection.reference else []
    if use_context and (focused := _focused_item_order(chat)):
        return focused
    if order_ref:
        exact = _by_reference(chat.orders, order_ref)
        prefix = _known_order_prefix(chat, order_ref) if not exact else None
        return _by_reference(chat.orders, prefix) if prefix else exact
    text = _compact(chat.message)
    named_shops = {order.shop_id for order in chat.orders if _compact(order.shop_name) in text}
    candidates = [order for order in chat.orders if not named_shops or order.shop_id in named_shops]
    spec_question = bool(_SPEC_QUESTION.search(text) and not _ORDER_SPECIFIC.search(text))
    if keyword:
        return _product_matches(candidates, keyword, keyword=True, spec_question=spec_question)
    named_items = _product_matches(
        candidates, chat.message, keyword=False, spec_question=spec_question
    )
    if named_items:
        return named_items
    if named_shops:
        return candidates
    context = (
        (chat.previous_order_number or chat.focused_order_number)
        if prefer_previous
        else (chat.focused_order_number or chat.previous_order_number)
    )
    if use_context and context:
        return _by_reference(chat.orders, context)
    return chat.orders if fallback_to_all else []


def choices(orders: list[Order]) -> list[OrderChoice]:
    return [
        OrderChoice(
            shop_id=order.shop_id,
            shop_name=order.shop_name,
            order_number=order.number,
            label=f"{'、'.join(_item_names(order))} · {order.number[:8]} · {STATUS[order.status]}",
        )
        for order in orders[:ORDER_LIST_LIMIT]
    ]


def _order_summary(order: Order) -> dict[str, Any]:
    return {
        "order_number": order.number,
        "shop": order.shop_name,
        "status": STATUS[order.status],
        "items": [item.model_dump() for item in order.items]
        or [{"name": name} for name in order.item_names],
    }


def list_orders(
    chat: MallChat, keyword: str | None = None, status: str | None = None,
    page: int = 1, page_size: int = ORDER_LIST_LIMIT,
) -> ToolResult:
    # 基于请求体携带的本地订单快照做分页筛选；当关键词字面未命中时返回近期订单供模型做近义词比对。
    keyword = (keyword or "").strip() or None
    if page < 1 or not 1 <= page_size <= 30:
        return {"result": "request_rejected"}, MallCards()
    if status:
        chat = chat.model_copy(update={"orders": [order for order in chat.orders if order.status == status]})
    orders = order_candidates(chat, keyword=keyword, use_context=False)
    offset = (page - 1) * page_size
    if not orders and keyword and not ORDER_REF.search(chat.message):
        recent = sorted(chat.orders, key=lambda order: order.created_at or 0, reverse=True)
        candidates = recent[offset:offset + page_size]
        return {
            "orders": [_order_summary(order) for order in candidates],
            "exact_match": False,
            "more_orders": len(recent) > offset + page_size or chat.orders_truncated,
        }, SemanticOrderFallback(candidate_order_numbers=[order.number for order in candidates])
    window = orders[offset:offset + page_size]
    cards = MallCards(order_choices=choices(window))
    if keyword and len(orders) == len(window) == 1:
        cards = _order_card(orders[0])
    return {
        "orders": [_order_summary(order) for order in window],
        "exact_match": bool(orders) if keyword else None,
        "more_orders": len(orders) > offset + page_size or chat.orders_truncated,
    }, cards


def _missing_order(orders: list[Order]) -> ToolResult:
    return {
        "result": "choose_order" if orders else "order_not_found",
        "orders": [_order_summary(order) for order in orders[:ORDER_LIST_LIMIT]],
    }, MallCards(order_choices=choices(orders))


def _order_card(order: Order) -> MallCards:
    return MallCards(
        selected_order_number=order.number,
        action_links=[ActionLink(kind="order", order_number=order.number)],
    )


def read_order(chat: MallChat, order_ref: str | None = None) -> ToolResult:
    orders = order_candidates(chat, order_ref)
    if len(orders) != 1:
        return _missing_order(orders)
    order = orders[0]
    shipped_time = None
    if order.shipped_at is not None:
        shipped_time = datetime.fromtimestamp(
            order.shipped_at / 1000, tz=timezone(timedelta(hours=8))
        ).strftime("%Y-%m-%d %H:%M（北京时间）")
    return {
        **_order_summary(order),
        "carrier": order.carrier,
        "tracking_number": order.tracking,
        "shipped_at": shipped_time,
        "estimated_shipping_at": None,
        "live_tracking_available": False,
        "cancellation_pending": order.cancellation_pending,
        "active_after_sales": order.active_after_sales,
        "refunded_items": order.refunded_items,
    }, _order_card(order)


def eligibility(chat: MallChat, order_ref: str | None = None) -> ToolResult:
    orders = order_candidates(chat, order_ref)
    if len(orders) != 1:
        return _missing_order(orders)
    order = orders[0]
    kind: Literal["order", "after-sale"] = "after-sale" if order.eligible_items else "order"
    return {
        **_order_summary(order),
        "can_request_cancellation": order.status == "pending" and not order.cancellation_pending,
        "cancellation_pending": order.cancellation_pending,
        "eligible_after_sale_items": order.eligible_items,
        "active_after_sales": order.active_after_sales,
        "refunded_items": order.refunded_items,
    }, MallCards(
        selected_order_number=order.number,
        action_links=[ActionLink(kind=kind, order_number=order.number)],
    )


# 将通用演示政策覆盖为星河商城真实线上能力边界（如无需手机号验证、暂不提供实时物流轨迹）。
POLICY_OVERRIDES = {
    "账户与隐私": "当前账号由商城登录状态核验。查询名下订单无需再次验证手机号。不得索取密码、验证码、完整银行卡号。",
    "订单取消": "待发货订单可在订单详情提交取消申请，由商家审核。",
    "物流时效与轨迹": "订单详情可查看承运商和运单号。商城当前没有实时轨迹与预计送达时间。",
    "物流异常": "可以联系有关店铺核查物流。服务不承诺核查时效、退款结果或包裹位置。",
    "退款到账时效": "以实际售后处理结果及支付渠道记录为准，商城未提供具体到账保证。",
    "支付与重复扣款": (
        "付款异常或重复扣款时，可先核对支付记录，并查看「我的订单」确认订单是否已生成，"
        "避免短时间内重复提交下单。仍有异常时可联系相关店铺核实。"
    ),
    "客服升级与工单": "消息页支持按店铺转接人工客服。",
    "投诉与服务时效": "联系相关店铺确认处理进度。平台没有承诺固定的投诉办结时限。",
}


_PLATFORM_TOPICS = (
    ("账户与隐私", re.compile(r"隐私|验证码|密码|银行卡")),
    ("订单取消", re.compile(r"取消")),
    ("特殊商品退换限制", re.compile(r"定制.*(?:退|售后)|特殊商品|不支持.*无理由")),
    ("七天无理由退款", re.compile(r"七天无理由|7天无理由|无理由退|退货条件|退货政策")),
    ("退款到账时效", re.compile(r"退款到账|退款多久|多久到账")),
)

_PLATFORM_HANDOFF_GUIDANCE = re.compile(
    r"(?=[^。！？]*(?:消息页|联系入口|客服入口))"
    r"[^。！？]*(?:人工客服|真人客服|人工服务|转人工|人工转接)"
)


def _platform_policy_reference(topic: str) -> ToolResult:
    section = next((item for item in load_policy_sections() if item.title == topic), None)
    if section is None:
        return {"references": []}, MallCards(suggest_human=True)
    return {"references": [{
        "title": topic, "content": POLICY_OVERRIDES.get(topic, section.content),
    }]}, MallCards(citations=[Citation(title=topic, source="平台政策")])


def shop_policy_question(chat: MallChat) -> bool:
    if chat.policy_scope is None or chat.selected_order_number or ORDER_REF.search(chat.message):
        return False
    if re.search(r"这[单笔]|这笔订单|我的订单|哪笔订单", chat.message):
        return False
    return any(pattern.search(chat.message) for _, pattern in _PLATFORM_TOPICS) or shop_policy.is_shop_policy_question(
        chat.policy_scope, chat.message
    )


def policy(query: str, chat: MallChat | None = None, *, dense: bool = True) -> ToolResult:
    # 存在店铺政策作用域时：平台级强制规则优先返回平台口径，其余检索对应版本的店铺专属政策索引；
    # 若店铺政策文件缺失或未命中，再分别提示暂不可核实或回退至平台混合 RAG 知识库。
    if chat is not None and chat.policy_scope is not None:
        scope = chat.policy_scope
        topic = next((
            title for title, pattern in _PLATFORM_TOPICS
            if pattern.search(chat.message) or pattern.search(query)
        ), None)
        if topic:
            return _platform_policy_reference(topic)

        hits = shop_policy.search(scope, query, dense=dense)
        if hits is None:
            return {"references": [], "notice": "店铺政策暂不可核实"}, MallCards(
                suggest_human=True, policy_unavailable=True
            )
        if hits:
            name = next(shop.shop_name for shop in chat.enabled_shops if shop.shop_id == scope.shop_id)
            return {"references": hits}, MallCards(citations=[
                Citation(title=hit["title"], source=f"{name} · 店铺政策",
                         shop_id=scope.shop_id, version_id=str(scope.version_id))
                for hit in hits
            ])

    if (
        chat is not None and chat.shop_id is None and chat.policy_scope is None
        and _PLATFORM_HANDOFF_GUIDANCE.search(chat.message)
        and _PLATFORM_HANDOFF_GUIDANCE.search(query)
    ):
        return _platform_policy_reference("客服升级与工单")

    hits = get_policy_knowledge_base().search(query, top_k=2, method="hybrid")
    first_by_title = {hit["title"]: hit for hit in reversed(hits)}
    return {
        "references": [
            {"title": hit["title"], "content": POLICY_OVERRIDES.get(hit["title"], hit["content"])}
            for hit in reversed(list(first_by_title.values()))
        ]
    }, MallCards(
        citations=[
            Citation(title=hit["title"], source=hit["source"])
            for hit in reversed(list(first_by_title.values()))
        ],
        suggest_human=not hits,
    )


_HANDOFF_TARGET = r"(?:人工|真人|店员|商家|店铺客服|客服人员|店主)"
_HANDOFF_REQUEST = re.compile(
    r"(?:转接?|找|联系|接通|让|叫|接|申请|需要|想要)[^，。！？?!]{0,8}" + _HANDOFF_TARGET
)
_HANDOFF_NON_REQUEST = re.compile(r"不要|不想|不用|不必|无需|别转|如何|怎么|要不要|应该|能不能转述")
_HANDOFF_HYPOTHETICAL = re.compile(r"假设|如果|举例")


def requests_handoff(message: str) -> bool:
    # 按分句识别明确的转人工意图，排除“如果/假设”虚拟语境及“不用转人工/怎么转人工”等非直接请求。
    if _HANDOFF_HYPOTHETICAL.search(message):
        return False
    return any(
        not _HANDOFF_NON_REQUEST.search(clause)
        and bool(
            re.fullmatch(_HANDOFF_TARGET + r"(?:客服)?", clause) or _HANDOFF_REQUEST.search(clause)
        )
        for clause in (part.strip() for part in re.split(r"[，。！？?!；;、\n]", message))
    )


def prepare_handoff(chat: MallChat, order_ref: str | None = None) -> ToolResult:
    # 校验并定位转接目标店铺：仅在目标店铺唯一且快照未被截断（或已明确指定订单/店铺）时直接生成转接卡，否则返回店铺选择卡片。
    if not requests_handoff(chat.message):
        return {"result": "customer_has_not_requested_handoff"}, MallCards()
    shops = {shop.shop_id: shop for shop in chat.enabled_shops}
    explicit = [
        shop for shop in shops.values() if _compact(shop.shop_name) in _compact(chat.message)
    ]
    if chat.product is not None and not (
        chat.selected_order_number or chat.focused_order_number or ORDER_REF.search(chat.message)
    ):
        shop = shops[chat.product.shop_id]
        return {"result": "handoff_ready", "shop": shop.shop_name}, MallCards(
            handoff=Handoff(shop_id=shop.shop_id)
        )
    # A model-proposed order cannot resolve an ambiguous transfer unless the customer
    # named it or selected it in the storefront.
    orders = order_candidates(chat, prefer_previous=True)
    if order_ref and (ORDER_REF.search(chat.message) or chat.selected_order_number):
        proposed = _by_reference(orders, order_ref)
        if proposed:
            orders = proposed
    if ORDER_REF.search(chat.message) and not orders:
        return _missing_order(orders)
    linked = [order for order in orders if order.shop_id in shops]
    candidates = explicit or [
        shop for shop in shops.values() if any(order.shop_id == shop.shop_id for order in linked)
    ]
    if not candidates and not orders:
        candidates = list(shops.values())
    target_complete = chat.shop_id is not None or not chat.orders_truncated or bool(
        explicit
        or ORDER_REF.search(chat.message)
        or chat.selected_order_number
        or chat.focused_order_number
        or chat.previous_order_number
    )
    if len(candidates) == 1 and target_complete:
        shop = candidates[0]
        matching = [order for order in linked if order.shop_id == shop.shop_id]
        number = matching[0].number if len(matching) == 1 else None
        return {
            "result": "handoff_ready",
            "shop": shop.shop_name,
        }, MallCards(handoff=Handoff(shop_id=shop.shop_id, order_number=number))
    return {
        "result": "choose_shop" if candidates else "shop_unavailable",
        "shops": [shop.shop_name for shop in candidates[:12]],
    }, MallCards(shop_choices=candidates[:12], order_choices=choices(linked), suggest_human=True)


class LiveOrder(MallModel):
    order: Order
    lines: list[dict[str, Any]]
    total_cents: int


class LiveOrders(MallModel):
    orders: list[LiveOrder]
    more_orders: bool = False
    page: int = 1


def _mcp_enabled(chat: MallChat) -> bool:
    return bool(settings.MALL_MCP_ENABLED and chat.context_token)


def _mcp_error(result: dict[str, Any]) -> ToolResult:
    return {"result": result.get("error", "request_failed")}, MallCards()


# 优先走 MCP 实时读取订单列表；当 MCP 未开启或返回 service_unavailable 时无缝降级至本地快照查询。
@tool(response_format="content_and_artifact")
async def list_my_orders(
    runtime: ToolRuntime[MallChat],
    keyword: str | None = None,
    status: Literal["pending", "shipped", "completed", "cancelled"] | None = None,
    page: int = 1,
    page_size: int = ORDER_LIST_LIMIT,
) -> ToolResult:
    """List this customer's orders. Filter by product, shop, or status and request another page if needed."""
    chat = runtime.context
    if not _mcp_enabled(chat):
        return list_orders(chat, keyword, status, page, page_size)
    assert chat.context_token is not None
    keyword = (keyword or "").strip() or None
    args = {"page": page, "page_size": page_size, "keyword": keyword, "status": status}
    result = await mall_mcp_client.call_tool(chat.context_token, "list_my_orders", args)
    if result.get("error") == "service_unavailable":
        return list_orders(chat, keyword, status, page, page_size)
    if "error" in result:
        return _mcp_error(result)
    live = LiveOrders.model_validate(result)
    orders = [entry.order for entry in live.orders]
    exact_match = bool(orders) if keyword else None
    # 首页关键词未精确命中时自动拉取无过滤近期订单，交由模型在真实商品名中做口语/同义匹配。
    fallback = bool(keyword and not orders and page == 1)
    if fallback:
        result = await mall_mcp_client.call_tool(
            chat.context_token, "list_my_orders", {**args, "keyword": None}
        )
        if result.get("error") == "service_unavailable":
            return list_orders(chat, keyword, status, page, page_size)
        if "error" in result:
            return _mcp_error(result)
        live = LiveOrders.model_validate(result)
        orders = [entry.order for entry in live.orders]
    cards = MallCards(order_choices=choices(orders))
    if fallback:
        cards = SemanticOrderFallback(candidate_order_numbers=[order.number for order in orders])
    elif keyword and len(orders) == 1 and not live.more_orders:
        cards = _order_card(orders[0])
    return {
        "orders": [_order_summary(order) for order in orders],
        "exact_match": exact_match,
        "more_orders": live.more_orders,
        "page": live.page,
    }, cards


def _live_reference(chat: MallChat, proposed: str | None) -> str | None:
    if chat.selected_order_number:
        return chat.selected_order_number
    references = list(dict.fromkeys(ref.lower() for ref in ORDER_REF.findall(chat.message)))
    if len(references) == 1:
        return references[0]
    if references:
        matches = [ref for ref in references if proposed and proposed.lower().startswith(ref)]
        return matches[0] if len(matches) == 1 else None
    if selection := order_list_selection(chat):
        return selection.reference
    if focused := _focused_item_order(chat):
        return focused[0].number
    if proposed:
        return proposed
    candidates = order_candidates(chat)
    return candidates[0].number if len(candidates) == 1 else None


async def lookup_order(chat: MallChat, order_ref: str | None, *, check: bool) -> ToolResult:
    # 通过 MCP 查询实时订单详情/售后资格（含逐行 lineNumber 与实付金额），不可用时降级到本地快照；
    # 若当前属于已发货/已完成订单的售后办理流程，同步完成商品明细行消歧并附加路由信号卡片。
    local = eligibility if check else read_order
    selection = order_list_selection(chat)
    if selection and selection.reference is None:
        return {"result": "choose_order"}, MallCards()
    if not _mcp_enabled(chat):
        return local(chat, order_ref)
    reference = _live_reference(chat, order_ref)
    if not reference:
        return _missing_order(order_candidates(chat, order_ref))
    assert chat.context_token is not None
    name = "check_refund_eligibility" if check else "get_order_status"
    result = await mall_mcp_client.call_tool(chat.context_token, name, {"order_ref": reference})
    if result.get("error") == "service_unavailable":
        return local(chat, order_ref)
    if "error" in result:
        return _mcp_error(result)
    live = LiveOrders.model_validate(result)
    if not live.orders and order_ref == reference and not (
        chat.selected_order_number or ORDER_REF.search(chat.message) or selection
    ):
        if prefix := _known_order_prefix(chat, reference):
            result = await mall_mcp_client.call_tool(chat.context_token, name, {"order_ref": prefix})
            if result.get("error") == "service_unavailable":
                return local(chat, order_ref)
            if "error" in result:
                return _mcp_error(result)
            live = LiveOrders.model_validate(result)
    if len(live.orders) != 1:
        return _missing_order([entry.order for entry in live.orders])
    entry = live.orders[0]
    resolved = chat.model_copy(update={
        "orders": [entry.order],
        "message": "",
        "selected_order_number": entry.order.number,
    })
    content, cards = local(resolved, entry.order.number)
    content["lines"] = entry.lines
    content["total_cents"] = entry.total_cents
    if settings.MALL_ACTION_DRAFTS_ENABLED and entry.order.status in ("shipped", "completed") and requests_application(chat):
        selected, labels = _application_line(chat, entry)
        target = next((line for line in entry.lines if line["lineNumber"] == selected), None)
        if target and target.get("eligible", True):
            content["selected_after_sale_line"] = selected
            cards = ApplicationItemSelected(
                line_number=selected, selected_order_number=cards.selected_order_number, action_links=cards.action_links,
            )
        elif selected is None and labels:
            content["result"] = "choose_after_sale_item"
            cards = ApplicationItemChoices(
                items=labels, selected_order_number=cards.selected_order_number, action_links=cards.action_links,
            )
    return content, cards


@tool(response_format="content_and_artifact")
async def get_order_status(runtime: ToolRuntime[MallChat], order_ref: str | None = None) -> ToolResult:
    """Read order contents, shipping details, and status for one owned order. Omit order_ref for the current order."""
    return await lookup_order(runtime.context, order_ref, check=False)


@tool(response_format="content_and_artifact")
async def check_refund_eligibility(
    runtime: ToolRuntime[MallChat], order_ref: str | None = None
) -> ToolResult:
    """Read current cancellation and per-item after-sale eligibility. Omit order_ref for the current order."""
    return await lookup_order(runtime.context, order_ref, check=True)


def product_question(chat: MallChat) -> bool:
    text = chat.message
    return (
        chat.product is not None
        and not chat.selected_order_number
        and not re.search(r"订单|买的|买过|[这那](?:一)?[单笔]", text)
        and not ORDER_REF.search(text)
        and bool(re.search(r"规格|款式|尺寸|容量|材质|材料|型号|颜色|多长|多大|多少毫|介绍|详情|成分", text))
    )


@tool(response_format="content_and_artifact")
def get_product_details(runtime: ToolRuntime[MallChat]) -> ToolResult:
    """Read public details and variants for the product currently linked to the chat."""
    product = runtime.context.product
    return ({"name": product.name, "description": product.description, "variants": product.variants}
            if product is not None else {"result": "no_linked_product"}), MallCards()


@tool(response_format="content_and_artifact")
def search_policy(runtime: ToolRuntime[MallChat], query: str) -> ToolResult:
    """Retrieve platform policy and any shop policy authorized for this turn. Cite retrieved titles."""
    return policy(query, runtime.context)


@tool(response_format="content_and_artifact")
def transfer_to_human(runtime: ToolRuntime[MallChat], order_ref: str | None = None) -> ToolResult:
    """Prepare a transfer only if the customer directly requests human assistance. Ask the customer to select a shop if ambiguous."""
    return prepare_handoff(runtime.context, order_ref)


_APPLICATION_ACTION = re.compile(r"取消|仅退款|退款|退货|售后|退掉|退了|补发|换货")
_APPLICATION_REQUEST = re.compile(r"帮我|给我|我要|我想|我要求|麻烦|请(?:替我|帮忙|提交|办理)|申请|提交|办理")
_APPLICATION_QUESTION = re.compile(r"是否|[能可]以?(?:退|取消)[吗么]|怎么|怎样|如何|什么|政策|规则|条件|流程|多久到账")
_APPLICATION_POLITE = re.compile(r"能不能|可不可以|可以.*[吗么]$")
_APPLICATION_NEGATION = re.compile(r"不要|不用|先不|别(?:帮|提交|申请|取消|退)|不想|不需要|假设|如果|举例")


_DIRECT_PRODUCT_RETURN = re.compile(r"^(?:请|麻烦)?(?:帮我|给我|我要|我想)?退(?!货|款|换|回|出).+")
_APPLICATION_CLARIFICATION = re.compile(
    r"请(?:问|您?)(?:.*(?:哪|选|说|告诉|确认|补充|提供|填写|申请|原因|说明|类型))"
    r"|哪[件个款笔单种类]|什么原因|(?:仅退款|退货退款).*还是"
)
_APPLICATION_ITEM_WORDS = re.compile(
    r"退货退款|仅退款|申请退款|申请售后|常规售后|还没收到(?:货)?|未收到(?:货)?|没有收到(?:货)?|没收到(?:货)?"
    r"|退款|退货|售后|退掉|退了|申请|提交|办理|帮我|给我|给|我要|我想|麻烦|请|退"
    r"|那个|这个|那款|这款|那件|这件|那只|这只"
)
_CANCEL_REQUEST = re.compile(r"取消(?:订单|整单|这(?:一)?(?:单|笔(?:订单)?))|(?:申请|提交|办理|帮我)取消(?:$|[吧了])")
_CANCEL_REASON = re.compile(r"(?:取消原因(?:是|为)?|原因(?:是|为)|因为)[：:\s]*(.{1,200})$")
_COMMON_CANCEL_REASON = re.compile(
    r"(?:我)?(?:不要了|不想要了?|不需要了?|拍错了?|买错了?|下错单了?|重复下单了?|地址填错了?|发货太慢了?)"
)
_CANCEL_REASON_PROMPT = re.compile(r"请[^。！？\n]{0,30}(?:告诉|提供|填写|补充)[^。！？\n]{0,24}取消原因|取消原因是什么")
_CANCEL_CONFIRM_PROMPT = re.compile(r"请[^。！？\n]{0,12}确认[^。！？\n]{0,30}(?:提交[^。！？\n]{0,20}取消|取消(?:整单|订单|申请))")
_AFFIRMATIVE = re.compile(r"(?:确认提交|确定|确认|是的?|好的?|可以|同意)[。！!]*")
_CANCEL_DECLINED = re.compile(r"(?:不要|不用|先不|不想|不需要|别)(?:再|帮我|申请|提交)*取消|(?:撤回|撤销)取消申请|假设|举例|^算了|^不用了")
DRAFT_GUIDANCE = "请核对下方确认卡片。信息无误后，点击「确认提交」申请。"
_CLICK_DRAFT = "请在已经生成的确认卡片上点击「确认提交」。"


class CancellationRequest(NamedTuple):
    reference: str
    reason: str | None


def _cancellation_reason(message: str) -> str | None:
    if match := _CANCEL_REASON.search(message.strip()):
        return match[1].strip(" \t，。！？!?") or None
    return next((part.strip() for part in re.split(r"[，,。！？?!；;\n]", message)
                 if _COMMON_CANCEL_REASON.fullmatch(part.strip())), None)


def cancellation_request(chat: MallChat) -> CancellationRequest | None:
    # Text only authorizes preparing a card. The Java confirmation endpoint submits the request.
    message = chat.message.strip()
    if _CANCEL_DECLINED.search(message):
        return None
    parts = [re.split(r"因为|原因(?:是|为)", part, maxsplit=1)[0].strip()
             for part in re.split(r"[，,。！？?!；;\n]", message)]
    is_request = any(
        _CANCEL_REQUEST.search(part) and (_explicit_application(part) or _CANCEL_REQUEST.fullmatch(part))
        for part in parts
    )
    if is_request:
        reference = _live_reference(chat, None)
        return CancellationRequest(reference, _cancellation_reason(message)) if reference else None

    if not chat.history or not chat.previous_order_number:
        return None
    turn = chat.history[-1]
    reference = chat.previous_order_number
    mentions = {value.lower() for value in ORDER_REF.findall(turn.assistant)}
    if not mentions or any(not reference.lower().startswith(value) for value in mentions):
        return None
    if chat.selected_order_number and chat.selected_order_number != reference:
        return None
    if _CANCEL_CONFIRM_PROMPT.search(turn.assistant) and _AFFIRMATIVE.fullmatch(message):
        if reason := _cancellation_reason(turn.user):
            return CancellationRequest(reference, reason)
    if _CANCEL_REASON_PROMPT.search(turn.assistant) and not _APPLICATION_QUESTION.search(message):
        if reason := _cancellation_reason(message):
            return CancellationRequest(reference, reason)
    return None


def draft_confirmation_reply(chat: MallChat) -> str | None:
    if chat.history and _AFFIRMATIVE.fullmatch(chat.message.strip()) and (
        chat.history[-1].assistant == _CLICK_DRAFT or chat.history[-1].assistant.startswith("请核对下方确认卡片")
    ):
        return _CLICK_DRAFT
    return None


def _explicit_application(message: str) -> bool:
    # 识别单句中明确的取消/售后代办请求（如“帮我申请仅退款”“退杯子”），排除纯政策咨询与否定表述。
    return any(
        (_DIRECT_PRODUCT_RETURN.match(part) or (
            _APPLICATION_ACTION.search(part) and _APPLICATION_REQUEST.search(part)
        ))
        and not _APPLICATION_QUESTION.search(part) and not _APPLICATION_NEGATION.search(part)
        and (not _APPLICATION_POLITE.search(part) or "帮我" in part or "给我" in part)
        for raw in re.split(r"[，,。！？?!；;\n]+", message)
        if (part := raw.strip())
    )


def _application_history(chat: MallChat) -> Iterator[str]:
    # 多轮澄清回溯：逆序收集客服连续追问（选商品/选类型/补原因）期间顾客的历史发言；
    # 一旦遇到已生成的确认卡片或非追问回复即停止，防止跨事务串单。
    for turn in reversed(chat.history):
        reply = " ".join(turn.assistant.split())
        if re.match(r"^请核对(?:下方|下面)?(?:的)?确认卡片|^申请卡片已生成", reply):
            break
        if not _APPLICATION_CLARIFICATION.search(reply):
            break
        yield turn.user


def requests_application(chat: MallChat) -> bool:
    if _explicit_application(chat.message):
        return True
    if _APPLICATION_NEGATION.search(chat.message) or _APPLICATION_QUESTION.search(chat.message):
        return False
    return any(_explicit_application(text) for text in _application_history(chat))


def has_after_sale_details(chat: MallChat) -> bool:
    # 判断本轮及澄清历史中是否同时具备明确的售后类型（仅退款/退货退款等）与具体原因，满足直接生成草案条件。
    customer_text = "\n".join((chat.message, *_application_history(chat)))
    return bool(
        re.search(r"仅退款|退货退款|常规售后|补发|换货", customer_text)
        and re.search(r"未收到|没(?:有)?收到|物流异常|寄错|发错|少件|漏发|破损|损坏|瑕疵|质量|拍错|买错|不想要", customer_text)
    )


def _application_line(chat: MallChat, entry: LiveOrder) -> tuple[int | None, list[str]]:
    # 多商品订单明细消歧：支持单商品直选、“第 N 件”序号、款式名及商品名词干跨轮匹配，无法唯一确定时返回候选列表。
    lines = entry.lines
    if len(lines) == 1:
        return lines[0]["lineNumber"], []
    labels = [
        line["name"] + (f"（{line['variant']}）" if line.get("variant") else "")
        for line in lines if line.get("eligible", True)
    ]
    current = () if order_list_selection(chat) else (chat.message,)
    for message in (*current, *_application_history(chat)):
        references = ORDER_REF.findall(message)
        if references and not all(entry.order.number.lower().startswith(ref.lower()) for ref in references):
            break
        text = _compact(ORDER_REF.sub(" ", message))
        positions = {
            int(ordinal or line) for ordinal, line in re.findall(
                r"第([1-9][0-9]{0,8})(?:件|项|行|个)|明细([1-9][0-9]{0,8})", text
            )
        }
        if positions:
            return (next(iter(positions)), labels) if len(positions) == 1 else (None, labels)
        query = _APPLICATION_ITEM_WORDS.sub(" ", ORDER_REF.sub(" ", message))
        compact = _compact(query)
        variants = [line for line in lines if line.get("variant") and _compact(line["variant"]) in compact]
        phrases = {_compact(phrase) for phrase in re.split(r"[\s，,。；;、]+|以及|还有|和|跟|的", query)}
        variant_names = {_compact(line["variant"]) for line in variants}
        nouns = phrases | {phrase.replace(variant, "") for phrase in phrases for variant in variant_names if variant in phrase}
        scores = [_product_label_score(phrase, keyword=False) for phrase in nouns if phrase]
        named = [line for line in lines if any(score(line["name"]) >= 2 for score in scores)]
        if named and variants:
            named_variants = [line for line in named if line in variants]
            specified_names = {line["name"] for line in named_variants}
            matches = [line for line in named if line["name"] not in specified_names or line in named_variants]
        else:
            matches = named or variants
        if matches:
            return (matches[0]["lineNumber"], labels) if len(matches) == 1 else (None, labels)
    return None, labels


async def _prepare_action(chat: MallChat, name: str, **args: Any) -> ToolResult:
    # 提交取消/售后草案前的服务端安全护栏：核验顾客本人真实申请意图、回溯澄清上下文中的目标单号，
    # 并在售后申请前二次核对实时商品明细资格（防止模型幻觉篡改 line_number 或对已退款商品重复制卡）。
    if not _mcp_enabled(chat) or not settings.MALL_ACTION_DRAFTS_ENABLED:
        return {"result": "service_unavailable", "message": "请在订单详情提交申请。"}, MallCards()
    if not requests_application(chat):
        return {"result": "customer_has_not_requested_application"}, MallCards()
    assert chat.context_token is not None
    if not chat.selected_order_number and len({ref.lower() for ref in ORDER_REF.findall(chat.message)}) > 1:
        return {"result": "choose_order"}, MallCards()
    order_ref = args.pop("order_ref")
    if not (_explicit_application(chat.message) or ORDER_REF.search(chat.message) or order_list_selection(chat)):
        for prior in _application_history(chat):
            references = set(ORDER_REF.findall(prior.lower()))
            if references:
                if len(references) != 1:
                    return {"result": "choose_order"}, MallCards()
                order_ref = references.pop()
                break
        else:
            order_ref = chat.previous_order_number or order_ref
    reference = _live_reference(chat, order_ref)
    if reference is None:
        return {"result": "choose_order"}, MallCards()
    if name == "prepare_after_sale_application":
        details = await mall_mcp_client.call_tool(chat.context_token, "get_order_status", {"order_ref": reference})
        if "error" in details:
            return _mcp_error(details)
        orders = LiveOrders.model_validate(details).orders
        if len(orders) != 1:
            return _missing_order([entry.order for entry in orders])
        entry = orders[0]
        selected, labels = _application_line(chat, entry)
        target = next((line for line in entry.lines if line["lineNumber"] == selected), None)
        if target and target.get("refundSucceeded"):
            return {"result": "refund_already_completed", "message": "这件商品已退款成功。"}, MallCards(
                selected_order_number=entry.order.number,
            )
        if not target and not labels:
            return {"result": "no_eligible_after_sale_items", "message": "此订单目前没有可申请售后的商品。"}, MallCards(
                selected_order_number=entry.order.number,
            )
        if target is None:
            return {"result": "choose_after_sale_item", "items": labels}, ApplicationItemChoices(
                items=labels, selected_order_number=entry.order.number,
            )
        # 强制使用对话上下文核验出的真实 lineNumber 覆盖模型传入的参数。
        args["line_number"] = target["lineNumber"]
    return await _create_draft(chat, name, reference, **args)


async def prepare_cancellation_draft(chat: MallChat, reference: str, reason: str) -> ToolResult:
    if not _mcp_enabled(chat) or not settings.MALL_ACTION_DRAFTS_ENABLED:
        return {"result": "service_unavailable"}, MallCards()
    return await _create_draft(chat, "prepare_order_cancellation", reference, reason=reason)


async def _create_draft(chat: MallChat, name: str, reference: str, **args: Any) -> ToolResult:
    assert chat.context_token is not None
    result = await mall_mcp_client.call_tool(chat.context_token, name, {**args, "order_ref": reference})
    if "error" in result:
        return {"result": result["error"], "message": result.get("message")}, MallCards()
    card = ActionDraftCard.model_validate(result)
    # 模型侧隐藏内部 draft_id，完整草案卡片通过 artifact 交给前端渲染“确认提交”组件。
    return {"result": "awaiting_confirmation", "application": card.model_dump(exclude={"draft_id"})}, MallCards(
        selected_order_number=card.order_number, action_draft=card,
    )


@tool(response_format="content_and_artifact")
async def prepare_order_cancellation(runtime: ToolRuntime[MallChat], order_ref: str, reason: str) -> ToolResult:
    """Prepare a pending order cancellation only after the customer requests an application and states a reason."""
    return await _prepare_action(runtime.context, "prepare_order_cancellation", order_ref=order_ref, reason=reason)


@tool(response_format="content_and_artifact")
async def prepare_after_sale_application(
    runtime: ToolRuntime[MallChat], order_ref: str, line_number: int, after_sale_type: AfterSaleType,
    reason: AfterSaleReason, description: str,
) -> ToolResult:
    """Prepare a card for the customer's chosen item. The service checks the line against the conversation."""
    return await _prepare_action(
        runtime.context, "prepare_after_sale_application", order_ref=order_ref, line_number=line_number,
        after_sale_type=after_sale_type, reason=reason, description=description,
    )


MALL_TOOLS = [
    list_my_orders,
    get_order_status,
    check_refund_eligibility,
    search_policy,
    get_product_details,
    transfer_to_human,
    prepare_order_cancellation,
    prepare_after_sale_application,
]
