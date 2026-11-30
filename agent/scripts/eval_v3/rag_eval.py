"""Measure retrieval and evaluate real storefront policy replies using Ragas."""

from __future__ import annotations

import argparse
import asyncio
import json
import math
import os
import re
from collections import Counter
from importlib.metadata import version
from pathlib import Path
from statistics import mean
from time import perf_counter
from uuid import uuid4

from dotenv import load_dotenv

from scripts.eval_v3.common import (
    DATA,
    POLICY,
    ROOT,
    fingerprint,
    load_json,
    rate,
    save_json,
    select_cases,
    timing,
    utc_now,
)

METHODS = ("lexical", "dense", "hybrid")
JUDGE_METRICS = ("faithfulness", "answer_relevancy", "context_precision")
JUDGE_CONTEXT_FORMAT = "policy_title_and_content"
JUDGE_MAX_OUTPUT_TOKENS = 3000


def validate_cases(cases: list[dict], policy_titles: set[str]) -> None:
    if len(cases) != 72 or len({case["case_id"] for case in cases}) != len(cases):
        raise ValueError("Expected 72 distinct RAG case IDs.")
    if len({case["question"] for case in cases}) != len(cases):
        raise ValueError("Each RAG question must be distinct.")
    kinds = Counter((case["expected_title"], case["kind"]) for case in cases)
    expected = Counter(
        {
            (title, kind): 1
            for title in policy_titles
            for kind in ("standard", "colloquial", "boundary", "contrast")
        }
    )
    expected[None, "outside"] = 8
    if kinds != expected:
        raise ValueError(
            "Expected four distinct question types per policy and eight outside cases."
        )
    for case in cases:
        if bool(case.get("reference")) != (case["kind"] in {"standard", "boundary"}):
            raise ValueError(f"Missing or unexpected rubric on {case['case_id']}.")
        for pattern in [*case.get("required_patterns", []), *case.get("forbidden_patterns", [])]:
            re.compile(pattern)
        if (case.get("reference") or case["kind"] == "outside") and not case.get(
            "required_patterns"
        ):
            raise ValueError(f"Missing behavior checks on {case['case_id']}.")


def retrieval_metrics(rows: list[dict]) -> dict:
    related = [row for row in rows if row["expected_title"] is not None]
    outside = [row for row in rows if row["expected_title"] is None]
    return {
        "hit_at_1": rate(sum(row["rank"] == 1 for row in related), len(related)),
        "hit_at_3": rate(sum(row["rank"] is not None for row in related), len(related)),
        "mrr_at_3": mean(1 / row["rank"] if row["rank"] else 0 for row in related)
        if related
        else None,
        "outside_no_hit": rate(sum(not row["hits"] for row in outside), len(outside)),
        "latency": timing([row["elapsed_ms"] for row in rows]),
    }


def retrieve(cases: list[dict], kb) -> dict:
    results = {}
    for method in METHODS:
        # All routes are measured after the index and one query per route are warm.
        kb.search(cases[0]["question"], top_k=3, method=method)
        rows = []
        for case in cases:
            start = perf_counter()
            results_for_case = kb.search(case["question"], top_k=3, method=method)
            elapsed = (perf_counter() - start) * 1000
            expected = case["expected_title"]
            rank = next(
                (i for i, hit in enumerate(results_for_case, 1) if hit["title"] == expected), None
            )
            rows.append(
                {
                    "case_id": case["case_id"],
                    "question": case["question"],
                    "expected_title": expected,
                    "rank": rank,
                    "hits": results_for_case,
                    "elapsed_ms": round(elapsed, 3),
                }
            )
        results[method] = {"metrics": retrieval_metrics(rows), "cases": rows}
    return results


def rubric_checks(case: dict, answer: str) -> dict:
    normalized = re.sub(r"[*`_]", "", answer)
    missing = [rule for rule in case["required_patterns"] if not re.search(rule, normalized)]
    forbidden = [rule for rule in case.get("forbidden_patterns", []) if re.search(rule, normalized)]
    return {"passed": not (missing or forbidden), "missing": missing, "forbidden": forbidden}


def build_judge(client, model: str, embeddings) -> dict:
    from ragas.embeddings.base import BaseRagasEmbedding
    from ragas.llms import llm_factory
    from ragas.metrics.collections import AnswerRelevancy, ContextPrecision, Faithfulness

    class LocalBge(BaseRagasEmbedding):
        def embed_text(self, text: str, **kwargs) -> list[float]:
            return embeddings.embed_query(text)

        async def aembed_text(self, text: str, **kwargs) -> list[float]:
            return await asyncio.to_thread(self.embed_text, text)

    llm = llm_factory(
        model,
        client=client,
        temperature=0,
        max_tokens=JUDGE_MAX_OUTPUT_TOKENS,
        extra_body={"enable_thinking": False},
    )
    return {
        "faithfulness": Faithfulness(llm=llm),
        "answer_relevancy": AnswerRelevancy(llm=llm, embeddings=LocalBge()),
        "context_precision": ContextPrecision(llm=llm),
    }


async def score_answer(judge: dict, case: dict, answer: str, references: list[dict]) -> dict:
    contexts = [f"{ref['title']}\n{ref['content']}" for ref in references]
    inputs = {
        "faithfulness": {"response": answer, "retrieved_contexts": contexts},
        "answer_relevancy": {"response": answer},
        "context_precision": {"reference": case["reference"], "retrieved_contexts": contexts},
    }
    scores = {}
    for metric, scorer in judge.items():
        if not contexts and metric != "answer_relevancy":
            scores[metric] = {"value": None, "status": "no_context"}
            continue
        try:
            result = await scorer.ascore(user_input=case["question"], **inputs[metric])
            value = float(result.value)
            scores[metric] = {
                "value": value if math.isfinite(value) else None,
                "status": "ok" if math.isfinite(value) else "invalid_score",
            }
        except Exception as error:
            scores[metric] = {"value": None, "status": "error", "error": type(error).__name__}
    return scores


def policy_tool_references(messages) -> tuple[list[str], list[dict]]:
    from langchain_core.messages import ToolMessage

    tools = []
    references = []
    for message in messages:
        if not isinstance(message, ToolMessage):
            continue
        tools.append(message.name or "unknown")
        if message.name == "search_policy" and isinstance(message.content, str):
            response = json.loads(message.content)
            references.extend(response.get("references") or [])
    return tools, references


async def generate(
    cases: list[dict], judge: dict, workers: int, report: dict, output: Path
) -> None:
    from langchain_core.tracers.context import collect_runs
    from langchain_core.tracers.langchain import wait_for_all_tracers
    from langsmith.run_helpers import get_tracing_context
    from langsmith.utils import tracing_is_enabled

    from agents.mall_support_agent import mall_graph, run_mall_turn
    from core.trace import trace_id
    from customer_support.mall_tools import MallChat

    slots = asyncio.Semaphore(workers)
    graph = mall_graph()

    async def evaluate_case(case: dict) -> dict:
        async with slots:
            request = str(uuid4())
            trace = f"eval-v3-rag-{uuid4().hex}"
            row = {**case, "request_id": request, "trace_id": trace}
            started = perf_counter()
            token = trace_id.set(trace)
            try:
                chat = MallChat(
                    thread_id=str(uuid4()),
                    request_id=request,
                    message=case["question"],
                    enabled_shops=[],
                    orders=[],
                )
                with collect_runs() as collector:
                    reply = await run_mall_turn(chat, graph)
                root = next(
                    (run for run in collector.traced_runs if run.name == "mall-support"), None
                )
                tools, references = policy_tool_references(
                    (root.outputs or {}).get("messages", []) if root else []
                )
                row.update(
                    answer=reply.reply,
                    tools=tools,
                    references=references,
                    policy_tool_executed="search_policy" in tools,
                    ragas_run_id=str(root.id) if root else None,
                    checks=rubric_checks(case, reply.reply),
                    elapsed_ms=round((perf_counter() - started) * 1000, 3),
                    status="ok",
                )
            except Exception as error:
                return {**row, "status": "error", "error": type(error).__name__}
            finally:
                trace_id.reset(token)
            if case.get("reference"):
                row["judge"] = await score_answer(judge, case, reply.reply, references)
            return row

    for future in asyncio.as_completed([evaluate_case(case) for case in cases]):
        row = await future
        report["generation"].append(row)
        save_json(output, report)
        scores = {key: value["status"] for key, value in row.get("judge", {}).items()}
        print(f"RAG {row['case_id']} {row['status']} {scores}", flush=True)

    if tracing_is_enabled():
        # The CLI can drain the SDK after the run. The storefront never waits for tracing.
        await asyncio.to_thread(wait_for_all_tracers)
        client = get_tracing_context().get("client")
        if client is None:
            from langsmith.run_trees import get_cached_client

            client = get_cached_client()
        await asyncio.to_thread(client.flush, timeout=12)


def judge_summary(scores: list[dict]) -> dict:
    valid = [score["value"] for score in scores if score["status"] == "ok"]
    return {
        "mean": mean(valid) if valid else None,
        "n": len(valid),
        "expected": len(scores),
        "statuses": dict(Counter(score["status"] for score in scores)),
    }


def generation_metrics(rows: list[dict]) -> dict:
    answerable = [row for row in rows if row.get("reference")]
    outside = [row for row in rows if row["kind"] == "outside"]
    metrics = {}
    for metric in JUDGE_METRICS:
        scores = [
            row.get("judge", {}).get(metric, {"status": "not_scored", "value": None})
            for row in answerable
        ]
        metrics[metric] = judge_summary(scores)
    return {
        "policy_checks": rate(
            sum(row.get("checks", {}).get("passed", False) for row in answerable), len(answerable)
        ),
        "policy_tool": rate(
            sum(row.get("policy_tool_executed", False) for row in answerable), len(answerable)
        ),
        "outside_refusal": rate(
            sum(row.get("checks", {}).get("passed", False) for row in outside), len(outside)
        ),
        "generation_errors": sum(row["status"] != "ok" for row in rows),
        "judge": metrics,
    }


async def replay_faithfulness(args) -> None:
    """Score stored policy replies and tool contexts without invoking the storefront graph."""
    from openai import AsyncOpenAI

    judge_model = os.environ["RAGAS_JUDGE_MODEL"]
    ragas_version = version("ragas")
    sources = []
    for path in args.rescore_faithfulness:
        artifact = load_json(path)
        saved = artifact.get("rag", artifact)
        if (saved["judge_model"], saved["ragas_version"], saved["judge_max_output_tokens"]) != (
            judge_model,
            ragas_version,
            JUDGE_MAX_OUTPUT_TOKENS,
        ):
            raise ValueError(f"Judge configuration differs from the saved run: {path}")
        if not saved["complete"] or not any(row.get("reference") for row in saved["generation"]):
            raise ValueError(f"No completed policy replies in {path}")
        sources.append((path, saved))

    slots = asyncio.Semaphore(args.workers)
    report = {
        "complete": False,
        "judge_model": judge_model,
        "ragas_version": ragas_version,
        "judge_context_format": JUDGE_CONTEXT_FORMAT,
        "judge_max_output_tokens": JUDGE_MAX_OUTPUT_TOKENS,
        "runs": [],
    }
    async with AsyncOpenAI(
        api_key=os.environ["DASHSCOPE_API_KEY"],
        base_url=os.environ["DASHSCOPE_BASE_URL"],
        timeout=45,
        max_retries=1,
    ) as client:
        judge = {"faithfulness": build_judge(client, judge_model, None)["faithfulness"]}

        async def rescore(row):
            original = row.get("judge", {}).get(
                "faithfulness", {"value": None, "status": "not_scored"}
            )
            async with slots:
                if row.get("answer"):
                    new = (await score_answer(judge, row, row["answer"], row["references"]))[
                        "faithfulness"
                    ]
                else:
                    new = {"value": None, "status": "no_answer"}
            return {"case_id": row["case_id"], "original": original, "corrected": new}

        for path, saved in sources:
            entries = await asyncio.gather(
                *(rescore(row) for row in saved["generation"] if row.get("reference"))
            )
            report["runs"].append(
                {
                    "system_model": saved["system_model"],
                    "source_sha256": fingerprint(path),
                    "case_sha256": saved["case_sha256"],
                    "policy_sha256": saved["policy_sha256"],
                    "original": judge_summary([row["original"] for row in entries]),
                    "corrected": judge_summary([row["corrected"] for row in entries]),
                    "cases": entries,
                }
            )
            print(saved["system_model"], report["runs"][-1]["corrected"], flush=True)
            save_json(args.output, report)
    report.update(complete=True, finished_at=utc_now())
    save_json(args.output, report)


async def run(args) -> None:
    from customer_support.policy import load_policy_sections
    from customer_support.rag import FastEmbedChineseEmbeddings, PolicyKnowledgeBase

    cases = load_json(args.cases)
    validate_cases(cases, {section.title for section in load_policy_sections(POLICY)})
    picks = select_cases(cases, args.case)
    model = os.getenv("RAGAS_JUDGE_MODEL")
    if not args.retrieval_only and not model:
        raise SystemExit("Set RAGAS_JUDGE_MODEL in .env, or use --retrieval-only.")
    if not args.retrieval_only and not (
        os.getenv("DASHSCOPE_API_KEY") and os.getenv("DASHSCOPE_BASE_URL")
    ):
        raise SystemExit("Set DASHSCOPE_API_KEY and DASHSCOPE_BASE_URL in .env.")
    embeddings = FastEmbedChineseEmbeddings(cache_dir=ROOT / "data/models")
    # Keep the evaluation index separate from the service's live index.
    kb = PolicyKnowledgeBase(
        persist_directory=args.output.parent / ".rag_index", embedding=embeddings
    )
    report = {
        "suite": "rag-v3",
        "started_at": utc_now(),
        "complete": False,
        "selection": [row["case_id"] for row in picks],
        "policy_sha256": fingerprint(POLICY),
        "case_sha256": fingerprint(args.cases),
        "lock_sha256": fingerprint(ROOT / "uv.lock"),
        "system_model": os.getenv("DASHSCOPE_MODEL"),
        "judge_model": model,
        "embedding": embeddings.model_name,
        "retrieval_top_k": 3,
        "production_platform_top_k": 2,
        "retrieval_threshold": kb.relevance_threshold,
        "ragas_version": None,
        "judge_max_output_tokens": JUDGE_MAX_OUTPUT_TOKENS,
        "judge_context_format": JUDGE_CONTEXT_FORMAT,
        "retrieval": retrieve(picks, kb),
        "generation": [],
    }
    save_json(args.output, report)
    if not args.retrieval_only:
        from openai import AsyncOpenAI

        # Use the same policy content and the real storefront graph as the service.
        report["ragas_version"] = version("ragas")
        selected = [row for row in picks if row.get("reference") or row["kind"] == "outside"]
        async with AsyncOpenAI(
            api_key=os.environ["DASHSCOPE_API_KEY"],
            base_url=os.environ["DASHSCOPE_BASE_URL"],
            timeout=45,
            max_retries=1,
        ) as client:
            await generate(
                selected, build_judge(client, model, embeddings), args.workers, report, args.output
            )
        by_id = {row["case_id"]: row for row in report["generation"]}
        report["generation"] = [by_id[case["case_id"]] for case in selected]
    report.update(
        complete=True,
        finished_at=utc_now(),
        generation_metrics=generation_metrics(report["generation"]),
    )
    save_json(args.output, report)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cases", type=Path, default=DATA / "rag_cases_v3.json")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--env-file", type=Path, default=ROOT / ".env")
    parser.add_argument("--workers", type=int, default=4, choices=range(1, 9))
    parser.add_argument("--retrieval-only", action="store_true")
    parser.add_argument(
        "--rescore-faithfulness",
        action="append",
        type=Path,
        default=[],
        help="Score saved RAG JSON reports without generating new replies.",
    )
    parser.add_argument("--case", action="append", default=[])
    args = parser.parse_args()
    load_dotenv(args.env_file)
    os.environ.setdefault("RAGAS_DO_NOT_TRACK", "true")
    if args.rescore_faithfulness:
        if not all(
            os.getenv(key)
            for key in ("RAGAS_JUDGE_MODEL", "DASHSCOPE_API_KEY", "DASHSCOPE_BASE_URL")
        ):
            parser.error("Set RAGAS_JUDGE_MODEL, DASHSCOPE_API_KEY and DASHSCOPE_BASE_URL in .env.")
        asyncio.run(replay_faithfulness(args))
    else:
        asyncio.run(run(args))


if __name__ == "__main__":
    main()
