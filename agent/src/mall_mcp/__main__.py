import argparse
import os
import signal
import sys
from threading import Thread

import uvicorn

from core.trace import trace_logging_config
from mall_mcp.server import create_app, server


def stop_when_parent_exits() -> None:
    # 父进程（FastAPI 启动器）生命周期内保持 stdin 写端打开；父进程退出或崩溃会触发 EOF，避免残留孤儿进程。
    # The launcher keeps the write end open for its lifetime. A crash also closes it.
    sys.stdin.buffer.read(1)
    os.kill(os.getpid(), signal.SIGTERM)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--watch-parent", action="store_true", help=argparse.SUPPRESS)
    if parser.parse_args().watch_parent:
        # 后台守护线程监听父进程管道断开信号，自动终止当前 MCP 子进程。
        Thread(target=stop_when_parent_exits, daemon=True).start()
    # 以 Streamable HTTP 传输协议启动独立 MCP 服务。
    uvicorn.run(
        create_app(),
        host=server.settings.host,
        port=server.settings.port,
        log_level=server.settings.log_level.lower(),
        log_config=trace_logging_config(),
    )
