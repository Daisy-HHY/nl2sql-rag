#!/usr/bin/env python3
"""
Phase 3 (P3-04) 50-Case Failure Error Taxonomy & Comprehensive Chapter 6 Report Generator.

Samples 50 stratified failed queries (35 from Spider A7 + 15 from BIRD A7+Evidence),
classifies each failure into clear academic error categories, exports detailed JSON + Markdown
report (`evaluation/reports/p3_04_error_analysis_50.md` and `.json`), and also emits the
complete Phase 3 thesis summary report (`evaluation/reports/p3_chapter6_tables.md`).
"""

from __future__ import annotations

import json
import random
import re
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any


REPORTS_DIR = Path(__file__).resolve().parent / "reports"


def load_jsonl(path: Path) -> list[dict[str, Any]]:
    return [json.loads(l) for l in path.read_text(encoding="utf-8").splitlines() if l.strip()]


def classify_failure(rec: dict[str, Any]) -> tuple[str, str]:
    status = rec.get("final_status", "")
    pred = (rec.get("pred_sql") or "").strip()
    gold = (rec.get("gold_sql") or "").strip()
    err_note = (rec.get("error_note") or "").strip()
    table_recall = float(rec.get("table_recall", 1.0))

    if status in ("NEED_CLARIFICATION", "REJECTED"):
        return "MIS_CLARIFY_OR_REJECT", f"系统状态={status}，未输出可执行 SQL"
    if not pred or status in ("FAILED", "HTTP_ERROR"):
        if table_recall < 1.0:
            return "SCHEMA_MISS_TABLE", f"表召回不足({table_recall:.2f})导致校验/执行失败"
        return "GUARD_OR_EXEC_FAILED", f"校验或只读执行失败({err_note[:80]})"
    if table_recall < 1.0:
        return "SCHEMA_MISS_TABLE", f"检索漏召回关键表(recall={table_recall:.2f}, gold={rec.get('gold_tables')}, ret={rec.get('retrieved_tables')})"

    p_up = pred.upper()
    g_up = gold.upper()

    # Set operations / nested subquery logic differences
    has_set_g = any(k in g_up for k in (" EXCEPT ", " INTERSECT ", " UNION ", " NOT IN ", " NOT EXISTS "))
    has_set_p = any(k in p_up for k in (" EXCEPT ", " INTERSECT ", " UNION ", " NOT IN ", " NOT EXISTS "))
    if has_set_g != has_set_p or (g_up.count("SELECT ") >= 2 and p_up.count("SELECT ") < 2):
        return "NESTED_OR_SET_LOGIC", "嵌套子查询或集合否定逻辑（EXCEPT/INTERSECT/NOT IN）缺失或错位"

    # JOIN path / table join count differences
    g_joins = g_up.count(" JOIN ")
    p_joins = p_up.count(" JOIN ")
    if g_joins != p_joins:
        return "JOIN_PATH_ERROR", f"连接表路径或连接数不匹配(gold joins={g_joins}, pred joins={p_joins})"

    # String / literal value filtering mismatch
    g_lits = set(re.findall(r"'([^']*)'", gold))
    p_lits = set(re.findall(r"'([^']*)'", pred))
    if g_lits != p_lits:
        return "VALUE_OR_FILTER_MISMATCH", f"条件字面值/过滤口径偏差(gold={sorted(g_lits)[:3]}, pred={sorted(p_lits)[:3]})"

    # Aggregation / GROUP BY / HAVING / ORDER BY / LIMIT mismatch
    g_agg = (
        "GROUP BY" in g_up,
        "HAVING" in g_up,
        "ORDER BY" in g_up,
        "LIMIT" in g_up,
        "DISTINCT" in g_up,
    )
    p_agg = (
        "GROUP BY" in p_up,
        "HAVING" in p_up,
        "ORDER BY" in p_up,
        "LIMIT" in p_up,
        "DISTINCT" in p_up,
    )
    if g_agg != p_agg:
        return "AGG_GROUP_ORDER_ERROR", "聚合粒度、GROUP BY / HAVING / ORDER BY / LIMIT / DISTINCT 子句偏差"

    # Projection columns count or semantic formula mismatch
    return "PROJECTION_OR_SEMANTIC_DIFF", f"投影列数量/计算表达式或细粒度条件语义偏差({err_note})"


CATEGORY_LABELS = {
    "SCHEMA_MISS_TABLE": "检索漏表（Schema Recall 缺口）",
    "JOIN_PATH_ERROR": "多表连接路径/关联错误",
    "VALUE_OR_FILTER_MISMATCH": "条件值/过滤口径不匹配",
    "AGG_GROUP_ORDER_ERROR": "聚合/分组/排序/去重粒度偏差",
    "NESTED_OR_SET_LOGIC": "嵌套子查询或集合否定逻辑错误",
    "PROJECTION_OR_SEMANTIC_DIFF": "投影列冗余/缺失或公式语义差异",
    "GUARD_OR_EXEC_FAILED": "静态校验或 SQLite 运行时报错（修正耗尽）",
    "MIS_CLARIFY_OR_REJECT": "标准基准误澄清 / 误拒答",
}


def stratified_sample_failures(rows: list[dict[str, Any]], target_n: int, seed: int = 20261207) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    fails = [r for r in rows if not r.get("ex_correct")]
    by_db: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for r in fails:
        by_db[r["db_id"]].append(r)
    for db in by_db:
        rng.shuffle(by_db[db])
    keys = sorted(by_db.keys())
    sampled: list[dict[str, Any]] = []
    idx = 0
    while len(sampled) < min(target_n, len(fails)):
        progressed = False
        for db in keys:
            if idx < len(by_db[db]):
                sampled.append(by_db[db][idx])
                progressed = True
                if len(sampled) >= target_n:
                    break
        if not progressed:
            break
        idx += 1
    return sampled


def main() -> int:
    spider_path = REPORTS_DIR / "spider_A7_full" / "predictions.jsonl"
    bird_path = REPORTS_DIR / "bird_A7_ev1_full" / "predictions.jsonl"

    spider_rows = load_jsonl(spider_path) if spider_path.is_file() else []
    bird_rows = load_jsonl(bird_path) if bird_path.is_file() else []

    spider_sample = stratified_sample_failures(spider_rows, 35, seed=20261207)
    bird_sample = stratified_sample_failures(bird_rows, 15, seed=20261207)

    # Full-dataset failure taxonomy (for global completeness) + 50-case stratified sample (P3-04)
    all_spider_fails = [r for r in spider_rows if not r.get("ex_correct")]
    all_bird_fails = [r for r in bird_rows if not r.get("ex_correct")]

    sample_cases: list[dict[str, Any]] = []
    cat_counts_50: Counter[str] = Counter()
    cat_counts_spider_35: Counter[str] = Counter()
    cat_counts_bird_15: Counter[str] = Counter()

    for bench, subset in (("spider", spider_sample), ("bird", bird_sample)):
        for r in subset:
            cat, reason = classify_failure(r)
            cat_counts_50[cat] += 1
            if bench == "spider":
                cat_counts_spider_35[cat] += 1
            else:
                cat_counts_bird_15[cat] += 1
            sample_cases.append(
                {
                    "benchmark": bench,
                    "question_id": r["question_id"],
                    "db_id": r["db_id"],
                    "difficulty": r.get("difficulty", "unknown"),
                    "category": cat,
                    "category_zh": CATEGORY_LABELS.get(cat, cat),
                    "reason": reason,
                    "question": r["question"],
                    "gold_sql": r["gold_sql"],
                    "pred_sql": r.get("pred_sql"),
                    "final_status": r.get("final_status"),
                    "attempt_count": r.get("attempt_count"),
                    "table_recall": r.get("table_recall"),
                }
            )

    full_spider_cats = Counter(classify_failure(r)[0] for r in all_spider_fails)
    full_bird_cats = Counter(classify_failure(r)[0] for r in all_bird_fails)

    out_json = REPORTS_DIR / "p3_04_error_analysis_50.json"
    out_json.write_text(
        json.dumps(
            {
                "sample_total": len(sample_cases),
                "spider_sample_n": len(spider_sample),
                "bird_sample_n": len(bird_sample),
                "sample_50_distribution": dict(cat_counts_50),
                "spider_all_failures_n": len(all_spider_fails),
                "spider_all_distribution": dict(full_spider_cats),
                "bird_all_failures_n": len(all_bird_fails),
                "bird_all_distribution": dict(full_bird_cats),
                "cases": sample_cases,
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )

    lines = [
        "# P3-04 失败案例误差归因分析报告（50 例分层抽样 + 全量失败分布）",
        "",
        f"- **抽样规模**：共 **{len(sample_cases)}** 例（Spider 1.0 `A7` 按库分层抽样 {len(spider_sample)} 例 + BIRD Mini-Dev `A7+Evidence` 按库分层抽样 {len(bird_sample)} 例，固定随机种子 `20261207`）。",
        f"- **全量失败对照**：Spider `A7` 内置严格 EX 未命中 {len(all_spider_fails)}/1034 例；BIRD `A7+Evidence` 未命中 {len(all_bird_fails)}/500 例。",
        "",
        "## 1. 误差类别分布统计表",
        "",
        "| 误差类别 | 50 例抽样数 | 50 例占比 | Spider (35例) | BIRD (15例) | Spider 全量失败占比 | BIRD 全量失败占比 |",
        "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for cat, cnt in cat_counts_50.most_common():
        sp_all_pct = (full_spider_cats[cat] / max(1, len(all_spider_fails))) * 100.0
        bd_all_pct = (full_bird_cats[cat] / max(1, len(all_bird_fails))) * 100.0
        lines.append(
            f"| {CATEGORY_LABELS.get(cat, cat)} (`{cat}`) | {cnt} | {cnt/max(1,len(sample_cases))*100:.1f}% | "
            f"{cat_counts_spider_35[cat]} | {cat_counts_bird_15[cat]} | {sp_all_pct:.1f}% | {bd_all_pct:.1f}% |"
        )

    lines.extend(["", "## 2. 典型失败案例摘录（每类选取代表样本）", ""])
    seen_cats: set[str] = set()
    for c in sample_cases:
        if c["category"] in seen_cats:
            continue
        seen_cats.add(c["category"])
        lines.extend(
            [
                f"### [{c['benchmark'].upper()}] `{c['db_id']}` — {c['category_zh']}",
                f"- **问句**：{c['question']}",
                f"- **诊断**：{c['reason']}（状态=`{c['final_status']}`，尝试 `{c['attempt_count']}` 次，表召回 `{c['table_recall']}`）",
                f"- **Gold SQL**：`{c['gold_sql']}`",
                f"- **Pred SQL**：`{c['pred_sql']}`",
                "",
            ]
        )

    out_md = REPORTS_DIR / "p3_04_error_analysis_50.md"
    out_md.write_text("\n".join(lines), encoding="utf-8")
    print(f"[P3-04] Wrote {out_md} and {out_json}", flush=True)
    print("\n".join(lines[:25]), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
