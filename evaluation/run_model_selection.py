#!/usr/bin/env python3
"""
Part A (Thesis Section 6.1 Model Selection & Section 6.5 Cross-Model Robustness):
Evaluates 4 open-weight LLMs through the exact same Spring Boot 3 QueryWorkflowEngine:
  1. Qwen/Qwen2.5-7B-Instruct           (reused from full Phase 3 + 60q Chinese baseline)
  2. Qwen/Qwen3-Coder-30B-A3B-Instruct  (Coder MoE 30B/3B active)
  3. Qwen/Qwen2.5-32B-Instruct          (Dense 32B general model)
  4. deepseek-ai/DeepSeek-V3            (Cross-family 671B/37B MoE flagship, Proposal ref [30])

Each new model runs:
  - 1-question live JSON compatibility smoke ping first
  - Spider 200-question frozen 2D-stratified subset: A0 (200q) + A7 (200q) + official test-suite-sql-eval
  - 60-question Chinese business regression: A7 (SQL EX + 8/8 Clarify + 8/8 0-Token Reject)

Outputs: evaluation/reports/llm_model_selection_report.md & .json
"""

from __future__ import annotations

import argparse
import json
import math
import subprocess
import sys
import time
import urllib.request
from pathlib import Path
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
BENCH_DIR = EVAL_DIR / "benchmarks"
REPORTS_DIR = EVAL_DIR / "reports"
STRAT_200 = EVAL_DIR / "datasets" / "spider_dev_stratified_200.json"
STRAT_200_META = EVAL_DIR / "datasets" / "spider_dev_stratified_200.meta.json"
RUN_BENCH = EVAL_DIR / "run_benchmark.py"
RUN_CN = EVAL_DIR / "run_chinese_regression.py"

SPIDER_DB_DIR = BENCH_DIR / "spider" / "database"
SPIDER_TABLES = BENCH_DIR / "spider" / "tables.json"
SPIDER_EVAL = BENCH_DIR / "test-suite-sql-eval" / "evaluation.py"

NEW_MODELS = [
    ("qwen3_coder_30b", "Qwen/Qwen3-Coder-30B-A3B-Instruct", "代码特化 MoE (30B/3B)", "单卡 24GB (INT4/FP8)"),
    ("qwen25_32b", "Qwen/Qwen2.5-32B-Instruct", "通用大参数密集 (32B)", "单卡 24GB(INT4) / 双卡 4090"),
    ("deepseek_v3", "deepseek-ai/DeepSeek-V3", "跨家族旗舰 MoE (671B/37B)", "多机 8×H800 / 云端 API"),
]

CN_7B_REPORT = REPORTS_DIR / "chinese_regression_60_S1_E1_R1_HYBRID_20261204_105717.json"


def http_post(url: str, payload: dict[str, Any], token: str | None = None, timeout: int = 120) -> dict[str, Any]:
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def smoke_ping_models(base_url: str, username: str, password: str) -> None:
    tok = http_post(f"{base_url}/auth/login", {"username": username, "password": password})["data"]["token"]
    for slug, model_id, _, _ in NEW_MODELS:
        resp = http_post(
            f"{base_url}/eval/run-single",
            {
                "databaseCode": "spider_concert_singer",
                "question": "How many singers do we have?",
                "enableSchemaRetrieval": True,
                "enableExampleRetrieval": True,
                "enableRepair": True,
                "maxRepairAttempts": 2,
                "exampleDatasetSplit": "SPIDER_TRAIN",
                "benchmarkMode": True,
                "chatModelOverride": model_id,
            },
            token=tok,
        )["data"]
        obs_model = (resp.get("diagnostics") or {}).get("modelName")
        status = resp.get("finalStatus")
        sql = resp.get("finalSql")
        print(f"[SMOKE] {model_id:38s} -> status={status:10s} model={obs_model} sql={sql}", flush=True)
        if status != "SUCCESS" or obs_model != model_id:
            raise RuntimeError(f"Smoke ping failed for {model_id}: status={status}, obs_model={obs_model}, sql={sql}")


def run_cmd(cmd: list[str]) -> int:
    print(f"\n>>> RUN: {' '.join(cmd)}", flush=True)
    return subprocess.run(cmd, check=False).returncode


def parse_spider_official(run_dir: Path) -> tuple[float | None, float | None]:
    f = run_dir / "official_eval_stdout.txt"
    if not f.is_file():
        return None, None
    ex = em = None
    for ln in f.read_text(encoding="utf-8").splitlines():
        parts = ln.split()
        if len(parts) >= 6 and parts[0] == "execution":
            ex = float(parts[-1])
        elif len(parts) >= 7 and parts[0] == "exact" and parts[1] == "match":
            em = float(parts[-1])
    return ex, em


def mcnemar_p(a0_dir: Path, a7_dir: Path) -> tuple[int, int, float]:
    def load_ex(d: Path) -> list[bool]:
        rows = [json.loads(l) for l in (d / "predictions.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
        rows.sort(key=lambda r: int(r["index"]))
        return [bool(r["ex_correct"]) for r in rows]

    r0 = load_ex(a0_dir)
    r7 = load_ex(a7_dir)
    n01 = sum(1 for x, y in zip(r0, r7) if (not x) and y)
    n10 = sum(1 for x, y in zip(r0, r7) if x and (not y))
    n = n01 + n10
    if n == 0:
        return 0, 0, 1.0
    k = min(n01, n10)
    p = min(1.0, 2.0 * sum(math.comb(n, i) for i in range(0, k + 1)) * (0.5 ** n))
    return n01, n10, p


def run_spider_subset(slug: str, model_id: str, cfg: str, workers: int) -> Path:
    run_name = f"model_sel_{slug}_{cfg}_200"
    base_cmd = [
        sys.executable,
        "-u",
        str(RUN_BENCH),
        "--benchmark",
        "spider",
        "--dataset",
        str(STRAT_200),
        "--db-dir",
        str(SPIDER_DB_DIR),
        "--config",
        cfg,
        "--db-prefix",
        "spider_",
        "--run-name",
        run_name,
        "--resume",
        "--retry-api-errors",
        "--chat-model-override",
        model_id,
        "--official-eval-script",
        str(SPIDER_EVAL),
        "--table-file",
        str(SPIDER_TABLES),
    ]
    rc = run_cmd(base_cmd + ["--workers", str(workers)])
    if rc != 0:
        raise RuntimeError(f"Failed {run_name} rc={rc}")
    run_dir = REPORTS_DIR / run_name
    for retry in range(1, 3):
        m = json.loads((run_dir / "manifest.json").read_text(encoding="utf-8"))
        if int(m.get("metrics", {}).get("api_error_count", 0)) == 0:
            break
        print(f"[RETRY {retry}] {run_name} retrying API errors ...", flush=True)
        time.sleep(2)
        run_cmd(base_cmd + ["--workers", "2"])
    return run_dir


def run_chinese_60(slug: str, model_id: str) -> Path:
    fname = f"model_sel_{slug}_cn60.json"
    out_file = REPORTS_DIR / fname
    if out_file.is_file():
        print(f"[SKIP] Existing Chinese 60 report: {out_file}", flush=True)
        return out_file
    rc = run_cmd(
        [
            sys.executable,
            "-u",
            str(RUN_CN),
            "--chat-model-override",
            model_id,
            "--report-name",
            fname,
        ]
    )
    if rc != 0:
        raise RuntimeError(f"Chinese 60 failed for {model_id} rc={rc}")
    return out_file


def build_final_summary() -> None:
    meta_200 = json.loads(STRAT_200_META.read_text(encoding="utf-8"))
    r7b = meta_200["qwen25_7b_representativeness_check"]
    cn7b = json.loads(CN_7B_REPORT.read_text(encoding="utf-8"))["metrics"]

    all_models = [
        ("qwen25_7b", "Qwen/Qwen2.5-7B-Instruct", "通用轻量 (7B, 主实验锁定)", "单卡 16GB / 消费级 4060Ti", True),
        *[(s, m, desc, dep, False) for s, m, desc, dep in NEW_MODELS],
    ]

    rows_61: list[dict[str, Any]] = []
    for slug, model_id, desc, deploy, is_7b in all_models:
        a0_dir = REPORTS_DIR / f"model_sel_{slug}_A0_200"
        a7_dir = REPORTS_DIR / f"model_sel_{slug}_A7_200"
        ex0, em0 = parse_spider_official(a0_dir)
        ex7, em7 = parse_spider_official(a7_dir)
        n01, n10, pval = mcnemar_p(a0_dir, a7_dir)

        if is_7b:
            a0_m = r7b["spider_A0_full"]
            a7_m = r7b["spider_A7_full"]
            cn_m = cn7b
            a0_bex, a7_bex = a0_m["builtin_ex"], a7_m["builtin_ex"]
            a7_lat = a7_m["avg_latency_ms"]
            a0_tok, a7_tok = a0_m["avg_prompt_tokens"], a7_m["avg_prompt_tokens"]
            a7_rep = a7_m["repaired_count"]
            a7_api_err = 0
        else:
            m0 = json.loads((a0_dir / "manifest.json").read_text(encoding="utf-8"))["metrics"]
            m7 = json.loads((a7_dir / "manifest.json").read_text(encoding="utf-8"))["metrics"]
            cn_m = json.loads((REPORTS_DIR / f"model_sel_{slug}_cn60.json").read_text(encoding="utf-8"))["metrics"]
            a0_bex, a7_bex = m0["ex_accuracy"], m7["ex_accuracy"]
            a7_lat = m7["avg_latency_ms"]
            a0_tok, a7_tok = m0["avg_prompt_tokens"], m7["avg_prompt_tokens"]
            a7_rep = m7["repaired_success_count"]
            a7_api_err = m7.get("api_error_count", 0)

        rows_61.append(
            {
                "model": model_id,
                "role": desc,
                "deploy": deploy,
                "spider_A0_off_ex": ex0,
                "spider_A0_off_em": em0,
                "spider_A7_off_ex": ex7,
                "spider_A7_off_em": em7,
                "delta_off_ex_pp": round((ex7 - ex0) * 100.0, 2) if (ex0 is not None and ex7 is not None) else None,
                "delta_off_em_pp": round((em7 - em0) * 100.0, 2) if (em0 is not None and em7 is not None) else None,
                "spider_A0_builtin_ex": a0_bex,
                "spider_A7_builtin_ex": a7_bex,
                "mcnemar_fixed": n01,
                "mcnemar_regressed": n10,
                "mcnemar_p": round(pval, 6),
                "spider_A7_repaired": a7_rep,
                "spider_A0_avg_in_tok": a0_tok,
                "spider_A7_avg_in_tok": a7_tok,
                "spider_A7_avg_ms": a7_lat,
                "spider_A7_api_err": a7_api_err,
                "cn60_overall_pass": cn_m["overall_pass_rate"],
                "cn60_sql_ex": cn_m["sql_ex_accuracy"],
                "cn60_clarify_hit": cn_m["clarify_hit_rate"],
                "cn60_reject_hit": cn_m["reject_hit_rate"],
                "cn60_avg_ms": cn_m["avg_latency_ms"],
            }
        )

    out_json = REPORTS_DIR / "llm_model_selection_report.json"
    out_json.write_text(json.dumps(rows_61, ensure_ascii=False, indent=2), encoding="utf-8")

    md = [
        "# 6.1 候选生成模型横向选型 & 6.5 跨模型稳健性复核汇总报告（Spider 分层 200 题 + 中文 60 题）",
        "",
        f"- **冻结子集**：`spider_dev_stratified_200.json`（SHA-256 `{meta_200['dataset_sha256'][:16]}...`，20/20 库全覆盖，200/200 独立 SQL，`E=48/M=86/H=34/X=32`）。",
        "- **统一接口**：全部开源候选模型均通过同一 OpenAI 兼容托管服务（SiliconFlow）按精确模型 ID 调用，固定 `temperature=0.0`，共享 100% 同一套 Spring Boot 3 `QueryWorkflowEngine` + `JSqlParser` 引擎。",
        "",
        "## 表 1：6.1 节候选生成模型四维对比选型表（基于完整方案 A7）",
        "",
        "| 候选生成模型 | 类型与规模 | Spider 200 官方 EX | Spider 200 官方 EM | 中文 44 题 EX | 中文澄清命中 (8题) | 安全拦截 (8题) | 均延迟 (Spider/CN) | 私有化部署门槛 |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |",
    ]
    for r in rows_61:
        md.append(
            f"| `{r['model']}` | {r['role']} | {r['spider_A7_off_ex']*100:.2f}% | {r['spider_A7_off_em']*100:.2f}% | "
            f"{r['cn60_sql_ex']*100:.1f}% | {r['cn60_clarify_hit']*100:.1f}% | {r['cn60_reject_hit']*100:.1f}% | "
            f"{r['spider_A7_avg_ms']/1000:.2f}s / {r['cn60_avg_ms']/1000:.2f}s | {r['deploy']} |"
        )

    md.extend(
        [
            "",
            "## 表 2：6.5 节跨模型稳健性抽样复核表（固定 200 题配对对比 `A0` vs `A7`）",
            "",
            "| 底座模型 | A0 官方 EX | A7 官方 EX | ΔEX (官方) | A0 官方 EM | A7 官方 EM | ΔEM (官方) | 修正成功 | 改对/回退 (内置EX) | McNemar p |",
            "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
    )
    for r in rows_61:
        md.append(
            f"| `{r['model']}` | {r['spider_A0_off_ex']*100:.2f}% | {r['spider_A7_off_ex']*100:.2f}% | "
            f"{r['delta_off_ex_pp']:+.2f}pp | {r['spider_A0_off_em']*100:.2f}% | {r['spider_A7_off_em']*100:.2f}% | "
            f"{r['delta_off_em_pp']:+.2f}pp | {r['spider_A7_repaired']} | +{r['mcnemar_fixed']} / -{r['mcnemar_regressed']} | {r['mcnemar_p']:.4g} |"
        )

    out_md = REPORTS_DIR / "llm_model_selection_report.md"
    out_md.write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n" + "\n".join(md), flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="Run 4-LLM model selection & cross-model robustness benchmark")
    parser.add_argument("--base-url", default="http://127.0.0.1:8080/api/v1")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--password", default="demo-password")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--smoke-only", action="store_true")
    parser.add_argument("--summarize-only", action="store_true")
    args = parser.parse_args()

    if args.summarize_only:
        build_final_summary()
        return 0

    # Warm up all 20 Spider DB indices once
    rc = run_cmd(
        [
            sys.executable,
            "-u",
            str(RUN_BENCH),
            "--benchmark",
            "spider",
            "--dataset",
            str(STRAT_200),
            "--db-dir",
            str(SPIDER_DB_DIR),
            "--db-prefix",
            "spider_",
            "--register-only",
        ]
    )
    if rc != 0:
        return rc

    smoke_ping_models(args.base_url.rstrip("/"), args.username, args.password)
    if args.smoke_only:
        return 0

    for slug, model_id, _, _ in NEW_MODELS:
        run_spider_subset(slug, model_id, "A0", args.workers)
        run_spider_subset(slug, model_id, "A7", args.workers)
        run_chinese_60(slug, model_id)

    build_final_summary()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
