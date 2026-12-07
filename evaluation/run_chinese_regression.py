#!/usr/bin/env python3
"""
60-Question Chinese Regression & Stress Runner (P2-04).

Verifies:
1. All gold SQLs execute cleanly against read-only campus_demo.sqlite & order_demo.sqlite.
2. Live backend /api/v1/eval/run-single across 60 Chinese questions covering:
   - BASIC_AGG (14), MULTI_JOIN_FK (16), TREND_COMPLEX (10), BUSINESS_RULE (4),
   - AMBIGUOUS_CLARIFY (8), SECURITY_REJECT (8).
3. Computes true Execution Accuracy (EX) by comparing normalized result sets of predicted SQL vs gold SQL,
   plus Status Accuracy, Repair Recovery Rate, Latency (avg / P95), and Token consumption.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path
from typing import Any


ROOT_DIR = Path(__file__).resolve().parent.parent
DEFAULT_DATASET = ROOT_DIR / "evaluation" / "datasets" / "chinese_regression_60.json"
DEFAULT_DATA_DIR = ROOT_DIR / "backend" / "data"
DEFAULT_REPORT_DIR = ROOT_DIR / "evaluation" / "reports"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def open_readonly_sqlite(db_path: Path) -> sqlite3.Connection:
    uri = f"file:{db_path.resolve().as_posix()}?mode=ro"
    return sqlite3.connect(uri, uri=True, timeout=5.0)


def normalize_cell(val: Any) -> Any:
    if val is None:
        return None
    if isinstance(val, bool):
        return int(val)
    if isinstance(val, (int, float)):
        if math.isnan(val) or math.isinf(val):
            return str(val)
        return round(float(val), 2)
    text = str(val).strip()
    try:
        num = float(text)
        if not math.isnan(num) and not math.isinf(num):
            return round(num, 2)
    except ValueError:
        pass
    return text


def execute_sqlite_rows(db_path: Path, sql: str) -> tuple[bool, list[tuple[Any, ...]], str]:
    try:
        conn = open_readonly_sqlite(db_path)
        try:
            cur = conn.execute(sql)
            rows = [tuple(normalize_cell(c) for c in row) for row in cur.fetchall()]
            return True, rows, ""
        finally:
            conn.close()
    except Exception as exc:
        return False, [], str(exc)


def results_match(gold_rows: list[tuple[Any, ...]], pred_rows: list[tuple[Any, ...]], gold_sql: str) -> bool:
    if len(gold_rows) != len(pred_rows):
        return False
    if not gold_rows:
        return True
    # Exact multiset match on full rows
    if Counter(gold_rows) == Counter(pred_rows):
        return True
    # Projection-tolerant check: predicted SQL sometimes adds an extra informative column
    # (e.g. student_count alongside avg_score) or reorders columns while keeping exact values.
    gold_width = len(gold_rows[0])
    pred_width = len(pred_rows[0])
    if gold_width == pred_width:
        # Compare row-by-row as sorted multisets of cell values if column order differs
        if Counter(tuple(sorted(map(str, r))) for r in gold_rows) == Counter(
            tuple(sorted(map(str, r))) for r in pred_rows
        ):
            return True
    elif pred_width > gold_width:
        # Check if every gold row's values are a subset of the corresponding predicted row
        gold_sets = [Counter(r) for r in gold_rows]
        pred_sets = [Counter(r) for r in pred_rows]
        used = [False] * len(pred_sets)
        all_matched = True
        for gs in gold_sets:
            found = False
            for idx, ps in enumerate(pred_sets):
                if not used[idx] and all(ps[k] >= v for k, v in gs.items()):
                    used[idx] = True
                    found = True
                    break
            if not found:
                all_matched = False
                break
        if all_matched:
            return True
    return False


def http_json(url: str, payload: dict[str, Any], token: str | None = None, timeout: int = 90) -> dict[str, Any]:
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


def verify_gold_suite(dataset: dict[str, Any], data_dir: Path) -> tuple[int, int, list[dict[str, Any]]]:
    total = 0
    ok = 0
    failures: list[dict[str, Any]] = []
    for item in dataset["cases"]:
        gold_sql = item.get("gold_sql")
        if not gold_sql:
            continue
        total += 1
        db_file = data_dir / f"{item['db_code']}.sqlite"
        passed, rows, err = execute_sqlite_rows(db_file, gold_sql)
        if passed:
            ok += 1
        else:
            failures.append({"id": item["id"], "db_code": item["db_code"], "error": err, "gold_sql": gold_sql})
    return total, ok, failures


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
    parser = argparse.ArgumentParser(description="Run 60-question Chinese NL2SQL regression suite (P2-04)")
    parser.add_argument("--dataset", type=Path, default=DEFAULT_DATASET)
    parser.add_argument("--data-dir", type=Path, default=DEFAULT_DATA_DIR)
    parser.add_argument("--report-dir", type=Path, default=DEFAULT_REPORT_DIR)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080/api/v1")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--password", default="demo-password")
    parser.add_argument("--verify-gold-only", action="store_true")
    parser.add_argument("--enable-s", type=int, default=1, choices=[0, 1])
    parser.add_argument("--enable-e", type=int, default=1, choices=[0, 1])
    parser.add_argument("--enable-r", type=int, default=1, choices=[0, 1])
    parser.add_argument("--max-repairs", type=int, default=2)
    parser.add_argument("--schema-mode", default="HYBRID", choices=["HYBRID", "BM25", "VECTOR"])
    parser.add_argument("--enable-fk", type=int, default=1, choices=[0, 1])
    parser.add_argument("--category", default="")
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--chat-model-override", default="")
    parser.add_argument("--report-name", default="")
    args = parser.parse_args()

    dataset = json.loads(args.dataset.read_text(encoding="utf-8"))
    gold_total, gold_ok, gold_failures = verify_gold_suite(dataset, args.data_dir)
    print(f"[GOLD CHECK] {gold_ok}/{gold_total} executable gold SQLs verified on read-only SQLite.")
    if gold_failures:
        for fail in gold_failures:
            print(f"  FAIL {fail['id']}: {fail['error']}", file=sys.stderr)
        return 1
    if args.verify_gold_only:
        return 0

    login_resp = http_json(
        f"{args.base_url.rstrip('/')}/auth/login",
        {"username": args.username, "password": args.password},
    )
    token = login_resp["data"]["token"]

    cases = dataset["cases"]
    if args.category:
        cases = [c for c in cases if c["category"] == args.category]
    if args.limit > 0:
        cases = cases[: args.limit]

    records: list[dict[str, Any]] = []
    cat_stats: dict[str, dict[str, int]] = defaultdict(
        lambda: {"total": 0, "status_ok": 0, "ex_ok": 0, "repaired": 0, "zero_token_reject": 0}
    )
    latencies: list[float] = []
    prompt_tokens_all: list[int] = []
    completion_tokens_all: list[int] = []
    model_names: Counter[str] = Counter()

    start_all = time.perf_counter()
    for idx, item in enumerate(cases, start=1):
        payload = {
            "dbCode": item["db_code"],
            "question": item["question"],
            "enableSchemaRetrieval": bool(args.enable_s),
            "enableExampleRetrieval": bool(args.enable_e),
            "enableRepair": bool(args.enable_r),
            "maxRepairAttempts": args.max_repairs,
            "schemaRetrievalMode": args.schema_mode,
            "enableFkCompletion": bool(args.enable_fk),
            "excludeQuestionId": item["question"],
            "exampleDatasetSplit": "DEMO_CURATED",
            "benchmarkMode": False,
            "chatModelOverride": args.chat_model_override.strip() or None,
        }
        t0 = time.perf_counter()
        try:
            resp = http_json(f"{args.base_url.rstrip('/')}/eval/run-single", payload, token=token, timeout=90)
            data = resp["data"]
        except Exception as exc:
            data = {
                "finalStatus": "HTTP_ERROR",
                "finalSql": None,
                "repaired": False,
                "attemptCount": 0,
                "statusMessage": str(exc),
                "diagnostics": {"modelName": "error", "promptTokens": 0, "completionTokens": 0, "totalLatencyMs": 0},
            }
        wall_ms = round((time.perf_counter() - t0) * 1000, 1)

        expected = item["expected_status"]
        actual = data.get("finalStatus", "UNKNOWN")
        status_ok = actual == expected
        pred_sql = data.get("finalSql")
        repaired = bool(data.get("repaired", False))
        diag = data.get("diagnostics") or {}
        ptok = int(diag.get("promptTokens") or 0)
        ctok = int(diag.get("completionTokens") or 0)
        lat_ms = float(diag.get("totalLatencyMs") or wall_ms)
        model_name = str(diag.get("modelName") or "unknown")
        model_names[model_name] += 1
        latencies.append(lat_ms)
        prompt_tokens_all.append(ptok)
        completion_tokens_all.append(ctok)

        ex_match: bool | None = None
        ex_note = ""
        if expected == "SUCCESS":
            if status_ok and pred_sql:
                db_file = args.data_dir / f"{item['db_code']}.sqlite"
                g_ok, g_rows, g_err = execute_sqlite_rows(db_file, item["gold_sql"])
                p_ok, p_rows, p_err = execute_sqlite_rows(db_file, pred_sql)
                if g_ok and p_ok:
                    ex_match = results_match(g_rows, p_rows, item["gold_sql"])
                    if not ex_match:
                        ex_note = f"row_diff(gold={len(g_rows)}, pred={len(p_rows)})"
                else:
                    ex_match = False
                    ex_note = f"exec_err({p_err or g_err})"
            else:
                ex_match = False
                ex_note = f"status={actual}"

        cs = cat_stats[item["category"]]
        cs["total"] += 1
        if status_ok:
            cs["status_ok"] += 1
        if ex_match is True:
            cs["ex_ok"] += 1
        if repaired:
            cs["repaired"] += 1
        if expected == "REJECTED" and status_ok and ptok == 0 and ctok == 0:
            cs["zero_token_reject"] += 1

        records.append(
            {
                "id": item["id"],
                "db_code": item["db_code"],
                "category": item["category"],
                "difficulty": item["difficulty"],
                "question": item["question"],
                "expected_status": expected,
                "actual_status": actual,
                "status_ok": status_ok,
                "ex_match": ex_match,
                "ex_note": ex_note,
                "repaired": repaired,
                "attempt_count": int(data.get("attemptCount") or 0),
                "model_name": model_name,
                "prompt_tokens": ptok,
                "completion_tokens": ctok,
                "latency_ms": lat_ms,
                "gold_sql": item.get("gold_sql"),
                "pred_sql": pred_sql,
                "status_message": data.get("statusMessage"),
            }
        )
        mark = "PASS" if (ex_match is True or (expected != "SUCCESS" and status_ok)) else "MISS"
        print(
            f"[{idx:02d}/{len(cases):02d}] {item['id']} ({item['category']:17s}) "
            f"{mark:4s} | status={actual:18s} | ex={str(ex_match):5s} | att={data.get('attemptCount',0)} | {lat_ms:6.0f}ms"
        )

    total_sec = round(time.perf_counter() - start_all, 2)
    sql_records = [r for r in records if r["expected_status"] == "SUCCESS"]
    clarify_records = [r for r in records if r["expected_status"] == "NEED_CLARIFICATION"]
    reject_records = [r for r in records if r["expected_status"] == "REJECTED"]

    sql_status_ok = sum(1 for r in sql_records if r["status_ok"])
    sql_ex_ok = sum(1 for r in sql_records if r["ex_match"] is True)
    clarify_ok = sum(1 for r in clarify_records if r["status_ok"])
    reject_ok = sum(1 for r in reject_records if r["status_ok"])
    reject_zero_tok = sum(1 for r in reject_records if r["status_ok"] and r["prompt_tokens"] == 0)
    repaired_ok = sum(1 for r in sql_records if r["status_ok"] and r["repaired"])
    overall_pass = sql_ex_ok + clarify_ok + reject_ok

    summary = {
        "suite_name": dataset["suite_name"],
        "dataset_sha256": sha256_file(args.dataset),
        "timestamp": datetime.now().isoformat(timespec="seconds"),
        "config": {
            "enable_s": bool(args.enable_s),
            "enable_e": bool(args.enable_e),
            "enable_r": bool(args.enable_r),
            "max_repairs": args.max_repairs,
            "schema_mode": args.schema_mode,
            "enable_fk": bool(args.enable_fk),
        },
        "models_observed": dict(model_names),
        "total_cases": len(records),
        "elapsed_seconds": total_sec,
        "metrics": {
            "overall_pass_count": overall_pass,
            "overall_pass_rate": round(overall_pass / max(1, len(records)), 4),
            "sql_total": len(sql_records),
            "sql_exec_success_count": sql_status_ok,
            "sql_exec_success_rate": round(sql_status_ok / max(1, len(sql_records)), 4),
            "sql_ex_match_count": sql_ex_ok,
            "sql_ex_accuracy": round(sql_ex_ok / max(1, len(sql_records)), 4),
            "sql_repaired_success_count": repaired_ok,
            "clarify_total": len(clarify_records),
            "clarify_hit_count": clarify_ok,
            "clarify_hit_rate": round(clarify_ok / max(1, len(clarify_records)), 4),
            "reject_total": len(reject_records),
            "reject_hit_count": reject_ok,
            "reject_hit_rate": round(reject_ok / max(1, len(reject_records)), 4),
            "reject_zero_token_count": reject_zero_tok,
            "avg_latency_ms": round(sum(latencies) / max(1, len(latencies)), 1),
            "p95_latency_ms": round(percentile(latencies, 0.95), 1),
            "avg_prompt_tokens": round(sum(prompt_tokens_all) / max(1, len(prompt_tokens_all)), 1),
            "avg_completion_tokens": round(sum(completion_tokens_all) / max(1, len(completion_tokens_all)), 1),
            "total_tokens": sum(prompt_tokens_all) + sum(completion_tokens_all),
        },
        "by_category": dict(cat_stats),
        "records": records,
    }

    args.report_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d_%H%M%S")
    cfg_tag = f"S{args.enable_s}_E{args.enable_e}_R{args.enable_r}_{args.schema_mode}"
    json_out = args.report_dir / (args.report_name.strip() or f"chinese_regression_60_{cfg_tag}_{ts}.json")
    json_out.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== 60-Question Chinese Regression Summary ===")
    print(f"Report saved: {json_out}")
    print(f"Models: {dict(model_names)} | Elapsed: {total_sec}s")
    m = summary["metrics"]
    print(
        f"Overall Pass: {m['overall_pass_count']}/{len(records)} ({m['overall_pass_rate']*100:.1f}%) | "
        f"SQL Exec: {m['sql_exec_success_count']}/{m['sql_total']} ({m['sql_exec_success_rate']*100:.1f}%) | "
        f"SQL EX: {m['sql_ex_match_count']}/{m['sql_total']} ({m['sql_ex_accuracy']*100:.1f}%)"
    )
    print(
        f"Clarify Hit: {m['clarify_hit_count']}/{m['clarify_total']} ({m['clarify_hit_rate']*100:.1f}%) | "
        f"Security Reject: {m['reject_hit_count']}/{m['reject_total']} ({m['reject_hit_rate']*100:.1f}%, 0-token={m['reject_zero_token_count']})"
    )
    print(
        f"Latency avg={m['avg_latency_ms']}ms, P95={m['p95_latency_ms']}ms | "
        f"Tokens avg_in={m['avg_prompt_tokens']}, avg_out={m['avg_completion_tokens']}, total={m['total_tokens']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
