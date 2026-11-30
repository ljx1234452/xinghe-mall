"""Offline storefront fixture for explicit Mock-mode integration tests."""

from customer_support.mall_tools import (
    ORDER_REF,
    MallCards,
    MallChat,
    MallReply,
    eligibility,
    list_orders,
    order_list_selection,
    policy,
    prepare_handoff,
    product_question,
    read_order,
    shop_policy_question,
)


def mock_mall_turn(chat: MallChat) -> MallReply:
    # 商城内部接口的离线确定性夹具：在 MALL_SUPPORT_MODE=mock 下关闭稠密向量推理，直接复用真实规则函数验证契约。
    text = chat.message
    selection = order_list_selection(chat)
    if selection and selection.reference is None:
        return _reply("请选择列表中的订单。", MallCards())
    if any(word in text for word in ("人工", "真人", "联系商家")):
        data, card = prepare_handoff(chat)
        return _reply(
            "请选择需要联系的店铺或订单。" if not card.handoff else "已定位人工客服。", card
        )
    if shop_policy_question(chat):
        data, card = policy(text, chat, dense=False)
        if data["references"]:
            return _reply(data["references"][0]["content"], card)
        return _reply(data.get("notice", "暂未找到相关政策，可以联系店铺客服。"), card)
    if chat.product and product_question(chat):
        product = chat.product
        detail = product.description or "当前商品没有更多规格说明。"
        if product.variants:
            detail += " 可选款式：" + "、".join(product.variants) + "。"
        return _reply(f"{product.name}。{detail}", MallCards())
    question = selection.question if selection else text
    if any(word in question for word in ("售后", "退款", "取消", "能退")):
        data, card = eligibility(chat)
        if data.get("result") == "order_not_found":
            return _reply("没有查到符合条件的订单。", card)
        if data.get("result") == "choose_order":
            return _reply("请选择要查询的订单。", card)
        if data.get("active_after_sales"):
            return _reply("这笔订单已有进行中的售后工单。", card)
        return _reply("请通过订单详情核对售后资格。", card)
    if (
        any(
            word in text
            for word in ("发货", "物流", "运单", "里面", "商品", "规格", "容量", "尺寸")
        )
        or selection
        or chat.selected_order_number
        or ORDER_REF.search(text)
    ):
        data, card = read_order(chat)
        if data.get("result") == "order_not_found":
            return _reply("没有查到符合条件的订单。", card)
        if data.get("result") == "choose_order":
            return _reply("请选择要查询的订单。", card)
        items = [
            f"{item['name']}（{item['variant']}）" if item.get("variant") else item["name"]
            for item in data["items"]
        ]
        detail = f"订单状态为{data['status']}，商品有{'、'.join(items)}。"
        if tracking := data["tracking_number"]:
            detail += f"运单号 {tracking}，以承运商查询结果为准。"
        return _reply(detail, card)
    if "订单" in text:
        data, card = list_orders(chat)
        return _reply("请选择订单。" if data["orders"] else "没有查到符合条件的订单。", card)
    data, card = policy(text, chat, dense=False)
    return _reply("已查找相关平台政策。", card)


def _reply(text: str, cards: MallCards) -> MallReply:
    return MallReply(reply=text, **cards.model_dump())
