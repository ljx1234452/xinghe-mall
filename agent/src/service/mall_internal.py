"""Authenticated peer-to-peer API for the Java storefront."""

import asyncio
import json
import logging
import os
from collections.abc import AsyncGenerator
from secrets import compare_digest
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Response
from fastapi.responses import StreamingResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from agents.mall_support_agent import run_mall_turn, stream_mall_turn
from agents.mall_support_mock import mock_mall_turn
from core import settings
from customer_support.mall_tools import MallChat, MallReply
from customer_support.shop_policy import PolicyBuild, build_index, index_available

router = APIRouter(prefix="/internal/mall")
bearer = HTTPBearer(auto_error=False)
logger = logging.getLogger("uvicorn.error")


def require_mall_bearer(
    auth: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
) -> None:
    # 校验星河商城 Java 后端调用 /internal/mall/* 的服务间 Bearer 共享密钥（常量时间比对防时序攻击）。
    configured = os.getenv("MALL_AUTH_SECRET")
    if configured is None and settings.AUTH_SECRET:
        configured = settings.AUTH_SECRET.get_secret_value()
    if (
        not configured
        or not auth
        or not compare_digest(auth.credentials.encode(), configured.encode())
    ):
        raise HTTPException(status_code=401, detail="Mall service credentials required")


def _validate_mall_mode() -> str:
    mode = os.getenv("MALL_SUPPORT_MODE", "qwen")
    if mode not in ("mock", "qwen"):
        raise HTTPException(status_code=503, detail="Mall support mode is invalid")
    if mode == "qwen" and not (
        settings.DASHSCOPE_API_KEY and settings.DASHSCOPE_BASE_URL and settings.DASHSCOPE_MODEL
    ):
        raise HTTPException(status_code=503, detail="Mall Qwen configuration is incomplete")
    return mode


@router.put("/policy-index", dependencies=[Depends(require_mall_bearer)], status_code=204)
async def mall_policy_index(build: PolicyBuild) -> Response:
    # 接收商家发布的新版店铺政策，在工作线程中异步构建并原子落盘不可变向量/字面索引。
    try:
        await asyncio.to_thread(build_index, build, dense=os.getenv("MALL_SUPPORT_MODE", "qwen") != "mock")
    except Exception:
        raise HTTPException(status_code=503, detail="Policy index build failed") from None
    return Response(status_code=204)


@router.post("/chat", dependencies=[Depends(require_mall_bearer)])
async def mall_chat(chat: MallChat) -> MallReply:
    # 商城同步客服对话入口（21 秒硬超时保护）；当关联店铺政策索引尚未就绪时标记 policy_unavailable 供前端提示。
    logger.info("Mall assistant ingress POST /internal/mall/chat")
    mode = _validate_mall_mode()
    try:
        async with asyncio.timeout(21):
            if mode == "mock":
                reply = await asyncio.to_thread(mock_mall_turn, chat)
            else:
                reply = await run_mall_turn(chat)
            if chat.policy_scope is not None and not index_available(chat.policy_scope):
                reply.policy_unavailable = True
            return reply
    except TimeoutError:
        raise HTTPException(status_code=504, detail="Mall support deadline exceeded") from None


def _sse(payload: dict) -> str:
    return f"data: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.post("/chat/stream", dependencies=[Depends(require_mall_bearer)])
async def mall_chat_stream(chat: MallChat) -> StreamingResponse:
    # 商城 SSE 流式客服对话入口（30 秒超时）：实时转发工具进度 status、增量 token 与最终卡片载荷 done 事件。
    logger.info("Mall assistant ingress POST /internal/mall/chat/stream")
    mode = _validate_mall_mode()

    async def generate() -> AsyncGenerator[str, None]:
        try:
            async with asyncio.timeout(30):
                unavailable = chat.policy_scope is not None and not index_available(
                    chat.policy_scope
                )
                if mode == "mock":
                    reply = await asyncio.to_thread(mock_mall_turn, chat)
                    if unavailable:
                        reply.policy_unavailable = True
                    yield _sse({"type": "token", "content": reply.reply})
                    yield _sse({"type": "done", "reply": reply.model_dump(by_alias=True)})
                    return
                async for event in stream_mall_turn(chat):
                    if unavailable and event.get("type") == "done" and isinstance(
                        event.get("reply"), dict
                    ):
                        event["reply"]["policyUnavailable"] = True
                    yield _sse(event)
        except TimeoutError:
            logger.warning("Mall assistant stream timed out request=%s", chat.request_id)
            yield _sse({"type": "error", "detail": "Mall support deadline exceeded"})
        except Exception as error:
            logger.warning("Mall assistant stream failed request=%s (%s)", chat.request_id, type(error).__name__)
            yield _sse({"type": "error", "detail": "Mall support stream failed"})

    return StreamingResponse(
        generate(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )
