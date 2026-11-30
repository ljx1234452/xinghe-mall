"""FastAPI entry point for the mall customer support service."""

import logging

from fastapi import FastAPI
from langfuse import Langfuse  # type: ignore[import-untyped]

from core import settings
from core.trace import TraceIdMiddleware
from service.mall_internal import router as mall_router

logger = logging.getLogger(__name__)
app = FastAPI()
app.add_middleware(TraceIdMiddleware)
app.include_router(mall_router)


@app.get("/health")
async def health_check():
    """Health check endpoint."""

    health_status = {"status": "ok"}

    if settings.LANGFUSE_TRACING:
        try:
            langfuse = Langfuse()
            health_status["langfuse"] = "connected" if langfuse.auth_check() else "disconnected"
        except Exception as e:
            logger.error(f"Langfuse connection error: {e}")
            health_status["langfuse"] = "disconnected"

    return health_status


@app.get("/ready")
def readiness_check():
    """Confirm the mall assistant API is accepting requests."""
    return {"status": "ready"}
