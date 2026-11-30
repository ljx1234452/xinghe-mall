"""Immutable per-shop policy indexes for the mall Agent."""

import hashlib
import json
import math
import os
import re
from functools import lru_cache
from pathlib import Path
from tempfile import NamedTemporaryFile
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from customer_support.rag import FastEmbedChineseEmbeddings, _search_units


class PolicyModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")


class PolicyScope(PolicyModel):
    # 店铺政策版本坐标（shop_id + 不可变 UUID version_id），对应磁盘上独立的 JSON 索引文件。
    shop_id: str = Field(pattern=r"^[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?$")
    version_id: UUID

    def path(self) -> Path:
        return Path(os.environ.get("MALL_POLICY_INDEX_DIR", "data/mall-policy")) / self.shop_id / f"{self.version_id}.json"


class FAQ(PolicyModel):
    question: str = Field(min_length=1, max_length=120)
    answer: str = Field(min_length=1, max_length=500)


class Content(PolicyModel):
    shipping: str = Field(max_length=300)
    carrier: str = Field(max_length=300)
    free_shipping: str = Field(max_length=300)
    after_sales: str = Field(max_length=500)
    faqs: list[FAQ] = Field(max_length=30)


class PolicyBuild(PolicyModel):
    scope: PolicyScope
    content: Content


@lru_cache(maxsize=1)
def embeddings() -> FastEmbedChineseEmbeddings:
    return FastEmbedChineseEmbeddings()


def build_index(build: PolicyBuild, *, dense: bool) -> None:
    # 构建不可变的单店单版本政策索引：校验内容 SHA-256 指纹幂等性（同版本严禁篡改内容），
    # 预计算结构化字段与 FAQ 向量后通过临时文件 + fsync + os.link 原子落盘，避免并发读到半写文件。
    path = build.scope.path()
    fingerprint = hashlib.sha256(build.content.model_dump_json().encode()).hexdigest()
    if path.is_file():
        if json.loads(path.read_text(encoding="utf-8"))["fingerprint"] != fingerprint:
            raise ValueError("Policy version is immutable")
        return
    content = build.content
    entries = [
        {"title": title, "content": value, "topic": topic}
        for title, value, topic in (
            ("发货时效", content.shipping, "shipping"),
            ("快递", content.carrier, "carrier"),
            ("包邮条件", content.free_shipping, "free_shipping"),
            ("店铺售后服务", content.after_sales, "after_sales"),
        )
        if value
    ]
    entries.extend({"title": faq.question, "content": faq.answer, "topic": "faq"} for faq in content.faqs)
    vectors = embeddings().embed_documents(
        [f"{entry['title']}\n{entry['content']}" for entry in entries]
    ) if dense and entries else []
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile("w", encoding="utf-8", dir=path.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            json.dump({"fingerprint": fingerprint, "entries": entries, "vectors": vectors}, output, ensure_ascii=False)
            output.flush()
            os.fsync(output.fileno())
            os.link(temporary, path)
        except FileExistsError:
            if json.loads(path.read_text(encoding="utf-8"))["fingerprint"] != fingerprint:
                raise ValueError("Policy version is immutable") from None
        finally:
            temporary.unlink()


_TOPICS = (
    ("free_shipping", re.compile(r"包邮|免运费|运费|邮费")),
    ("carrier", re.compile(r"哪[个家种]?快递|什么快递|用.*快递|发.*快递|快递公司|寄.*快递")),
    ("shipping", re.compile(r"多久.*发货|何时.*发货|什么时候.*发货|几点.*发货|发货时间|发货时效|当天发|当日发")),
    ("after_sales", re.compile(r"补发|换货|破损|少件|维修|售后服务|保修")),
)


def _topic(query: str) -> str | None:
    return next((name for name, pattern in _TOPICS if pattern.search(query)), None)


def _entries(scope: PolicyScope):
    try:
        value = json.loads(scope.path().read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(value, dict) or not isinstance(value.get("entries"), list) or not isinstance(value.get("vectors"), list):
        return None
    return value


def index_available(scope: PolicyScope) -> bool:
    return _entries(scope) is not None


def _lexical(query_units: set[str], title: str) -> float:
    return len(query_units & _search_units(title)) / len(query_units) if query_units else 0.0


def is_shop_policy_question(scope: PolicyScope, query: str) -> bool:
    # 判断提问是否命中店铺级结构化政策主题（包邮/快递/发货时效/售后）或高字面重合的店铺 FAQ。
    if _topic(query) is not None:
        return True
    index = _entries(scope)
    units = _search_units(query)
    return bool(index) and any(
        entry["topic"] == "faq" and _lexical(units, entry["title"]) >= 0.55
        for entry in index["entries"]
    )


def _cosine(left: list[float], right: list[float]) -> float:
    scale = math.hypot(*left) * math.hypot(*right)
    return sum(a * b for a, b in zip(left, right, strict=True)) / scale if scale else 0.0


def search(scope: PolicyScope, query: str, *, dense: bool) -> list[dict] | None:
    # 检索指定版本的店铺政策：索引缺失返回 None（触发暂不可核实提示）；结构化主题直接精确返回，其余对 FAQ 做字面+余弦语义检索。
    index = _entries(scope)
    if index is None:
        return None
    entries = index["entries"]
    topic = _topic(query)
    structured = next((entry for entry in entries if entry["topic"] == topic), None)
    if structured is not None:
        return [structured]

    vectors = index["vectors"] if dense else []
    query_vector = embeddings().embed_query(query) if vectors else None
    units = _search_units(query)
    scored = []
    for i, entry in enumerate(entries):
        if entry["topic"] != "faq":
            continue
        lexical = _lexical(units, entry["title"])
        semantic = _cosine(query_vector, vectors[i]) if query_vector is not None else 0.0
        if lexical >= 0.38 or semantic >= 0.60:
            scored.append((max(lexical, semantic), entry))
    scored.sort(key=lambda item: item[0], reverse=True)
    return [entry for _, entry in scored[:2]]
