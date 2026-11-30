"""Run the storefront customer support API and its local MCP service."""

from __future__ import annotations

import argparse
import asyncio
import os
import sys
from contextlib import asynccontextmanager, suppress
from pathlib import Path

import httpx

PROJECT_ROOT = Path(__file__).resolve().parents[1]


async def wait_for_mall_mcp(process: asyncio.subprocess.Process, port: int) -> None:
    url = f"http://127.0.0.1:{port}/health"
    try:
        async with asyncio.timeout(12), httpx.AsyncClient(timeout=0.5, trust_env=False) as client:
            while process.returncode is None:
                try:
                    response = await client.get(url)
                    if response.is_success and response.json() == {"pid": process.pid}:
                        return
                except (httpx.RequestError, ValueError):
                    pass
                await asyncio.sleep(0.1)
    except TimeoutError:
        pass
    raise RuntimeError(f"商城 MCP 未就绪，请检查端口 {port} 和服务日志。")


def main() -> None:
    parser = argparse.ArgumentParser(description="启动星河商城客服 API。")
    parser.add_argument("--port", type=int, default=8090, help="本地端口，默认 8090")
    args = parser.parse_args()
    if not 1024 <= args.port <= 65535:
        parser.error("端口应为 1024–65535。")
    os.chdir(PROJECT_ROOT)
    from dotenv import load_dotenv

    load_dotenv(PROJECT_ROOT / ".env", override=False)

    os.environ["HOST"] = "127.0.0.1"
    os.environ["PORT"] = str(args.port)
    sys.path.insert(0, str(PROJECT_ROOT / "src"))
    import uvicorn

    print(f"商城客服 API：http://127.0.0.1:{args.port}/ready", flush=True)
    print("按 Ctrl+C 停止；模型配置读取本项目 .env。", flush=True)
    from core import settings
    from core.trace import trace_logging_config
    from service import app

    if settings.MALL_MCP_ENABLED:
        agent_lifespan = app.router.lifespan_context

        @asynccontextmanager
        async def lifespan(application):
            log_path = PROJECT_ROOT / "data" / "logs" / "mall-mcp.log"
            log_path.parent.mkdir(parents=True, exist_ok=True)
            with log_path.open("ab") as log:
                process = await asyncio.create_subprocess_exec(
                    sys.executable,
                    "-m",
                    "mall_mcp",
                    "--watch-parent",
                    env={**os.environ, "PYTHONPATH": str(PROJECT_ROOT / "src")},
                    stdin=asyncio.subprocess.PIPE,
                    stdout=log,
                    stderr=asyncio.subprocess.STDOUT,
                )
            try:
                await wait_for_mall_mcp(process, settings.MALL_MCP_PORT)
                async with agent_lifespan(application) as state:
                    yield state
            finally:
                if process.stdin is not None:
                    process.stdin.close()
                if process.returncode is None:
                    try:
                        await asyncio.wait_for(process.wait(), timeout=5)
                    except TimeoutError:
                        with suppress(ProcessLookupError):
                            process.kill()
                        await process.wait()

        app.router.lifespan_context = lifespan
    uvicorn.run(
        app, host="127.0.0.1", port=args.port, log_level="info", log_config=trace_logging_config()
    )


if __name__ == "__main__":
    main()
