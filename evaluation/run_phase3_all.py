#!/usr/bin/env python3
"""
Phase 3 Autonomous Batch Orchestrator (P3-02 Spider A1-A6 + 5 Sub-Ablations, P3-03 BIRD Mini-Dev).

Runs each benchmark config sequentially with:
  - Concurrent worker pool (--workers N, default 5)
  - Checkpointed resumability (--resume --retry-api-errors)
  - Automatic post-run API error cleanup passes (up to 2 low-concurrency retry passes if api_error_count > 0)
  - Official Spider test-suite-sql-eval (--etype all, NO --plug_value)
  - Official BIRD Mini-Dev evaluation_ex.py + evaluation_ves.py (EX + R-VES)
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
BENCH_DIR = EVAL_DIR / "benchmarks"
REPORTS_DIR = EVAL_DIR / "reports"
RUN_BENCH = EVAL_DIR / "run_benchmark.py"

SPIDER_DATASET = BENCH_DIR / "spider" / "dev.json"
SPIDER_DB_DIR = BENCH_DIR / "spider" / "database"
SPIDER_TABLES = BENCH_DIR / "spider" / "tables.json"
SPIDER_EVAL = BENCH_DIR / "test-suite-sql-eval" / "evaluation.py"

BIRD_DATASET = BENCH_DIR / "bird_minidev" / "minidev" / "MINIDEV" / "mini_dev_sqlite.json"
BIRD_GOLD = BENCH_DIR / "bird_minidev" / "minidev" / "MINIDEV" / "mini_dev_sqlite_gold.sql"
BIRD_DB_DIR = BENCH_DIR / "bird_minidev" / "minidev" / "MINIDEV" / "dev_databases"
BIRD_EVAL_DIR = BENCH_DIR / "bird_mini_dev_repo" / "evaluation"


def run_cmd(cmd: list[str], cwd: Path | None = None) -> int:
    print(f"\n>>> RUN: {' '.join(cmd)}", flush=True)
    proc = subprocess.run(cmd, cwd=str(cwd) if cwd else None, check=False)
    return proc.returncode


def load_manifest(run_name: str) -> dict[str, Any]:
    p = REPORTS_DIR / run_name / "manifest.json"
    if not p.is_file():
        return {}
    return json.loads(p.read_text(encoding="utf-8"))


def run_spider_config(config_key: str, run_name: str, workers: int) -> None:
    base_cmd = [
        sys.executable,
        "-u",
        str(RUN_BENCH),
        "--benchmark",
        "spider",
        "--dataset",
        str(SPIDER_DATASET),
        "--db-dir",
        str(SPIDER_DB_DIR),
        "--config",
        config_key,
        "--db-prefix",
        "spider_",
        "--run-name",
        run_name,
        "--resume",
        "--retry-api-errors",
        "--official-eval-script",
        str(SPIDER_EVAL),
        "--table-file",
        str(SPIDER_TABLES),
    ]
    t0 = time.perf_counter()
    rc = run_cmd(base_cmd + ["--workers", str(workers)])
    if rc != 0:
        raise RuntimeError(f"Spider run {run_name} failed with exit code {rc}")

    # Clean up any transient API errors with low concurrency
    for retry_pass in range(1, 3):
        m = load_manifest(run_name)
        api_errs = int(m.get("metrics", {}).get("api_error_count", 0))
        if api_errs == 0:
            break
        print(f"[RETRY-PASS {retry_pass}] {run_name} had {api_errs} API errors; retrying with --workers 2 ...", flush=True)
        time.sleep(3)
        rc = run_cmd(base_cmd + ["--workers", "2"])
        if rc != 0:
            raise RuntimeError(f"Spider retry pass for {run_name} failed with exit code {rc}")

    m = load_manifest(run_name)
    metrics = m.get("metrics", {})
    print(
        f"[DONE] {run_name} in {time.perf_counter() - t0:.1f}s | "
        f"built-in EX={metrics.get('ex_accuracy', 0)*100:.2f}% | "
        f"recall={metrics.get('mean_table_recall', 0)*100:.2f}% | "
        f"api_err={metrics.get('api_error_count', -1)}",
        flush=True,
    )


def ensure_bird_jsonl(dest_jsonl: Path) -> Path:
    if dest_jsonl.is_file() and dest_jsonl.stat().st_size > 0:
        return dest_jsonl
    rows = json.loads(BIRD_DATASET.read_text(encoding="utf-8"))
    with dest_jsonl.open("w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    return dest_jsonl


def run_bird_official_scorers(run_name: str) -> None:
    run_dir = REPORTS_DIR / run_name
    pred_json = run_dir / "predict_dev.json"
    diff_jsonl = ensure_bird_jsonl(BENCH_DIR / "bird_minidev" / "mini_dev_sqlite.jsonl")
    ex_log = run_dir / "bird_official_ex.txt"
    ves_log = run_dir / "bird_official_rves.txt"

    for script_name, log_path in (("evaluation_ex.py", ex_log), ("evaluation_ves.py", ves_log)):
        script = BIRD_EVAL_DIR / script_name
        if not script.is_file():
            continue
        cmd = [
            sys.executable,
            "-u",
            str(script),
            "--db_root_path",
            str(BIRD_DB_DIR) + "/",
            "--predicted_sql_path",
            str(pred_json),
            "--ground_truth_path",
            str(BIRD_GOLD),
            "--num_cpus",
            "4",
            "--output_log_path",
            str(log_path),
            "--diff_json_path",
            str(diff_jsonl),
            "--meta_time_out",
            "30.0",
            "--sql_dialect",
            "SQLite",
        ]
        if script_name == "evaluation_ves.py":
            cmd.extend(["--iterate_num", "10"])
        proc = subprocess.run(cmd, cwd=str(BIRD_EVAL_DIR), capture_output=True, text=True, check=False)
        out_txt = (proc.stdout or "") + ("\n---STDERR---\n" + proc.stderr if proc.stderr else "")
        (run_dir / f"official_{script_name}.stdout.txt").write_text(out_txt, encoding="utf-8")
        print(f"[BIRD-OFFICIAL] {run_name} {script_name} rc={proc.returncode}", flush=True)
        for line in (proc.stdout or "").splitlines()[-12:]:
            if line.strip():
                print(f"  {line}", flush=True)


def run_bird_config(config_key: str, run_name: str, use_evidence: int, workers: int) -> None:
    base_cmd = [
        sys.executable,
        "-u",
        str(RUN_BENCH),
        "--benchmark",
        "bird",
        "--dataset",
        str(BIRD_DATASET),
        "--db-dir",
        str(BIRD_DB_DIR),
        "--config",
        config_key,
        "--use-evidence",
        str(use_evidence),
        "--db-prefix",
        "bird_",
        "--run-name",
        run_name,
        "--resume",
        "--retry-api-errors",
    ]
    t0 = time.perf_counter()
    rc = run_cmd(base_cmd + ["--workers", str(workers)])
    if rc != 0:
        raise RuntimeError(f"BIRD run {run_name} failed with exit code {rc}")

    for retry_pass in range(1, 3):
        m = load_manifest(run_name)
        api_errs = int(m.get("metrics", {}).get("api_error_count", 0))
        if api_errs == 0:
            break
        print(f"[RETRY-PASS {retry_pass}] {run_name} had {api_errs} API errors; retrying with --workers 2 ...", flush=True)
        time.sleep(3)
        rc = run_cmd(base_cmd + ["--workers", "2"])
        if rc != 0:
            raise RuntimeError(f"BIRD retry pass for {run_name} failed with exit code {rc}")

    run_bird_official_scorers(run_name)
    m = load_manifest(run_name)
    metrics = m.get("metrics", {})
    print(
        f"[DONE] {run_name} in {time.perf_counter() - t0:.1f}s | "
        f"EX={metrics.get('ex_accuracy', 0)*100:.2f}% | "
        f"R-VES={metrics.get('rves_mean', 0):.4f} | "
        f"api_err={metrics.get('api_error_count', -1)}",
        flush=True,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Autonomous Phase 3 full benchmark runner")
    parser.add_argument(
        "--stage",
        choices=["spider-main", "spider-sub", "bird", "all"],
        default="all",
        help="Which Phase 3 stage to execute",
    )
    parser.add_argument("--workers", type=int, default=5)
    parser.add_argument("--register-bird", action="store_true", help="Register all 11 BIRD SQLite DBs before BIRD runs")
    args = parser.parse_args()

    if args.stage in ("spider-main", "all"):
        for cfg in ("A1", "A2", "A3", "A4", "A5", "A6"):
            run_spider_config(cfg, f"spider_{cfg}_full", args.workers)

    if args.stage in ("spider-sub", "all"):
        for cfg in ("A7_NO_FK", "A7_BM25_ONLY", "A7_VECTOR_ONLY", "A7_RANDOM_EX", "A7_REPAIR_1"):
            run_spider_config(cfg, f"spider_{cfg}_full", args.workers)

    if args.stage in ("bird", "all"):
        if args.register_bird or args.stage in ("bird", "all"):
            rc = run_cmd([
                sys.executable,
                "-u",
                str(RUN_BENCH),
                "--benchmark",
                "bird",
                "--dataset",
                str(BIRD_DATASET),
                "--db-dir",
                str(BIRD_DB_DIR),
                "--db-prefix",
                "bird_",
                "--register-only",
            ])
            if rc != 0:
                raise RuntimeError(f"Registering BIRD DBs failed with rc={rc}")
        run_bird_config("A0", "bird_A0_ev1_full", 1, args.workers)
        run_bird_config("A7", "bird_A7_ev1_full", 1, args.workers)
        run_bird_config("A7", "bird_A7_ev0_full", 0, args.workers)

    print("\n=== ALL REQUESTED PHASE 3 STAGES COMPLETED ===", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
