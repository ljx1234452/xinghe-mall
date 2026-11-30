"""Shared I/O and metrics for the current mall evaluation."""

from __future__ import annotations

import hashlib
import json
import math
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data/evaluation/v3"
POLICY = ROOT / "data/policies/customer_service_policy.md"


def load_json(path: Path) -> Any:
    return json.loads(path.read_text(encoding="utf-8"))


def save_json(path: Path, data: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(
        json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8"
    )
    temporary.replace(path)


def fingerprint(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def utc_now() -> str:
    return datetime.now(UTC).isoformat()


def timing(samples: list[float]) -> dict[str, float | int | None]:
    """Nearest-rank percentiles in milliseconds for an explicitly reported sample size."""
    ordered = sorted(samples)
    return {
        "n": len(ordered),
        **{
            name: round(ordered[math.ceil(len(ordered) * proportion) - 1], 2) if ordered else None
            for name, proportion in (("p50_ms", 0.5), ("p95_ms", 0.95))
        },
    }


def rate(positive: int, total: int) -> dict[str, float | int | None]:
    return {"passed": positive, "n": total, "rate": positive / total if total else None}


def select_cases(rows: list[dict], case_ids: list[str]) -> list[dict]:
    if not case_ids:
        return rows
    selected = [row for row in rows if row["case_id"] in case_ids]
    missing = set(case_ids) - {row["case_id"] for row in selected}
    if missing:
        raise ValueError("Unknown case IDs: " + ", ".join(sorted(missing)))
    return selected
