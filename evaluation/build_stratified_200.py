#!/usr/bin/env python3
"""
Build the frozen 200-question 2D-stratified Spider 1.0 Dev subset for:
  - Thesis Section 6.1: Candidate LLM Pre-Experiment Selection
  - Thesis Section 6.5: Cross-Model Robustness Verification

Sampling invariants:
  1. Exact self-weighting hardness strata matching Spider 1.0 Dev (N=1,034):
       Easy=48 (24.0%), Medium=86 (43.0%), Hard=34 (17.0%), Extra=32 (16.0%) -> Total=200.
  2. 20/20 database coverage with proportional per-(db, hardness) quota & exact ~24.5% large-DB share.
  3. De-duplicated Gold SQL priority within each (db, hardness) cell so paraphrase pairs are not double-counted.
  4. Fixed seed (20261207), SHA-256 frozen metadata, and automatic Qwen2.5-7B representativeness verification
     against the already-completed full 1,034-question spider_A0_full & spider_A7_full runs.
"""

from __future__ import annotations

import hashlib
import json
import math
import random
import subprocess
import sys
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
BENCH_DIR = EVAL_DIR / "benchmarks"
SPIDER_DIR = BENCH_DIR / "spider"
REPORTS_DIR = EVAL_DIR / "reports"
DATASETS_DIR = EVAL_DIR / "datasets"
OUT_DATASET = DATASETS_DIR / "spider_dev_stratified_200.json"
OUT_META = DATASETS_DIR / "spider_dev_stratified_200.meta.json"

sys.path.insert(0, str(BENCH_DIR / "test-suite-sql-eval"))
from evaluation import Evaluator  # noqa: E402
from process_sql import Schema, get_schema, get_sql  # noqa: E402


TARGET_BY_HARDNESS = {"easy": 48, "medium": 86, "hard": 34, "extra": 32}
LARGE_DBS = {"student_transcripts_tracking", "dog_kennels", "car_1"}
SEED = 20261207


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def allocate_hamilton(counts: dict[str, int], target_total: int, min_floor: dict[str, int] | None = None) -> dict[str, int]:
    """Largest-remainder proportional allocation respecting capacity and optional minimum floor."""
    min_floor = min_floor or {}
    alloc: dict[str, int] = {}
    for k, cap in counts.items():
        alloc[k] = min(cap, min_floor.get(k, 0))
    rem = target_total - sum(alloc.values())
    if rem <= 0:
        return alloc
    total_cap = sum(counts[k] - alloc[k] for k in counts)
    raw = {k: (counts[k] - alloc[k]) * rem / max(1, total_cap) for k in counts}
    for k in counts:
        add = min(counts[k] - alloc[k], math.floor(raw[k]))
        alloc[k] += add
    leftover = target_total - sum(alloc.values())
    remainders = sorted(
        counts.keys(),
        key=lambda k: (-(raw[k] - math.floor(raw[k])), -counts[k], k),
    )
    for k in remainders:
        if leftover <= 0:
            break
        if alloc[k] < counts[k]:
            alloc[k] += 1
            leftover -= 1
    return alloc


def pick_dedup_sql(items: list[dict[str, Any]], k: int, rng: random.Random) -> list[dict[str, Any]]:
    if k <= 0:
        return []
    shuffled = list(items)
    rng.shuffle(shuffled)
    by_sql: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for it in shuffled:
        norm_sql = " ".join(it["query"].strip().lower().split())
        by_sql[norm_sql].append(it)
    unique_keys = list(by_sql.keys())
    rng.shuffle(unique_keys)
    picked: list[dict[str, Any]] = []
    # Pass 1: at most 1 question per distinct Gold SQL
    for key in unique_keys:
        if len(picked) >= k:
            break
        picked.append(by_sql[key].pop())
    # Pass 2: fill any remaining slots if unique SQLs < k
    if len(picked) < k:
        leftover = [it for grp in by_sql.values() for it in grp]
        rng.shuffle(leftover)
        picked.extend(leftover[: k - len(picked)])
    return picked


def eval_7b_subset(selected_indices: list[int], subset_rows: list[dict[str, Any]]) -> dict[str, Any]:
    out: dict[str, Any] = {}
    for run_name in ("spider_A0_full", "spider_A7_full"):
        jsonl = REPORTS_DIR / run_name / "predictions.jsonl"
        if not jsonl.is_file():
            continue
        by_idx = {int(json.loads(l)["index"]): json.loads(l) for l in jsonl.read_text(encoding="utf-8").splitlines() if l.strip()}
        sub_recs = [by_idx[i] for i in selected_indices]
        sub_dir = REPORTS_DIR / f"model_sel_qwen25_7b_{run_name.split('_')[1]}_200"
        sub_dir.mkdir(parents=True, exist_ok=True)
        # Export Spider official format for exact official test-suite-sql-eval comparison on the 200 subset
        pred_lines = [" ".join((r.get("pred_sql") or "SELECT 1").split()) for r in sub_recs]
        gold_lines = [f"{' '.join(r['gold_sql'].split())}\t{r['db_id']}" for r in sub_recs]
        pred_path = sub_dir / "pred_sql.txt"
        gold_path = sub_dir / "gold_sql.txt"
        pred_path.write_text("\n".join(pred_lines) + "\n", encoding="utf-8")
        gold_path.write_text("\n".join(gold_lines) + "\n", encoding="utf-8")
        (sub_dir / "predictions.jsonl").write_text(
            "\n".join(json.dumps(r, ensure_ascii=False) for r in sub_recs) + "\n", encoding="utf-8"
        )
        proc = subprocess.run(
            [
                sys.executable,
                str(BENCH_DIR / "test-suite-sql-eval" / "evaluation.py"),
                "--gold",
                str(gold_path),
                "--pred",
                str(pred_path),
                "--db",
                str(SPIDER_DIR / "database"),
                "--table",
                str(SPIDER_DIR / "tables.json"),
                "--etype",
                "all",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        (sub_dir / "official_eval_stdout.txt").write_text(proc.stdout or "", encoding="utf-8")
        off_ex = off_em = None
        for ln in (proc.stdout or "").splitlines():
            parts = ln.split()
            if len(parts) >= 6 and parts[0] == "execution":
                off_ex = float(parts[-1])
            elif len(parts) >= 7 and parts[0] == "exact" and parts[1] == "match":
                off_em = float(parts[-1])
        built_ex = sum(1 for r in sub_recs if r.get("ex_correct")) / len(sub_recs)
        avg_in = sum(r.get("prompt_tokens", 0) for r in sub_recs) / len(sub_recs)
        avg_out = sum(r.get("completion_tokens", 0) for r in sub_recs) / len(sub_recs)
        avg_ms = sum(r.get("latency_ms", 0) for r in sub_recs) / len(sub_recs)
        out[run_name] = {
            "n": len(sub_recs),
            "official_ex": off_ex,
            "official_em": off_em,
            "builtin_ex": round(built_ex, 4),
            "avg_prompt_tokens": round(avg_in, 1),
            "avg_completion_tokens": round(avg_out, 1),
            "avg_latency_ms": round(avg_ms, 1),
            "repaired_count": sum(1 for r in sub_recs if r.get("repaired")),
            "mis_clarify": sum(1 for r in sub_recs if r.get("final_status") == "NEED_CLARIFICATION"),
            "mis_reject": sum(1 for r in sub_recs if r.get("final_status") == "REJECTED"),
        }
    return out


def main() -> int:
    rng = random.Random(SEED)
    ev = Evaluator()
    dev = json.loads((SPIDER_DIR / "dev.json").read_text(encoding="utf-8"))
    schemas: dict[str, Schema] = {}
    by_h_db: dict[str, dict[str, list[dict[str, Any]]]] = defaultdict(lambda: defaultdict(list))

    for idx, row in enumerate(dev):
        db = row["db_id"]
        if db not in schemas:
            schemas[db] = Schema(get_schema(str(SPIDER_DIR / "database" / db / f"{db}.sqlite")))
        h = ev.eval_hardness(get_sql(schemas[db], row["query"]))
        enriched = dict(row)
        enriched["orig_index"] = idx
        enriched["question_id"] = f"spider_{idx:04d}"
        enriched["difficulty"] = h
        by_h_db[h][db].append(enriched)

    selected: list[dict[str, Any]] = []
    # Ensure smallest DBs (e.g. real_estate_properties has 4 total, 2 in medium) get guaranteed >=1 coverage
    for h in ("easy", "medium", "hard", "extra"):
        db_counts = {db: len(items) for db, items in by_h_db[h].items()}
        min_floor = {"real_estate_properties": 1} if (h == "medium" and "real_estate_properties" in db_counts) else {}
        quotas = allocate_hamilton(db_counts, TARGET_BY_HARDNESS[h], min_floor=min_floor)
        for db in sorted(quotas.keys()):
            selected.extend(pick_dedup_sql(by_h_db[h][db], quotas[db], rng))

    selected.sort(key=lambda r: r["orig_index"])
    assert len(selected) == 200, f"Expected 200, got {len(selected)}"

    DATASETS_DIR.mkdir(parents=True, exist_ok=True)
    OUT_DATASET.write_text(json.dumps(selected, ensure_ascii=False, indent=2), encoding="utf-8")

    h_dist = dict(Counter(r["difficulty"] for r in selected))
    db_dist = dict(sorted(Counter(r["db_id"] for r in selected).items()))
    large_n = sum(1 for r in selected if r["db_id"] in LARGE_DBS)
    unique_sqls = len({(r["db_id"], " ".join(r["query"].strip().lower().split())) for r in selected})
    rep_7b = eval_7b_subset([r["orig_index"] for r in selected], selected)

    meta = {
        "name": "spider_dev_stratified_200",
        "seed": SEED,
        "total_questions": len(selected),
        "dataset_sha256": sha256_file(OUT_DATASET),
        "unique_databases": len(db_dist),
        "unique_gold_sqls": unique_sqls,
        "large_db_questions": large_n,
        "large_db_ratio": round(large_n / len(selected), 4),
        "hardness_distribution": h_dist,
        "db_distribution": db_dist,
        "qwen25_7b_representativeness_check": rep_7b,
    }
    OUT_META.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(meta, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
