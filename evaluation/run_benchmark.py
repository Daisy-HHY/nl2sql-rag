#!/usr/bin/env python3
"""
Spider 1.0 & BIRD Official Benchmark Evaluation Pipeline (P2-06).

Connects Python benchmark datasets & official scoring scripts directly to the
Spring Boot 3 backend (`POST /api/v1/eval/register-sqlite` and `POST /api/v1/eval/run-single`)
so that academic experiments (A0-A7 & RQ1-RQ3 sub-ablations) share 100% identical
retrieval, JSqlParser guard, and repair logic with the production web system.

Supported formats:
- Spider 1.0 (`dev.json`: `[{"db_id", "question", "query", ...}]`, DB at `<db_dir>/<db_id>/<db_id>.sqlite`)
- BIRD (`dev.json`: `[{"question_id", "db_id", "question", "evidence", "SQL", "difficulty"}]`, DB at `<db_dir>/<db_id>/<db_id>.sqlite`)

Outputs per run directory (`evaluation/reports/<run_name>/`):
- `predictions.jsonl`       (checkpoint/resumable per-question log)
- `pred_sql.txt`            (Spider official format: 1 SQL per line)
- `gold_sql.txt`            (Spider official format: `<sql>\\t<db_id>`)
- `predict_dev.json`        (BIRD official format: `{"0": "<sql>\\t----- bird -----\\t<db_id>"}`)
- `manifest.json`           (frozen protocol metadata, SHA-256, EX, EM-lite, VES, R-VES, tokens, latency)
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import re
import sqlite3
import subprocess
import sys
import time
import urllib.error
import urllib.request
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime
from pathlib import Path
import threading
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
DEFAULT_MATRIX = EVAL_DIR / "ablation_matrix.json"
DEFAULT_REPORTS = EVAL_DIR / "reports"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def http_get_json(url: str, token: str | None = None, timeout: int = 60) -> dict[str, Any]:
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        err_body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {exc.code} calling {url}: {err_body}") from exc


def http_post_json(url: str, payload: dict[str, Any], token: str | None = None, timeout: int = 120) -> dict[str, Any]:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        err_body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {exc.code} calling {url}: {err_body}") from exc


def normalize_sql_for_em(sql: str | None) -> str:
    if not sql:
        return ""
    s = sql.strip().rstrip(";")
    s = re.sub(r"\s+LIMIT\s+200\s*$", "", s, flags=re.IGNORECASE)
    s = re.sub(r"\s+", " ", s)
    return s.lower()


def normalize_cell(val: Any) -> Any:
    if val is None:
        return None
    if isinstance(val, bool):
        return int(val)
    if isinstance(val, (int, float)):
        if math.isnan(val) or math.isinf(val):
            return str(val)
        return round(float(val), 4)
    text = str(val).strip()
    try:
        num = float(text)
        if not math.isnan(num) and not math.isinf(num):
            return round(num, 4)
    except ValueError:
        pass
    return text


def exec_sqlite_timed(db_path: Path, sql: str, repeats: int = 1, timeout_sec: float = 10.0) -> tuple[bool, list[tuple[Any, ...]], float, str]:
    uri = f"file:{db_path.resolve().as_posix()}?mode=ro"
    rows: list[tuple[Any, ...]] = []
    durations: list[float] = []
    try:
        conn = sqlite3.connect(uri, uri=True, timeout=5.0)
        try:
            for _ in range(max(1, repeats)):
                deadline = time.perf_counter() + timeout_sec
                conn.set_progress_handler(lambda: 1 if time.perf_counter() > deadline else 0, 10000)
                t0 = time.perf_counter()
                cur = conn.execute(sql)
                raw_rows = cur.fetchall()
                durations.append((time.perf_counter() - t0) * 1000.0)
                rows = [tuple(normalize_cell(c) for c in r) for r in raw_rows]
            durations.sort()
            median_ms = durations[len(durations) // 2]
            return True, rows, max(median_ms, 0.01), ""
        finally:
            conn.set_progress_handler(None, 0)
            conn.close()
    except Exception as exc:
        return False, [], 0.0, str(exc)


def compute_rves_reward(gold_ms: float, pred_ms: float, is_correct: bool) -> tuple[float, float]:
    """
    Returns (ves_score, rves_reward) per BIRD 2024-08 official R-VES specification.
    """
    if not is_correct or pred_ms <= 0:
        return 0.0, 0.0
    ratio = gold_ms / pred_ms
    ves = math.sqrt(ratio)
    if ratio >= 2.0:
        rves = 1.25
    elif ratio >= 1.0:
        rves = 1.0
    elif ratio >= 0.5:
        rves = 0.75
    elif ratio >= 0.25:
        rves = 0.5
    else:
        rves = 0.25
    return ves, rves


def resolve_sqlite_file(db_dir: Path, db_id: str) -> Path:
    candidates = [
        db_dir / db_id / f"{db_id}.sqlite",
        db_dir / f"{db_id}.sqlite",
        db_dir / db_id / f"{db_id}.db",
        db_dir / f"{db_id}.db",
    ]
    for p in candidates:
        if p.is_file():
            return p.resolve()
    raise FileNotFoundError(f"SQLite file for db_id='{db_id}' not found under {db_dir}")


def load_benchmark_items(benchmark: str, dataset_path: Path) -> list[dict[str, Any]]:
    raw = json.loads(dataset_path.read_text(encoding="utf-8"))
    items: list[dict[str, Any]] = []
    for idx, row in enumerate(raw):
        db_id = row["db_id"]
        question = row["question"]
        if benchmark == "bird":
            qid = str(row.get("question_id", idx))
            gold_sql = row.get("SQL") or row.get("query") or ""
            evidence = row.get("evidence") or ""
            difficulty = row.get("difficulty") or "unknown"
        else:
            qid = str(row.get("question_id", f"spider_{idx:04d}"))
            gold_sql = row.get("query") or row.get("SQL") or ""
            evidence = row.get("evidence") or ""
            difficulty = row.get("difficulty") or "unknown"
        items.append(
            {
                "index": idx,
                "question_id": qid,
                "db_id": db_id,
                "question": question,
                "gold_sql": gold_sql.strip(),
                "evidence": evidence.strip(),
                "difficulty": difficulty,
            }
        )
    return items


def load_resume_map(jsonl_path: Path) -> dict[int, dict[str, Any]]:
    done: dict[int, dict[str, Any]] = {}
    if not jsonl_path.is_file():
        return done
    for line in jsonl_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        rec = json.loads(line)
        done[int(rec["index"])] = rec
    return done


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    s = sorted(values)
    k = (len(s) - 1) * p
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return float(s[int(k)])
    return float(s[f] * (c - k) + s[c] * (k - f))


def main() -> int:
    parser = argparse.ArgumentParser(description="Spider 1.0 / BIRD Python evaluation bridge to Spring Boot 3 backend")
    parser.add_argument("--benchmark", required=True, choices=["spider", "bird"])
    parser.add_argument("--dataset", required=True, type=Path, help="Path to Spider/BIRD dev.json")
    parser.add_argument("--db-dir", required=True, type=Path, help="Directory containing <db_id>/<db_id>.sqlite")
    parser.add_argument("--config", default="A7", help="Ablation key in ablation_matrix.json (A0..A7, A7_NO_FK, ...)")
    parser.add_argument("--matrix", type=Path, default=DEFAULT_MATRIX)
    parser.add_argument("--use-evidence", type=int, default=1, choices=[0, 1], help="BIRD only: pass external evidence")
    parser.add_argument("--base-url", default="http://127.0.0.1:8080/api/v1")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--password", default="demo-password")
    parser.add_argument("--register-dbs", action="store_true", help="Auto-register SQLite DBs via /eval/register-sqlite")
    parser.add_argument("--register-only", action="store_true", help="Register SQLite DBs and exit without running queries")
    parser.add_argument("--workers", type=int, default=1, help="Concurrent evaluation worker threads (1..8)")
    parser.add_argument("--db-prefix", default="", help="Optional prefix for registered dbCode (e.g. spider_)")
    parser.add_argument("--limit", type=int, default=0, help="Evaluate only first N examples (0 = all)")
    parser.add_argument("--run-name", default="", help="Output directory name under evaluation/reports/")
    parser.add_argument("--resume", action="store_true", help="Resume from existing predictions.jsonl in run dir")
    parser.add_argument("--retry-api-errors", action="store_true", help="When resuming, re-run records that failed with API_ERROR/HTTP_ERROR")
    parser.add_argument("--example-split", default="", help="Dataset split for few-shot examples (defaults to SPIDER_TRAIN or BIRD_TRAIN)")
    parser.add_argument("--chat-model-override", default="", help="Optional per-run LLM model override passed to /eval/run-single")
    parser.add_argument("--ves-repeats", type=int, default=3, help="Timing repeats for BIRD VES/R-VES")
    parser.add_argument(
        "--official-eval-script",
        type=Path,
        default=None,
        help="Optional path to official test-suite-sql-eval/evaluation.py (Spider) or BIRD evaluation.py",
    )
    parser.add_argument("--table-file", type=Path, default=None, help="Optional Spider tables.json for official eval")
    args = parser.parse_args()

    example_split = args.example_split.strip() or ("SPIDER_TRAIN" if args.benchmark == "spider" else "BIRD_TRAIN")

    matrix = json.loads(args.matrix.read_text(encoding="utf-8"))["configs"]
    if args.config not in matrix:
        print(f"Unknown config '{args.config}'. Available: {', '.join(matrix.keys())}", file=sys.stderr)
        return 2
    cfg = matrix[args.config]

    items = load_benchmark_items(args.benchmark, args.dataset)
    if args.limit > 0:
        items = items[: args.limit]

    ts = datetime.now().strftime("%Y%m%d_%H%M%S")
    run_name = args.run_name or f"{args.benchmark}_{args.config}_{ts}"
    out_dir = DEFAULT_REPORTS / run_name
    out_dir.mkdir(parents=True, exist_ok=True)
    jsonl_path = out_dir / "predictions.jsonl"

    login_resp = http_post_json(
        f"{args.base_url.rstrip('/')}/auth/login",
        {"username": args.username, "password": args.password},
    )
    token = login_resp["data"]["token"]

    backend_eval_config: dict[str, Any] = {}
    try:
        backend_eval_config = http_get_json(f"{args.base_url.rstrip('/')}/eval/config", token=token).get("data", {})
    except Exception:
        backend_eval_config = {}

    # Register unique SQLite databases with backend if requested
    unique_db_ids = sorted({it["db_id"] for it in items})
    db_path_map: dict[str, Path] = {}
    db_tables_map: dict[str, set[str]] = {}
    for db_id in unique_db_ids:
        db_path = resolve_sqlite_file(args.db_dir, db_id)
        db_path_map[db_id] = db_path
        conn_meta = sqlite3.connect(f"file:{db_path.resolve().as_posix()}?mode=ro", uri=True, timeout=5.0)
        try:
            tbls = {
                r[0].lower()
                for r in conn_meta.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").fetchall()
            }
            db_tables_map[db_id] = tbls
        finally:
            conn_meta.close()
        if args.register_dbs or args.register_only:
            db_code = f"{args.db_prefix}{db_id}"
            reg_resp = http_post_json(
                f"{args.base_url.rstrip('/')}/eval/register-sqlite",
                {
                    "dbCode": db_code,
                    "dbName": f"[{args.benchmark.upper()}] {db_id}",
                    "sqlitePath": str(db_path),
                    "description": f"Registered read-only benchmark DB ({args.benchmark})",
                    "rebuildIndex": True,
                },
                token=token,
                timeout=300,
            )
            reg_data = reg_resp["data"]
            print(
                f"[REGISTER] db_code={db_code} -> id={reg_data['databaseId']} "
                f"tables={reg_data['syncedTables']} snap={reg_data.get('activeSnapshot')}",
                flush=True,
            )
    if args.register_only:
        print(f"[REGISTER] Completed registering {len(unique_db_ids)} benchmark databases.", flush=True)
        return 0

    def extract_gold_tables(gold_sql: str, known_tables: set[str]) -> list[str]:
        tokens = set(re.findall(r"[A-Za-z_][A-Za-z0-9_]*", gold_sql.lower()))
        found = sorted(t for t in known_tables if t in tokens)
        return found

    existing = load_resume_map(jsonl_path) if args.resume else {}
    if args.resume and args.retry_api_errors:
        existing = {
            k: v
            for k, v in existing.items()
            if not (v.get("final_status") == "HTTP_ERROR" or v.get("api_error", False))
        }
    records: list[dict[str, Any]] = []
    pending_items: list[dict[str, Any]] = []
    for item in items:
        if item["index"] in existing:
            records.append(existing[item["index"]])
        else:
            pending_items.append(item)

    start_all = time.perf_counter()
    workers = max(1, min(8, args.workers))
    write_lock = threading.Lock()
    done_counter = [len(records)]
    total_target = len(items)

    def eval_one(item: dict[str, Any]) -> dict[str, Any]:
        idx = item["index"]
        db_code = f"{args.db_prefix}{item['db_id']}"
        payload = {
            "databaseCode": db_code,
            "question": item["question"],
            "evidence": item["evidence"] if (args.benchmark == "bird" and args.use_evidence == 1) else None,
            "enableSchemaRetrieval": cfg["enableSchemaRetrieval"],
            "enableExampleRetrieval": cfg["enableExampleRetrieval"],
            "enableRepair": cfg["enableRepair"],
            "maxRepairAttempts": cfg["maxRepairAttempts"],
            "schemaRetrievalMode": cfg["schemaRetrievalMode"],
            "enableFkCompletion": cfg["enableFkCompletion"],
            "exampleSelectionMode": cfg["exampleSelectionMode"],
            "topKExamples": cfg["topKExamples"],
            "excludeQuestionId": item["question_id"],
            "exampleDatasetSplit": example_split,
            "benchmarkMode": True,
            "chatModelOverride": args.chat_model_override.strip() or None,
        }
        t0 = time.perf_counter()
        try:
            resp = http_post_json(f"{args.base_url.rstrip('/')}/eval/run-single", payload, token=token, timeout=180)
            data = resp["data"]
        except Exception as exc:
            data = {
                "finalStatus": "HTTP_ERROR",
                "finalSql": None,
                "repaired": False,
                "attemptCount": 0,
                "statusMessage": str(exc),
                "diagnostics": {"modelName": "error", "promptTokens": 0, "completionTokens": 0, "totalLatencyMs": 0, "attempts": []},
            }
        wall_ms = round((time.perf_counter() - t0) * 1000.0, 1)

        final_status = data.get("finalStatus", "UNKNOWN")
        pred_sql = data.get("finalSql")
        diag = data.get("diagnostics") or {}
        attempts_list = diag.get("attempts") or []
        is_api_error = final_status == "HTTP_ERROR" or any(
            (a.get("errorCategory") == "API_ERROR") for a in attempts_list
        )
        ret_ev = data.get("retrievedEvidence") or {}
        ret_tables = [t.get("tableName") for t in (ret_ev.get("tables") or []) if t.get("tableName")]
        ret_tables_lower = {t.lower() for t in ret_tables}
        gold_tables = extract_gold_tables(item["gold_sql"], db_tables_map[item["db_id"]])
        table_recall = (
            round(sum(1 for t in gold_tables if t in ret_tables_lower) / len(gold_tables), 4)
            if gold_tables
            else 1.0
        )
        full_table_recall = all(t in ret_tables_lower for t in gold_tables)
        ret_examples_splits = [e.get("split") for e in (ret_ev.get("examples") or [])]
        db_path = db_path_map[item["db_id"]]

        # Built-in read-only Execution Accuracy (EX) & BIRD VES / R-VES
        g_ok, g_rows, g_ms, g_err = exec_sqlite_timed(
            db_path, item["gold_sql"], repeats=args.ves_repeats if args.benchmark == "bird" else 1
        )
        p_ok, p_rows, p_ms, p_err = (False, [], 0.0, "no_sql")
        if pred_sql:
            p_ok, p_rows, p_ms, p_err = exec_sqlite_timed(
                db_path, pred_sql, repeats=args.ves_repeats if args.benchmark == "bird" else 1
            )

        ex_correct = bool(g_ok and p_ok and Counter(g_rows) == Counter(p_rows))
        em_lite = bool(pred_sql and normalize_sql_for_em(pred_sql) == normalize_sql_for_em(item["gold_sql"]))
        ves_score, rves_score = compute_rves_reward(g_ms, p_ms, ex_correct)

        return {
            "index": idx,
            "question_id": item["question_id"],
            "db_id": item["db_id"],
            "difficulty": item["difficulty"],
            "question": item["question"],
            "evidence": item["evidence"] if args.use_evidence == 1 else "",
            "gold_sql": item["gold_sql"],
            "pred_sql": pred_sql,
            "final_status": final_status,
            "api_error": is_api_error,
            "repaired": bool(data.get("repaired", False)),
            "attempt_count": int(data.get("attemptCount") or 0),
            "gold_tables": gold_tables,
            "retrieved_tables": ret_tables,
            "table_recall": table_recall,
            "full_table_recall": full_table_recall,
            "retrieved_example_splits": ret_examples_splits,
            "ex_correct": ex_correct,
            "em_lite": em_lite,
            "ves_score": round(ves_score, 4),
            "rves_score": round(rves_score, 4),
            "gold_exec_ms": round(g_ms, 3),
            "pred_exec_ms": round(p_ms, 3),
            "model_name": str(diag.get("modelName") or "unknown"),
            "prompt_tokens": int(diag.get("promptTokens") or 0),
            "completion_tokens": int(diag.get("completionTokens") or 0),
            "latency_ms": float(diag.get("totalLatencyMs") or wall_ms),
            "error_note": p_err if not p_ok else ("" if ex_correct else f"row_mismatch(g={len(g_rows)},p={len(p_rows)})"),
        }

    # Rewrite clean existing checkpoint when retrying API errors so no duplicate indices remain
    open_mode = "w" if (not args.resume or args.retry_api_errors) else "a"
    with jsonl_path.open(open_mode, encoding="utf-8") as jf:
        if args.resume and args.retry_api_errors:
            for k in sorted(existing.keys()):
                jf.write(json.dumps(existing[k], ensure_ascii=False) + "\n")
            jf.flush()

        def record_done(rec: dict[str, Any]) -> None:
            with write_lock:
                jf.write(json.dumps(rec, ensure_ascii=False) + "\n")
                jf.flush()
                records.append(rec)
                done_counter[0] += 1
                pos = done_counter[0]
                if pos <= 20 or pos % 25 == 0 or pos == total_target or rec["api_error"]:
                    print(
                        f"[{pos:04d}/{total_target:04d}] {rec['db_id']:24s} | status={rec['final_status']:18s} | "
                        f"EX={int(rec['ex_correct'])} | rec={rec['table_recall']:.2f} | att={rec['attempt_count']} | {rec['latency_ms']:6.0f}ms",
                        flush=True,
                    )

        if workers == 1:
            for item in pending_items:
                record_done(eval_one(item))
        else:
            with ThreadPoolExecutor(max_workers=workers) as pool:
                futs = [pool.submit(eval_one, item) for item in pending_items]
                for fut in as_completed(futs):
                    record_done(fut.result())

    records.sort(key=lambda r: r["index"])

    # Export official Spider & BIRD prediction artifacts
    spider_pred_path = out_dir / "pred_sql.txt"
    spider_gold_path = out_dir / "gold_sql.txt"
    bird_pred_path = out_dir / "predict_dev.json"

    spider_pred_lines = []
    spider_gold_lines = []
    bird_pred_obj: dict[str, str] = {}
    for rec in records:
        one_line_pred = " ".join((rec["pred_sql"] or "SELECT 1").split())
        one_line_gold = " ".join(rec["gold_sql"].split())
        spider_pred_lines.append(one_line_pred)
        spider_gold_lines.append(f"{one_line_gold}\t{rec['db_id']}")
        bird_pred_obj[str(rec["index"])] = f"{one_line_pred}\t----- bird -----\t{rec['db_id']}"

    spider_pred_path.write_text("\n".join(spider_pred_lines) + "\n", encoding="utf-8")
    spider_gold_path.write_text("\n".join(spider_gold_lines) + "\n", encoding="utf-8")
    bird_pred_path.write_text(json.dumps(bird_pred_obj, ensure_ascii=False, indent=2), encoding="utf-8")

    # Optional official evaluator invocation
    official_eval_output = None
    if args.official_eval_script and args.official_eval_script.is_file():
        if args.benchmark == "spider":
            cmd = [
                sys.executable,
                str(args.official_eval_script),
                "--gold",
                str(spider_gold_path),
                "--pred",
                str(spider_pred_path),
                "--db",
                str(args.db_dir),
                "--etype",
                "all",
            ]
            if args.table_file:
                cmd.extend(["--table", str(args.table_file)])
        else:
            cmd = [
                sys.executable,
                str(args.official_eval_script),
                "--predicted_sql_path",
                str(bird_pred_path),
                "--ground_truth_path",
                str(args.dataset),
                "--db_root_path",
                str(args.db_dir),
            ]
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
        official_stdout_path = out_dir / "official_eval_stdout.txt"
        official_stdout_path.write_text(proc.stdout or "", encoding="utf-8")
        headline_lines = [
            ln
            for ln in (proc.stdout or "").splitlines()
            if any(k in ln.lower() for k in ("count", "execution", "exact", "easy", "medium", "hard", "extra", "overall"))
        ][:20]
        official_eval_output = {
            "command": cmd,
            "returncode": proc.returncode,
            "stdout_file": str(official_stdout_path),
            "headline": headline_lines,
            "stdout_head": (proc.stdout or "")[:2500],
            "stderr": (proc.stderr or "")[-1500:],
        }

    total_n = max(1, len(records))
    ex_cnt = sum(1 for r in records if r["ex_correct"])
    em_cnt = sum(1 for r in records if r["em_lite"])
    repaired_cnt = sum(1 for r in records if r["final_status"] == "SUCCESS" and r["repaired"])
    null_pred_cnt = sum(1 for r in records if not r["pred_sql"])
    clarify_cnt = sum(1 for r in records if r["final_status"] == "NEED_CLARIFICATION")
    reject_cnt = sum(1 for r in records if r["final_status"] == "REJECTED")
    api_err_cnt = sum(1 for r in records if r.get("api_error", False) or r["final_status"] == "HTTP_ERROR")
    table_recalls = [float(r.get("table_recall", 1.0)) for r in records]
    full_recall_cnt = sum(1 for r in records if r.get("full_table_recall", True))
    latencies = [r["latency_ms"] for r in records]
    ptoks = [r["prompt_tokens"] for r in records]
    ctoks = [r["completion_tokens"] for r in records]
    models = dict(Counter(r["model_name"] for r in records))

    manifest = {
        "run_name": run_name,
        "timestamp": datetime.now().isoformat(timespec="seconds"),
        "benchmark": args.benchmark,
        "dataset_path": str(args.dataset.resolve()),
        "dataset_sha256": sha256_file(args.dataset),
        "db_dir": str(args.db_dir.resolve()),
        "example_dataset_split": example_split,
        "ablation_key": args.config,
        "ablation_config": cfg,
        "backend_eval_config": backend_eval_config,
        "use_evidence": bool(args.use_evidence) if args.benchmark == "bird" else False,
        "models_observed": models,
        "total_questions": len(records),
        "elapsed_seconds": round(time.perf_counter() - start_all, 2),
        "metrics": {
            "ex_count": ex_cnt,
            "ex_accuracy": round(ex_cnt / total_n, 4),
            "em_lite_count": em_cnt,
            "em_lite_accuracy": round(em_cnt / total_n, 4),
            "ves_mean": round(sum(r["ves_score"] for r in records) / total_n, 4),
            "rves_mean": round(sum(r["rves_score"] for r in records) / total_n, 4),
            "repaired_success_count": repaired_cnt,
            "null_pred_count": null_pred_cnt,
            "mis_clarify_count": clarify_cnt,
            "mis_reject_count": reject_cnt,
            "api_error_count": api_err_cnt,
            "mean_table_recall": round(sum(table_recalls) / total_n, 4),
            "full_table_recall_rate": round(full_recall_cnt / total_n, 4),
            "avg_latency_ms": round(sum(latencies) / total_n, 1),
            "p95_latency_ms": round(percentile(latencies, 0.95), 1),
            "avg_prompt_tokens": round(sum(ptoks) / total_n, 1),
            "avg_completion_tokens": round(sum(ctoks) / total_n, 1),
            "total_tokens": sum(ptoks) + sum(ctoks),
        },
        "artifacts": {
            "predictions_jsonl": str(jsonl_path),
            "spider_pred_sql": str(spider_pred_path),
            "spider_gold_sql": str(spider_gold_path),
            "bird_predict_dev_json": str(bird_pred_path),
        },
        "official_evaluator": official_eval_output,
    }
    manifest_path = out_dir / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== Benchmark Run Manifest ===")
    print(f"Run Dir : {out_dir}")
    print(f"Config  : {args.config} ({cfg['label']})")
    print(
        f"EX      : {ex_cnt}/{len(records)} ({manifest['metrics']['ex_accuracy']*100:.2f}%) | "
        f"EM-lite: {em_cnt}/{len(records)} | R-VES: {manifest['metrics']['rves_mean']:.4f}"
    )
    print(
        f"Tokens  : avg_in={manifest['metrics']['avg_prompt_tokens']}, "
        f"avg_out={manifest['metrics']['avg_completion_tokens']}, total={manifest['metrics']['total_tokens']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
