#!/usr/bin/env python3
"""
Phase 3 Experiment Aggregator & Paired Statistical Significance (McNemar) Analyzer.

Reads completed run directories under evaluation/reports/<run_name>/ (manifest.json,
predictions.jsonl, official_eval_stdout.txt) and prints:
  1. Main comparison Markdown table (Official EM / EX, Built-in EX, Schema Table Recall,
     Repaired Successes, Avg Prompt/Completion Tokens, Avg/P95 Latency, API Errors).
  2. Official Spider difficulty breakdown (Easy / Medium / Hard / Extra / All).
  3. Paired McNemar significance test + net gain breakdown (0->1 vs 1->0) vs baseline run (e.g. A0).
  4. Schema-size stratification (Small <=4 tables vs Medium/Large >=5 tables) for Token & Recall analysis.
"""

from __future__ import annotations

import argparse
import json
import math
import re
from pathlib import Path
from typing import Any


REPORTS_DIR = Path(__file__).resolve().parent / "reports"


def parse_spider_official(stdout_text: str) -> dict[str, dict[str, float]]:
    out: dict[str, dict[str, float]] = {}
    for line in stdout_text.splitlines():
        m_ex = re.match(r"^\s*execution\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)", line)
        if m_ex:
            out["execution"] = {
                "easy": float(m_ex.group(1)),
                "medium": float(m_ex.group(2)),
                "hard": float(m_ex.group(3)),
                "extra": float(m_ex.group(4)),
                "all": float(m_ex.group(5)),
            }
        m_em = re.match(r"^\s*exact match\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)", line)
        if m_em:
            out["exact_match"] = {
                "easy": float(m_em.group(1)),
                "medium": float(m_em.group(2)),
                "hard": float(m_em.group(3)),
                "extra": float(m_em.group(4)),
                "all": float(m_em.group(5)),
            }
        m_cnt = re.match(r"^\s*count\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)", line)
        if m_cnt:
            out["count"] = {
                "easy": int(m_cnt.group(1)),
                "medium": int(m_cnt.group(2)),
                "hard": int(m_cnt.group(3)),
                "extra": int(m_cnt.group(4)),
                "all": int(m_cnt.group(5)),
            }
    return out


def mcnemar_exact_p(n01: int, n10: int) -> tuple[float, float]:
    """
    Returns (chi2_continuity_corrected, two_sided_exact_binomial_p).
    n01: baseline wrong (0) -> target right (1)
    n10: baseline right (1) -> target wrong (0)
    """
    n = n01 + n10
    if n == 0:
        return 0.0, 1.0
    chi2 = (max(0.0, abs(n01 - n10) - 1.0) ** 2) / n
    k = min(n01, n10)
    # Exact two-sided binomial p-value with p=0.5
    tail = sum(math.comb(n, i) for i in range(0, k + 1)) * (0.5 ** n)
    p_exact = min(1.0, 2.0 * tail)
    return round(chi2, 4), p_exact


def load_run(run_dir: Path) -> dict[str, Any]:
    manifest = json.loads((run_dir / "manifest.json").read_text(encoding="utf-8"))
    preds: dict[int, dict[str, Any]] = {}
    for line in (run_dir / "predictions.jsonl").read_text(encoding="utf-8").splitlines():
        if line.strip():
            rec = json.loads(line)
            preds[int(rec["index"])] = rec
    official_txt = ""
    txt_file = run_dir / "official_eval_stdout.txt"
    if txt_file.is_file():
        official_txt = txt_file.read_text(encoding="utf-8")
    elif manifest.get("official_evaluator"):
        official_txt = manifest["official_evaluator"].get("stdout_head") or manifest["official_evaluator"].get("stdout") or ""
    official = parse_spider_official(official_txt)
    return {"name": run_dir.name, "manifest": manifest, "preds": preds, "official": official}


def main() -> int:
    parser = argparse.ArgumentParser(description="Summarize Phase 3 benchmark runs and paired McNemar stats")
    parser.add_argument("--runs", nargs="+", required=True, help="Run directory names under evaluation/reports/")
    parser.add_argument("--baseline", default="", help="Baseline run name for paired McNemar comparison")
    args = parser.parse_args()

    loaded = [load_run(REPORTS_DIR / r) for r in args.runs]

    print("## 1. Main Metrics Summary\n")
    print(
        "| Run | Config | N | Official EX | Official EM | Built-in EX | Table Recall | Full Recall | Repaired | Avg In Tok | Avg Out Tok | Avg ms | P95 ms | API Err |"
    )
    print("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
    for item in loaded:
        m = item["manifest"]["metrics"]
        off = item["official"]
        off_ex = f"{off['execution']['all']*100:.2f}%" if "execution" in off else "-"
        off_em = f"{off['exact_match']['all']*100:.2f}%" if "exact_match" in off else "-"
        print(
            f"| `{item['name']}` | `{item['manifest']['ablation_key']}` | {item['manifest']['total_questions']} | "
            f"{off_ex} | {off_em} | {m['ex_accuracy']*100:.2f}% | "
            f"{m.get('mean_table_recall', 0)*100:.2f}% | {m.get('full_table_recall_rate', 0)*100:.2f}% | "
            f"{m['repaired_success_count']} | {m['avg_prompt_tokens']:.1f} | {m['avg_completion_tokens']:.1f} | "
            f"{m['avg_latency_ms']:.0f} | {m['p95_latency_ms']:.0f} | {m.get('api_error_count', 0)} |"
        )

    print("\n## 2. Official Difficulty Breakdown (Spider test-suite-sql-eval)\n")
    print("| Run | Metric | Easy | Medium | Hard | Extra | All |")
    print("| --- | --- | ---: | ---: | ---: | ---: | ---: |")
    for item in loaded:
        off = item["official"]
        for metric_key, label in (("execution", "Official EX"), ("exact_match", "Official EM")):
            if metric_key in off:
                d = off[metric_key]
                print(
                    f"| `{item['name']}` | {label} | {d['easy']*100:.2f}% | {d['medium']*100:.2f}% | "
                    f"{d['hard']*100:.2f}% | {d['extra']*100:.2f}% | {d['all']*100:.2f}% |"
                )

    base_name = args.baseline or args.runs[0]
    base_item = next((x for x in loaded if x["name"] == base_name), None)
    if base_item and len(loaded) > 1:
        print(f"\n## 3. Paired McNemar Significance vs `{base_name}` (Built-in EX)\n")
        print("| Target Run | Shared N | ΔEX | Fixed (0->1) | Regressed (1->0) | Net Gain | McNemar chi2 | Exact p-value |")
        print("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        for item in loaded:
            if item["name"] == base_name:
                continue
            shared = sorted(set(base_item["preds"].keys()) & set(item["preds"].keys()))
            n01 = sum(1 for k in shared if (not base_item["preds"][k]["ex_correct"]) and item["preds"][k]["ex_correct"])
            n10 = sum(1 for k in shared if base_item["preds"][k]["ex_correct"] and (not item["preds"][k]["ex_correct"]))
            chi2, p_val = mcnemar_exact_p(n01, n10)
            delta_pp = ((n01 - n10) / max(1, len(shared))) * 100.0
            print(
                f"| `{item['name']}` | {len(shared)} | {delta_pp:+.2f}pp | +{n01} | -{n10} | {n01 - n10:+d} | {chi2:.4f} | {p_val:.6g} |"
            )

    print("\n## 4. Repair Yield & DB-Size Stratification (Spider >=6 Tables vs <=5 Tables)\n")
    large_dbs = {"student_transcripts_tracking", "dog_kennels", "car_1"}
    print("| Run | Repaired Exec | Repaired EX=1 | Large DBs (>=6 tbls, n) EX | Large DBs Avg In Tok | Large DBs Recall | Small DBs (<=5 tbls, n) EX | Small DBs Avg In Tok |")
    print("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
    for item in loaded:
        rows = list(item["preds"].values())
        rep = [r for r in rows if r.get("repaired")]
        rep_ex = sum(1 for r in rep if r.get("ex_correct"))
        lg = [r for r in rows if r.get("db_id") in large_dbs]
        sm = [r for r in rows if r.get("db_id") not in large_dbs]
        lg_ex = (sum(1 for r in lg if r.get("ex_correct")) / len(lg) * 100.0) if lg else 0.0
        lg_tok = (sum(r.get("prompt_tokens", 0) for r in lg) / len(lg)) if lg else 0.0
        lg_rec = (sum(r.get("table_recall", 1.0) for r in lg) / len(lg) * 100.0) if lg else 0.0
        sm_ex = (sum(1 for r in sm if r.get("ex_correct")) / len(sm) * 100.0) if sm else 0.0
        sm_tok = (sum(r.get("prompt_tokens", 0) for r in sm) / len(sm)) if sm else 0.0
        print(
            f"| `{item['name']}` | {len(rep)} | {rep_ex} ({rep_ex/max(1,len(rep))*100:.1f}%) | "
            f"{lg_ex:.2f}% ({len(lg)}) | {lg_tok:.1f} | {lg_rec:.2f}% | {sm_ex:.2f}% ({len(sm)}) | {sm_tok:.1f} |"
        )

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
