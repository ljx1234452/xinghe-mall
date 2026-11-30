# 星河商城客服 v3 评测

[最新 HTML 评测报告（含忠实度复评）](report_v3.html)

首轮基线可查看 [HTML](report_v3_qwen4_baseline.html)、[Markdown](report_v3.md) 或 [逐题 JSON](report_v3.json)。

本评测覆盖当前平台政策、商城客服和 FastMCP。RAG 题库含 16 章政策的 64 道相关题及 8 道范围外题。生成部分使用其中 32 道可答题和全部 8 道范围外题。Docker 评测通过商城 SSE 和业务 HTTP API 建立 24 个场景，读取独立数据库核对确认卡片、订单状态、库存和退款工单。

## 复跑

在 Agent 目录内运行。使用本地 `.env` 中的 DashScope 配置，并将 `RAGAS_JUDGE_MODEL` 设为所用裁判。Ragas 为可选依赖，普通测试和运行镜像无需安装。

```bash
uv sync --locked --extra eval
mkdir -p data/logs/eval_v3

PYTHONPATH=src uv run --no-sync python -m scripts.eval_v3.rag_eval \
  --output data/logs/eval_v3/rag.json

uv run --no-sync python -m scripts.eval_v3.sandbox up \
  --release /path/to/xinghe-mall-release \
  --state data/logs/eval_v3/sandbox.json

uv run --no-sync python -m scripts.eval_v3.mall_e2e_eval \
  --sandbox data/logs/eval_v3/sandbox.json \
  --output data/logs/eval_v3/e2e.json

uv run --no-sync python -m scripts.eval_v3.report_builder \
  --rag data/logs/eval_v3/rag.json \
  --e2e data/logs/eval_v3/e2e.json

uv run --no-sync python -m scripts.eval_v3.sandbox down \
  --state data/logs/eval_v3/sandbox.json
```

Sandbox 读取发行目录的模型与追踪配置，为 MySQL、Redis 和模型缓存建立单独的 Compose 项目和数据卷。默认商城端口是 **28818**，Agent 端口是 **28090**；需要时用 `--mall-port` 和 `--agent-port` 指定。写入采用该环境的演示商家及随机创建的合成顾客，`down` 删除该评测项目与数据卷。已配置 LangSmith 写入时，脚本会尝试按业务 TraceId 读回。需要另外的只读权限时，可在发行目录的私有 `.env` 设置 `LANGSMITH_READ_API_KEY`。

两个评测入口都支持重复的 `--case CASE_ID` 用于试跑，RAG 另支持 `--retrieval-only`。报告脚本要求两次完整运行，并校验平台政策和被测模型一致。JSON 保存用户提问、实际回复、工具上下文、裁判状态、SSE 耗时、TraceId 和数据库快照。耗时仅用于描述本次样本。

## 验证

```bash
uv run --no-sync ruff check src scripts/eval_v3 tests/eval_v3
uv run --no-sync pytest -q
```
