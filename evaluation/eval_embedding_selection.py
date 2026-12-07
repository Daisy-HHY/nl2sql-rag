#!/usr/bin/env python3
"""
Part B (Thesis Section 6.1): Bilingual Embedding Model Selection Benchmark.

Evaluates 3 candidate open-weight bilingual embedding models via SiliconFlow /v1/embeddings:
  1. BAAI/bge-m3                  (1024d, ACL 2024 multi-lingual baseline)
  2. Qwen/Qwen3-Embedding-0.6B    (ultra-lightweight bilingual embedding)
  3. Qwen/Qwen3-Embedding-4B      (large bilingual embedding)

Benchmarks ZERO-LLM pure dense schema retrieval (+ FK BFS completion matching LuceneHybridRetrievalService)
across:
  - Spider 1.0 Dev (ALL 1,034 English questions across 20 SQLite DBs)
  - Chinese Business Regression (ALL 44 executable Chinese questions across campus_demo & order_demo)

Outputs: evaluation/reports/embedding_selection_report.json & .md
"""

from __future__ import annotations

import json
import math
import os
import re
import sqlite3
import time
import urllib.request
from collections import deque
from pathlib import Path
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
BENCH_DIR = EVAL_DIR / "benchmarks"
SPIDER_DIR = BENCH_DIR / "spider"
REPORTS_DIR = EVAL_DIR / "reports"
CHINESE_60 = EVAL_DIR / "datasets" / "chinese_regression_60.json"
DEMO_DATA_DIR = EVAL_DIR.parent / "backend" / "data"

MODELS = [
    "BAAI/bge-m3",
    "Qwen/Qwen3-Embedding-0.6B",
    "Qwen/Qwen3-Embedding-4B",
]


def l2_norm(vec: list[float]) -> list[float]:
    s = math.sqrt(sum(v * v for v in vec))
    if s <= 1e-12:
        return vec
    return [v / s for v in vec]


def cosine(a: list[float], b: list[float]) -> float:
    return sum(x * y for x, y in zip(a, b))


def embed_texts(model: str, texts: list[str], batch_size: int = 32) -> tuple[list[list[float]], float, int]:
    base_url = os.environ.get("NL2SQL_LLM_BASE_URL", "https://api.siliconflow.cn/v1").rstrip("/")
    api_key = os.environ["NL2SQL_LLM_API_KEY"].strip()
    endpoint = f"{base_url}/embeddings"

    # Deduplicate texts so repeated questions/cards are embedded once per model
    uniq: list[str] = []
    idx_map: dict[str, int] = {}
    for t in texts:
        t_clean = (t or "").strip()[:3000]
        if t_clean not in idx_map:
            idx_map[t_clean] = len(uniq)
            uniq.append(t_clean)

    uniq_vecs: list[list[float]] = []
    total_ms = 0.0
    total_tokens = 0

    for start in range(0, len(uniq), batch_size):
        chunk = uniq[start : start + batch_size]
        payload = json.dumps({"model": model, "input": chunk}).encode("utf-8")
        req = urllib.request.Request(
            endpoint,
            data=payload,
            headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
            method="POST",
        )
        last_err = None
        for attempt in range(3):
            try:
                t0 = time.perf_counter()
                with urllib.request.urlopen(req, timeout=90) as resp:
                    data = json.loads(resp.read().decode("utf-8"))
                total_ms += (time.perf_counter() - t0) * 1000.0
                total_tokens += int(data.get("usage", {}).get("total_tokens", 0))
                ordered = sorted(data["data"], key=lambda x: x["index"])
                for item in ordered:
                    uniq_vecs.append(l2_norm(item["embedding"]))
                last_err = None
                break
            except Exception as exc:
                last_err = exc
                time.sleep(1.5 * (attempt + 1))
        if last_err is not None:
            raise RuntimeError(f"Embedding failed for {model}: {last_err}")

    avg_ms_per_text = total_ms / max(1, len(uniq))
    out_vecs = [uniq_vecs[idx_map[(t or "").strip()[:3000]]] for t in texts]
    return out_vecs, avg_ms_per_text, total_tokens


def introspect_sqlite(db_path: Path) -> tuple[dict[str, str], dict[str, list[str]]]:
    conn = sqlite3.connect(f"file:{db_path.resolve().as_posix()}?mode=ro", uri=True)
    try:
        tables = [
            r[0]
            for r in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name"
            ).fetchall()
        ]
        cards: dict[str, str] = {}
        adj: dict[str, list[str]] = {t.lower(): [] for t in tables}
        for t in tables:
            cols = conn.execute(f'PRAGMA table_info("{t}")').fetchall()
            col_names = [c[1] for c in cols]
            cards[t.lower()] = f"{t} {t.replace('_', ' ')} " + " ".join(
                f"{c} {c.replace('_', ' ')}" for c in col_names
            )
            fks = conn.execute(f'PRAGMA foreign_key_list("{t}")').fetchall()
            for fk in fks:
                target = str(fk[2]).lower()
                if target in adj:
                    adj[t.lower()].append(target)
                    adj[target].append(t.lower())
        return cards, adj
    finally:
        conn.close()


def bfs_bridges(anchors: list[str], adj: dict[str, list[str]]) -> list[str]:
    bridges: list[str] = []
    anchor_set = set(anchors)
    for i in range(len(anchors)):
        for j in range(i + 1, len(anchors)):
            s, g = anchors[i], anchors[j]
            q = deque([[s]])
            visited = {s}
            found: list[str] = []
            while q:
                path = q.popleft()
                if path[-1] == g:
                    found = path
                    break
                for nxt in adj.get(path[-1], []):
                    if nxt not in visited:
                        visited.add(nxt)
                        q.append(path + [nxt])
            for mid in found[1:-1]:
                if mid not in anchor_set and mid not in bridges:
                    bridges.append(mid)
    return bridges


def extract_gold_tables(sql: str, known: set[str]) -> list[str]:
    toks = set(re.findall(r"[A-Za-z_][A-Za-z0-9_]*", sql.lower()))
    return sorted(t for t in known if t in toks)


def evaluate_model(
    model: str,
    spider_dev: list[dict[str, Any]],
    spider_schemas: dict[str, tuple[dict[str, str], dict[str, list[str]]]],
    cn_cases: list[dict[str, Any]],
    cn_schemas: dict[str, tuple[dict[str, str], dict[str, list[str]]]],
) -> dict[str, Any]:
    # Build flat list of all texts to embed in minimal batched calls
    all_texts: list[str] = []
    schema_offsets: dict[tuple[str, str], list[tuple[str, int]]] = {}

    for domain, schemas in (("spider", spider_schemas), ("cn", cn_schemas)):
        for db_id, (cards, _) in schemas.items():
            pairs = []
            for tbl, txt in cards.items():
                pairs.append((tbl, len(all_texts)))
                all_texts.append(txt)
            schema_offsets[(domain, db_id)] = pairs

    sp_q_start = len(all_texts)
    for r in spider_dev:
        all_texts.append(r["question"])
    cn_q_start = len(all_texts)
    for r in cn_cases:
        all_texts.append(r["question"])

    vecs, avg_ms, total_tokens = embed_texts(model, all_texts, batch_size=32)
    dim = len(vecs[0]) if vecs else 0

    def score_suite(rows: list[dict[str, Any]], q_start: int, domain: str, schemas: dict[str, tuple[dict[str, str], dict[str, list[str]]]]) -> dict[str, float]:
        recalls_no_fk = []
        full_no_fk = 0
        recalls_fk = []
        full_fk = 0
        top1_hits = 0
        for idx, r in enumerate(rows):
            db_id = r["db_id"] if domain == "spider" else r["db_code"]
            gold_sql = r["query"] if domain == "spider" else r["gold_sql"]
            cards, adj = schemas[db_id]
            gold_tbls = extract_gold_tables(gold_sql, set(cards.keys()))
            if not gold_tbls:
                continue
            q_vec = vecs[q_start + idx]
            scored = [(tbl, cosine(q_vec, vecs[pos])) for tbl, pos in schema_offsets[(domain, db_id)]]
            scored.sort(key=lambda x: (-x[1], x[0]))
            if scored and scored[0][0] in gold_tbls:
                top1_hits += 1

            n_tbls = len(scored)
            anchor_k = 2 if n_tbls <= 5 else min(4, n_tbls)
            anchors = [t for t, _ in scored[:anchor_k]]
            sel_no_fk = set(anchors)
            if len(sel_no_fk) < (3 if n_tbls <= 5 else 5) and len(scored) > anchor_k:
                sel_no_fk.add(scored[anchor_k][0])
            sel_fk = set(sel_no_fk) | set(bfs_bridges(list(sel_no_fk), adj))

            r_nofk = sum(1 for t in gold_tbls if t in sel_no_fk) / len(gold_tbls)
            r_fk = sum(1 for t in gold_tbls if t in sel_fk) / len(gold_tbls)
            recalls_no_fk.append(r_nofk)
            recalls_fk.append(r_fk)
            if r_nofk == 1.0:
                full_no_fk += 1
            if r_fk == 1.0:
                full_fk += 1

        n = max(1, len(recalls_fk))
        return {
            "n": n,
            "top1_hit_rate": round(top1_hits / n, 4),
            "mean_table_recall_no_fk": round(sum(recalls_no_fk) / n, 4),
            "full_table_recall_no_fk": round(full_no_fk / n, 4),
            "mean_table_recall_fk": round(sum(recalls_fk) / n, 4),
            "full_table_recall_fk": round(full_fk / n, 4),
        }

    sp_metrics = score_suite(spider_dev, sp_q_start, "spider", spider_schemas)
    cn_metrics = score_suite(cn_cases, cn_q_start, "cn", cn_schemas)
    return {
        "model": model,
        "dimension": dim,
        "avg_embed_ms_per_text": round(avg_ms, 2),
        "total_tokens": total_tokens,
        "spider_en_1034": sp_metrics,
        "chinese_demo_44": cn_metrics,
    }


def main() -> int:
    spider_dev = json.loads((SPIDER_DIR / "dev.json").read_text(encoding="utf-8"))
    spider_dbs = sorted({r["db_id"] for r in spider_dev})
    spider_schemas = {db: introspect_sqlite(SPIDER_DIR / "database" / db / f"{db}.sqlite") for db in spider_dbs}

    cn_raw = json.loads(CHINESE_60.read_text(encoding="utf-8"))["cases"]
    cn_cases = [c for c in cn_raw if c.get("expected_status") == "SUCCESS" and c.get("gold_sql")]
    # Enrich Chinese table cards with Chinese display names (matching backend seed metadata)
    cn_schemas = {
        "campus_demo": introspect_sqlite(DEMO_DATA_DIR / "campus_demo.sqlite"),
        "order_demo": introspect_sqlite(DEMO_DATA_DIR / "order_demo.sqlite"),
    }
    cn_hints = {
        "campus_demo": {
            "colleges": " 学院表 学院名称 教学楼",
            "majors": " 专业表 专业名称 所属学院",
            "students": " 学生表 学号 姓名 学历 本科生 研究生 学籍状态 在读 休学 退学",
            "courses": " 课程表 课程名称 学分 开课学院",
            "enrollments": " 选课成绩表 选课记录 学期 成绩 分数 均分 挂科 及格",
        },
        "order_demo": {
            "customers": " 客户表 客户名称 区域 华东 华南 华北 西南 客户等级",
            "products": " 商品表 商品名称 类目 品类 单价 电子数码 家居 办公",
            "orders": " 订单表 下单日期 订单状态 已支付 已发货 已取消 有效订单 总金额 成交额",
            "order_items": " 订单明细表 购买数量 件数 成交单价 小计",
        },
    }
    for db_code, extra_map in cn_hints.items():
        cards, adj = cn_schemas[db_code]
        for t, zh in extra_map.items():
            if t in cards:
                cards[t] += zh

    results = []
    for m in MODELS:
        print(f"[EMB-EVAL] Evaluating {m} ...", flush=True)
        res = evaluate_model(m, spider_dev, spider_schemas, cn_cases, cn_schemas)
        results.append(res)
        print(
            f"[EMB-EVAL] {m:28s} | dim={res['dimension']:4d} | {res['avg_embed_ms_per_text']:5.2f}ms/txt | "
            f"Spider Rec(FK)={res['spider_en_1034']['mean_table_recall_fk']*100:.2f}% (Full {res['spider_en_1034']['full_table_recall_fk']*100:.2f}%) | "
            f"CN Rec(FK)={res['chinese_demo_44']['mean_table_recall_fk']*100:.2f}% (Full {res['chinese_demo_44']['full_table_recall_fk']*100:.2f}%)",
            flush=True,
        )

    REPORTS_DIR.mkdir(parents=True, exist_ok=True)
    out_json = REPORTS_DIR / "embedding_selection_report.json"
    out_json.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")

    md = [
        "# 6.1 候选双语 Embedding 模型横向选型对比报告（纯稠密向量检索 + FK BFS）",
        "",
        "| 嵌入模型 | 向量维度 | 均嵌入耗时 (ms/条) | Spider 1,034 表召回 (+FK) | Spider 满表召回 (+FK) | Spider Top-1 命中 | 中文 44 题表召回 (+FK) | 中文满表召回 (+FK) |",
        "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for r in results:
        sp = r["spider_en_1034"]
        cn = r["chinese_demo_44"]
        md.append(
            f"| `{r['model']}` | {r['dimension']} | {r['avg_embed_ms_per_text']:.2f} | "
            f"{sp['mean_table_recall_fk']*100:.2f}% | {sp['full_table_recall_fk']*100:.2f}% | {sp['top1_hit_rate']*100:.2f}% | "
            f"{cn['mean_table_recall_fk']*100:.2f}% | {cn['full_table_recall_fk']*100:.2f}% |"
        )
    out_md = REPORTS_DIR / "embedding_selection_report.md"
    out_md.write_text("\n".join(md) + "\n", encoding="utf-8")
    print(f"\nSaved {out_md} and {out_json}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
