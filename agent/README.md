# 星河商城智能客服

顾客从星河商城的「消息」页使用智能客服。FastAPI 接收商城 Java 后端发来的对话请求，Qwen 与 LangGraph 负责工具调用和流式回复，FastMCP 用于查询商城订单和售后数据。政策检索提供命中的原文及来源。

## 本地开发

1. 安装 Python 3.12–3.14，在项目根目录运行 `uv sync --group dev`。
2. 参考 `.env.example` 配置 Qwen。Agent 的 `MALL_AUTH_SECRET` 与商城的 `XINGHE_ASSISTANT_AUTH_SECRET` 使用同一值。启用 MCP 时，Agent 的 `MALL_TOOLS_SECRET` 与商城的 `XINGHE_MALL_TOOLS_SECRET` 使用同一值。
3. 运行 `uv run python scripts/run_mall_local.py`。Windows 可双击 `scripts/start_local.cmd` 启动，用 `scripts/stop_local.cmd` 停止。
4. 从商城的「消息」页使用客服。Agent 默认监听 `127.0.0.1:8090`，可用 `/ready` 检查服务是否启动。

全栈部署在 `xinghe-mall-release` 发行目录执行 `docker compose up -d --build`。

## 验证

运行 `uv run pytest -q` 验证商城客服、政策检索、FastMCP 和请求追踪。评测题库、Ragas 和 Docker 端到端复跑步骤见 [星河商城客服 v3 评测](data/evaluation/v3/README.md)。

主要模块见 [项目使用与模块地图](项目使用与模块地图.md)。本项目基于 [JoshuaC215/agent-service-toolkit](https://github.com/JoshuaC215/agent-service-toolkit)，保留 [MIT 许可证及原版权声明](LICENSE)。
