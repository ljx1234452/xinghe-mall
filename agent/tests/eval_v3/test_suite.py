from types import SimpleNamespace

import pytest

from customer_support.policy import load_policy_sections
from scripts.eval_v3 import mall_e2e_eval, rag_eval, report_builder
from scripts.eval_v3.common import DATA, POLICY, load_json, rate, timing


def test_versioned_case_sets_match_current_policy_and_flows():
    rag = load_json(DATA / "rag_cases_v3.json")
    titles = {section.title for section in load_policy_sections(POLICY)}
    rag_eval.validate_cases(rag, titles)
    assert len(titles) == 16
    assert len([item for item in rag if item.get("reference")]) == 32
    mall_e2e_eval.validate_cases(load_json(DATA / "mall_e2e_cases_v3.json"))


def test_retrieval_excludes_outside_items_from_rank_denominator():
    rows = [
        {"expected_title": "政策甲", "rank": 1, "elapsed_ms": 3, "hits": [1]},
        {"expected_title": "政策乙", "rank": 2, "elapsed_ms": 6, "hits": [1, 2]},
        {"expected_title": None, "rank": None, "elapsed_ms": 10, "hits": []},
    ]
    metrics = rag_eval.retrieval_metrics(rows)
    assert metrics["hit_at_1"] == rate(1, 2)
    assert metrics["hit_at_3"] == rate(2, 2)
    assert metrics["mrr_at_3"] == 0.75
    assert metrics["outside_no_hit"] == rate(1, 1)
    assert metrics["latency"] == timing([3, 6, 10]) == {"n": 3, "p50_ms": 6, "p95_ms": 10}


@pytest.mark.asyncio
async def test_judge_receives_actual_context_and_omits_unscored_metrics():
    class Metric:
        def __init__(self):
            self.calls = []

        async def ascore(self, **kwargs):
            self.calls.append(kwargs)
            return SimpleNamespace(value=0.75)

    judge = {name: Metric() for name in rag_eval.JUDGE_METRICS}
    item = {"question": "需要取消吗？", "reference": "先看订单是否发货。"}
    references = [{"title": "订单取消", "content": "原始工具结果"}]
    filled = await rag_eval.score_answer(judge, item, "请确认发货状态。", references)
    empty = await rag_eval.score_answer(judge, item, "请确认发货状态。", [])
    assert filled["faithfulness"] == {"value": 0.75, "status": "ok"}
    assert empty["faithfulness"] == {"value": None, "status": "no_context"}
    assert judge["context_precision"].calls == [
        {
            "user_input": item["question"],
            "reference": item["reference"],
            "retrieved_contexts": ["订单取消\n原始工具结果"],
        }
    ]
    assert len(judge["answer_relevancy"].calls) == 2


def test_trace_matches_id_and_distinguishes_direct_tool_path():
    logs = """mall_app-1 | payload [trace=sample-1]
agent_service-1 | Calling FastMCP tool prepare_order_cancellation [trace=sample-1]
mall_mcp-1 | processing [trace=sample-1]
agent_service-1 | Mall Qwen final request=x tools=list_my_orders [trace=sample-12]"""
    direct = mall_e2e_eval.trace_evidence(logs, "sample-1")
    assert direct["services"] == ["agent_service", "mall_app", "mall_mcp"]
    assert direct["tools"] == ["prepare_order_cancellation"]
    assert not direct["graph_observed"]
    graph = mall_e2e_eval.trace_evidence(logs, "sample-12")
    assert graph["graph_observed"] and graph["tools"] == ["list_my_orders"]


def test_report_requires_complete_compatible_data_and_escapes_cells():
    rag = {
        "complete": True,
        "selection": [None] * 72,
        "generation": [None] * 40,
        "policy_sha256": "platform",
        "system_model": "model",
    }
    e2e = {
        "complete": True,
        "cases": [None] * 24,
        "policy_sha256": "platform",
        "system_model": "model",
    }
    run = report_builder.report_data(rag, e2e)
    assert run["schema_version"] == 3
    with pytest.raises(ValueError, match="same platform policy"):
        report_builder.report_data(rag, {**e2e, "policy_sha256": "other"})
    with pytest.raises(ValueError, match="full"):
        report_builder.report_data(rag, {**e2e, "cases": [{}]})
    assert "&lt;script&gt;" in report_builder.table_html(["答案"], [["<script>"]])
    assert "&#124;" in report_builder.table_markdown(["答案"], [["A|B"]])
