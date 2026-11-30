# 星河商城 · Agent 智能客服独立版

本分支由一体版主分支 [a7ffcf4](https://github.com/ljx1234452/xinghe-mall/commit/a7ffcf46408986ad3785399e0f0c8fe128b72af1) 导出。另一组件可从[独立分支](https://github.com/ljx1234452/xinghe-mall/tree/standalone-mall)获取，整套 Docker 部署说明见[主分支首页](https://github.com/ljx1234452/xinghe-mall#docker-compose-三步启动)。

## 独立启动

Python Agent 和 FastMCP 位于 [`agent/`](agent/)。准备 Python 与 `uv`，进入 `agent/`，根据 [`.env.example`](agent/.env.example) 配置百炼和联调参数，再运行 `uv run python scripts/run_mall_local.py`。 [Agent 本地启动](agent/README.md#本地开发)

## 商城和 Agent 互连

| 配置 | Java 商城启动环境 | Agent 启动环境 |
| --- | --- | --- |
| 商城访问 Agent | `XINGHE_ASSISTANT_BASE_URL=http://127.0.0.1:8090` | Agent 默认监听 `8090` |
| Agent 经 MCP 访问商城 | Java 手动启动默认监听 `8818` | `MALL_JAVA_BASE_URL=http://127.0.0.1:8818` |
| 客服服务间鉴权 | `XINGHE_ASSISTANT_AUTH_SECRET` | `MALL_AUTH_SECRET` 使用同一值 |
| MCP 工具鉴权 | `XINGHE_MALL_TOOLS_SECRET` | `MALL_TOOLS_SECRET` 使用同一值 |

实时查单需要在 Agent 设置 `MALL_MCP_ENABLED=true`。Agent 启动器会同时启动本机 MCP。要启用取消与售后确认卡片，两边分别设置 `XINGHE_MALL_ACTION_DRAFTS_ENABLED=true` 和 `MALL_ACTION_DRAFTS_ENABLED=true`。Java 若使用 Windows 启动脚本，按脚本实际端口设置 `MALL_JAVA_BASE_URL`。启动后从商城「消息」页验证政策问答和查单。
