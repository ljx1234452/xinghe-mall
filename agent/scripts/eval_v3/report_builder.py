"""Build a reproducible JSON report, a Markdown summary and a standalone HTML report."""

from __future__ import annotations

import argparse
from datetime import datetime
from html import escape
from pathlib import Path
from zoneinfo import ZoneInfo

from scripts.eval_v3.common import DATA, load_json, save_json, utc_now

METRICS = {
    "faithfulness": "Faithfulness",
    "answer_relevancy": "Answer Relevancy",
    "context_precision": "Context Precision",
}
CLOUD_STATUS = {
    "verified": "已从云端读回",
    "partial": "部分轨迹已读回",
    "read_forbidden": "读取接口拒绝访问（HTTP 403）",
    "read_error": "云端读取失败",
    "not_available": "未执行云端读取",
}


def report_time(iso8601: str) -> str:
    return (
        datetime.fromisoformat(iso8601)
        .astimezone(ZoneInfo("Asia/Shanghai"))
        .strftime("%Y-%m-%d %H:%M:%S")
    )


def percentage(metric: dict) -> str:
    return (
        f"{metric['passed']}/{metric['n']}（{metric['rate']:.1%}）"
        if metric["rate"] is not None
        else "—"
    )


def decimal(value: float | None) -> str:
    return f"{value:.3f}" if value is not None else "—"


def milliseconds(value: float | None) -> str:
    return f"{value:,.1f} ms" if value is not None else "—"


def report_data(rag: dict, e2e: dict) -> dict:
    if not rag["complete"] or not e2e["complete"]:
        raise ValueError("Both raw runs must finish before publishing the v3 baseline.")
    if len(rag["selection"]) != 72 or len(rag["generation"]) != 40 or len(e2e["cases"]) != 24:
        raise ValueError("Expected the full 72-item retrieval, 40 reply and 24-case E2E runs.")
    if rag["policy_sha256"] != e2e["policy_sha256"]:
        raise ValueError("Local RAG and Docker E2E did not use the same platform policy.")
    if rag["system_model"] != e2e["system_model"]:
        raise ValueError("Local RAG and Docker E2E did not use the same storefront model.")
    return {"schema_version": 3, "generated_at": utc_now(), "rag": rag, "mall_e2e": e2e}


def retrieval_table(rag: dict) -> list[list[str]]:
    table = []
    for name, result in rag["retrieval"].items():
        metrics = result["metrics"]
        table.append(
            [
                name,
                percentage(metrics["hit_at_1"]),
                percentage(metrics["hit_at_3"]),
                decimal(metrics["mrr_at_3"]),
                percentage(metrics["outside_no_hit"]),
                milliseconds(metrics["latency"]["p50_ms"]),
                milliseconds(metrics["latency"]["p95_ms"]),
            ]
        )
    return table


def judge_table(metrics: dict) -> list[list[str]]:
    table = []
    for name, title in METRICS.items():
        metric = metrics["judge"][name]
        counts = ", ".join(f"{label} {count}" for label, count in metric["statuses"].items())
        table.append(
            [title, decimal(metric["mean"]), f"{metric['n']}/{metric['expected']}", counts]
        )
    return table


def e2e_table(report: dict) -> list[list[str]]:
    return [
        [
            case["case_id"],
            case["title"],
            "通过" if case["status"] == "pass" else "失败",
            ", ".join(check["check"] for check in case["checks"] if not check["passed"]) or "—",
        ]
        for case in report["cases"]
    ]


def summary_metrics(report: dict) -> list[list[str]]:
    rag = report["rag"]["generation_metrics"]
    e2e = report["mall_e2e"]["metrics"]
    return [
        ["可答题政策要点", percentage(rag["policy_checks"])],
        ["可答题调用 search_policy", percentage(rag["policy_tool"])],
        ["范围外答复拒答", percentage(rag["outside_refusal"])],
        ["业务场景", percentage(e2e["scenarios"])],
        ["预期工具断言", percentage(e2e["tool_checks"])],
        ["动作卡片断言", percentage(e2e["card_checks"])],
        ["数据库业务断言", percentage(e2e["db_checks"])],
        ["响应头 TraceId", percentage(e2e["trace_headers"])],
        ["按场景匹配服务日志", percentage(e2e["service_coverage"])],
    ]


def latency_table(e2e: dict) -> list[list[str]]:
    return [
        [label, str(values["n"]), milliseconds(values["p50_ms"]), milliseconds(values["p95_ms"])]
        for label, values in (
            ("首字延迟", e2e["metrics"]["ttft"]),
            ("SSE 整轮", e2e["metrics"]["sse_duration"]),
        )
    ]


RETRIEVAL = ["方法", "Hit@1", "Hit@3", "MRR@3", "范围外无命中", "P50", "P95"]
JUDGE = ["Ragas 指标", "均值", "有效数", "评分状态"]
E2E = ["用例", "场景", "结果", "失败断言"]
LATENCY = ["口径", "样本量", "P50", "P95"]


def table_markdown(head: list[str], rows: list[list[str]]) -> str:
    def row(values):
        return (
            "| "
            + " | ".join(str(value).replace("|", "&#124;").replace("\n", " ") for value in values)
            + " |"
        )

    return "\n".join([row(head), row(["---"] * len(head)), *(row(values) for values in rows)])


def notes(rag: dict, e2e: dict) -> list[str]:
    cloud = e2e["langsmith"]
    return [
        f"被测模型 `{rag['system_model']}`，裁判 `{rag['judge_model']}`，"
        f"向量模型 `{rag['embedding']}`，Ragas `{rag['ragas_version']}`。",
        "检索表采用预热后的 Top 3，现版平台客服的生产检索入口使用 Hybrid Top 2。"
        "范围外无命中和生成拒答分别按各自 8 道题统计。",
        "政策要点按逐题规则自动核对，完整逐题回复、规则和上下文见 JSON。"
        "Faithfulness 衡量上下文支持程度，裁判分数按有效样本求均值。",
        "SSE 指标只纳入被测回合中实际收到首字或 done 的样本，"
        "包含模型、工具和网络耗时。按最近秩计算百分位。",
        f"LangSmith 项目 `{cloud['project']}`，{CLOUD_STATUS[cloud['status']]}，"
        f"读回 {len(cloud['found'])}/{cloud['expected']} 条预期图谱轨迹。"
        "每轮请求的 TraceId 和对应容器日志保存在 JSON。",
    ]


def markdown(report: dict) -> str:
    rag, e2e = report["rag"], report["mall_e2e"]
    failures = [row for row in e2e_table(e2e) if row[2] == "失败"]
    outside = [
        row["case_id"]
        for row in rag["generation"]
        if row["kind"] == "outside" and not row.get("checks", {}).get("passed")
    ]
    policy = [
        row["case_id"]
        for row in rag["generation"]
        if row.get("reference") and not row.get("checks", {}).get("passed")
    ]
    insights = [
        "范围外答复未通过用例为 " + (", ".join(outside) if outside else "无") + "。",
        "政策要点未通过用例为 " + (", ".join(policy) if policy else "无") + "。",
        "业务场景未通过用例为 "
        + (", ".join(row[0] for row in failures) if failures else "无")
        + "。",
    ]
    return (
        "\n\n".join(
            [
                "# 星河商城智能客服 v3 评测",
                f"报告时间（北京时间） `{report_time(report['generated_at'])}`",
                "\n".join(f"- {note}" for note in notes(rag, e2e)),
                "## 总览",
                table_markdown(["指标", "结果"], summary_metrics(report)),
                "## RAG 检索",
                table_markdown(RETRIEVAL, retrieval_table(rag)),
                "## Ragas 裁判",
                table_markdown(JUDGE, judge_table(rag["generation_metrics"])),
                "## 关键未通过用例",
                "\n".join(f"- {finding}" for finding in insights),
                "## Docker 业务闭环",
                table_markdown(E2E, e2e_table(e2e)),
                "## SSE 延迟",
                table_markdown(LATENCY, latency_table(e2e)),
                "## 复现依据",
                table_markdown(
                    ["输入", "SHA-256 或镜像 ID"],
                    [
                        ["平台政策", rag["policy_sha256"]],
                        ["RAG 题库", rag["case_sha256"]],
                        ["E2E 题库", e2e["case_sha256"]],
                        ["Agent 依赖锁", rag["lock_sha256"]],
                        ["Compose 配置", e2e["compose_sha256"]],
                        *[list(item) for item in e2e["images"].items()],
                    ],
                ),
            ]
        )
        + "\n"
    )


def table_html(head: list[str], rows: list[list[str]]) -> str:
    return (
        '<div class="table-wrap"><table><thead><tr>'
        + "".join(f"<th scope='col'>{escape(value)}</th>" for value in head)
        + "</tr></thead><tbody>"
        + "".join(
            "<tr>" + "".join(f"<td>{escape(value)}</td>" for value in row) + "</tr>" for row in rows
        )
        + "</tbody></table></div>"
    )


CSS = """
:root{color-scheme:light;--ink:#10213b;--muted:#465772;--rule:#dce4eb;--paper:#fff;--bg:#f2f5f7;--brand:#006d68}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:16px/1.65 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
header{padding:44px max(24px,calc((100vw - 1100px)/2));background:#10213b;color:#fff}
header h1{font-size:clamp(28px,5vw,44px);margin:0;line-height:1.25}
header p{margin:12px 0 0;color:#d3dce8}
main{max-width:1150px;margin:0 auto;padding:24px}
section{background:var(--paper);margin:0 0 18px;padding:24px;border:1px solid var(--rule);border-radius:12px}
h2{font-size:22px;margin:0 0 12px}
p{margin:0 0 12px;color:var(--muted)}
code{font-family:ui-monospace,monospace;overflow-wrap:anywhere;color:var(--ink)}
nav{display:flex;gap:16px;flex-wrap:wrap;margin-bottom:18px}
nav a{color:var(--brand);font-weight:650}
.kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px}
.kpi{padding:12px 16px;background:#eaf4f2;border-radius:8px}
.kpi dt{font-size:14px;color:var(--muted)}
.kpi dd{margin:0;font-size:22px;font-weight:675;color:var(--brand);font-variant-numeric:tabular-nums}
.table-wrap{overflow-x:auto}
table{border-collapse:collapse;width:100%;font-size:14px;font-variant-numeric:tabular-nums}
th,td{padding:10px 12px;text-align:left;border-bottom:1px solid var(--rule);vertical-align:top}
th{white-space:nowrap;background:#f6f8fa}
details{border-bottom:1px solid var(--rule);padding:8px 0}
summary{cursor:pointer;font-weight:600}
small{color:var(--muted)}
@media print{body,section{background:#fff}header{background:#fff;color:var(--ink);padding:12px 24px}header p{color:var(--muted)}nav{display:none}section{break-inside:avoid}}
"""


def html(report: dict) -> str:
    rag, e2e = report["rag"], report["mall_e2e"]
    kpis = "".join(
        f'<div class="kpi"><dt>{escape(label)}</dt><dd>{escape(value)}</dd></div>'
        for label, value in summary_metrics(report)
    )
    explanations = "".join(
        f"<p>{escape(note.replace(chr(96), ''))}</p>" for note in notes(rag, e2e)
    )
    rows = []
    for case in e2e["cases"]:
        for turn in case["turns"]:
            traces = ", ".join(turn["trace"]["services"])
            rows.append(
                [
                    case["case_id"],
                    turn["trace_id"],
                    traces,
                    ", ".join(turn["trace"]["tools"]) or "—",
                ]
            )
    out_of_scope = []
    for row in rag["generation"]:
        if row["kind"] == "outside":
            out_of_scope.append(
                [
                    row["case_id"],
                    row["question"],
                    "通过" if row.get("checks", {}).get("passed") else "失败",
                    (row.get("answer") or row.get("error") or "—")[:240],
                ]
            )
    evidence = table_html(["用例", "TraceId", "服务", "观察到的工具"], rows)
    return (
        '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">'
        '<meta name="viewport" content="width=device-width,initial-scale=1">'
        f"<title>星河商城智能客服 v3 评测</title><style>{CSS}</style></head><body>"
        f"<header><h1>星河商城智能客服 v3 评测</h1><p>72 题检索 · 40 道生成题 · 24 个业务场景</p>"
        f"<p>报告时间（UTC） {escape(report['generated_at'])}</p></header>"
        '<main><nav aria-label="报告导航"><a href="#summary">总览</a><a href="#rag">RAG</a>'
        '<a href="#business">业务场景</a><a href="#trace">轨迹</a></nav>'
        f'<section id="summary"><h2>总览</h2><dl class="kpis">{kpis}</dl>{explanations}</section>'
        f'<section id="rag"><h2>RAG 检索</h2>{table_html(RETRIEVAL, retrieval_table(rag))}</section>'
        f"<section><h2>Ragas 裁判</h2>{table_html(JUDGE, judge_table(rag['generation_metrics']))}</section>"
        f"<section><h2>范围外拒答</h2>{table_html(['用例', '问题', '结果', '回复摘录'], out_of_scope)}</section>"
        f'<section id="business"><h2>Docker 业务闭环</h2>{table_html(E2E, e2e_table(e2e))}</section>'
        f"<section><h2>SSE 延迟</h2>{table_html(LATENCY, latency_table(e2e))}</section>"
        f'<section id="trace"><h2>请求轨迹</h2><details><summary>查看每轮 TraceId 与服务</summary>{evidence}</details>'
        f'<p><a href="report_v3.json">逐题原始数据与复现依据</a></p></section></main></body></html>\n'
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rag", type=Path, required=True)
    parser.add_argument("--e2e", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, default=DATA)
    args = parser.parse_args()
    report = report_data(load_json(args.rag), load_json(args.e2e))
    save_json(args.output_dir / "report_v3.json", report)
    (args.output_dir / "report_v3.md").write_text(markdown(report), encoding="utf-8")
    (args.output_dir / "report_v3.html").write_text(html(report), encoding="utf-8")


if __name__ == "__main__":
    main()
