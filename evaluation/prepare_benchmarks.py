#!/usr/bin/env python3
"""
Phase 3 (P3-01) Benchmark Preparation, Leakage-Safe Train Example Import & Protocol Freezer.

Handles:
  1. download-spider      : Download Spider 1.0 dev/train/tables + 20 Dev SQLite DBs + BIRD filtered train JSONL.
  2. extract-bird         : Extract BIRD Mini-Dev SQLite JSON/gold/databases from minidev.zip.
  3. import-train-examples: Deterministic, DB-disjoint stratified import of SPIDER_TRAIN & BIRD_TRAIN
                            via POST /api/v1/eval/examples/bulk (double anti-leakage guard).
  4. freeze-protocol      : Emit evaluation/p3_01_frozen_protocol.json with SHA-256 fingerprints,
                            exact LLM/Embedding versions, guard policy, and scorer commits.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
import sqlite3
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime
from pathlib import Path
from typing import Any


EVAL_DIR = Path(__file__).resolve().parent
BENCH_DIR = EVAL_DIR / "benchmarks"
SPIDER_DIR = BENCH_DIR / "spider"
BIRD_DIR = BENCH_DIR / "bird_minidev"

SPIDER_HF_BASE = "https://huggingface.co/datasets/Chinastark/spider_datasets/resolve/main"
BIRD_TRAIN_URL = "https://huggingface.co/datasets/birdsql/bird23-train-filtered/resolve/main/data/train-00000-of-00001.jsonl"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_dir_sqlite(db_dir: Path, db_ids: list[str]) -> dict[str, Any]:
    per_db: dict[str, str] = {}
    combined = hashlib.sha256()
    for db_id in sorted(set(db_ids)):
        candidates = [
            db_dir / db_id / f"{db_id}.sqlite",
            db_dir / f"{db_id}.sqlite",
        ]
        found = next((p for p in candidates if p.is_file()), None)
        if not found:
            raise FileNotFoundError(f"Missing SQLite file for {db_id} under {db_dir}")
        digest = sha256_file(found)
        per_db[db_id] = digest
        combined.update(f"{db_id}:{digest}\n".encode("utf-8"))
    return {"db_count": len(per_db), "combined_sha256": combined.hexdigest(), "per_db_sha256": per_db}


def download_file(url: str, dest: Path, retries: int = 3) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.is_file() and dest.stat().st_size > 0:
        return dest
    tmp = dest.with_suffix(dest.suffix + ".part")
    last_err: Exception | None = None
    for attempt in range(1, retries + 1):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "nl2sql-rag-eval/1.0"})
            with urllib.request.urlopen(req, timeout=90) as resp, tmp.open("wb") as out:
                while True:
                    chunk = resp.read(131072)
                    if not chunk:
                        break
                    out.write(chunk)
            tmp.replace(dest)
            return dest
        except Exception as exc:
            last_err = exc
            if tmp.exists():
                tmp.unlink(missing_ok=True)
            print(f"[WARN] Download attempt {attempt}/{retries} failed for {url}: {exc}", flush=True)
    raise RuntimeError(f"Failed downloading {url}: {last_err}")


def verify_sqlite_readable(sqlite_path: Path) -> int:
    uri = f"file:{sqlite_path.resolve().as_posix()}?mode=ro"
    conn = sqlite3.connect(uri, uri=True, timeout=5.0)
    try:
        cur = conn.execute("SELECT COUNT(*) FROM sqlite_master WHERE type='table'")
        return int(cur.fetchone()[0])
    finally:
        conn.close()


def cmd_download_spider(_args: argparse.Namespace) -> int:
    SPIDER_DIR.mkdir(parents=True, exist_ok=True)
    core_files = ["dev.json", "dev_gold.sql", "tables.json", "train_spider.json"]
    for fname in core_files:
        dest = SPIDER_DIR / fname
        url = f"{SPIDER_HF_BASE}/{fname}"
        print(f"[SPIDER] Downloading {fname} ...", flush=True)
        download_file(url, dest)
        print(f"[SPIDER] OK {fname} ({dest.stat().st_size:,} bytes)", flush=True)

    dev_rows = json.loads((SPIDER_DIR / "dev.json").read_text(encoding="utf-8"))
    dev_dbs = sorted({r["db_id"] for r in dev_rows})
    print(f"[SPIDER] dev.json has {len(dev_rows)} questions across {len(dev_dbs)} unique databases.", flush=True)

    def fetch_db(db_id: str) -> tuple[str, int, int]:
        dest = SPIDER_DIR / "database" / db_id / f"{db_id}.sqlite"
        encoded = urllib.parse.quote(db_id)
        url = f"{SPIDER_HF_BASE}/database/{encoded}/{encoded}.sqlite"
        download_file(url, dest)
        tbl_cnt = verify_sqlite_readable(dest)
        return db_id, dest.stat().st_size, tbl_cnt

    with ThreadPoolExecutor(max_workers=4) as pool:
        futs = [pool.submit(fetch_db, db_id) for db_id in dev_dbs]
        for fut in as_completed(futs):
            db_id, sz, tbl_cnt = fut.result()
            print(f"[SPIDER-DB] OK {db_id:28s} | {sz:9,d} bytes | {tbl_cnt} tables", flush=True)

    # Also fetch BIRD filtered training split JSONL (2.65 MB, strictly train-only)
    bird_train_path = BIRD_DIR / "train_filtered.jsonl"
    print("[BIRD-TRAIN] Downloading bird23-train-filtered JSONL ...", flush=True)
    download_file(BIRD_TRAIN_URL, bird_train_path)
    line_cnt = sum(1 for _ in bird_train_path.open("r", encoding="utf-8"))
    print(f"[BIRD-TRAIN] OK train_filtered.jsonl ({bird_train_path.stat().st_size:,} bytes, {line_cnt} rows)", flush=True)
    return 0


def cmd_extract_bird(_args: argparse.Namespace) -> int:
    zip_path = BENCH_DIR / "minidev.zip"
    if not zip_path.is_file():
        print(f"ERROR: {zip_path} not found.", file=sys.stderr)
        return 2
    BIRD_DIR.mkdir(parents=True, exist_ok=True)
    print(f"[BIRD] Extracting SQLite files from {zip_path} ({zip_path.stat().st_size:,} bytes) ...", flush=True)
    extracted = 0
    with zipfile.ZipFile(zip_path, "r") as zf:
        for info in zf.infolist():
            name = info.filename.replace("\\", "/")
            if info.is_dir():
                continue
            # Extract SQLite mini_dev JSON/gold/databases (skip MySQL/PostgreSQL dump scripts to save disk)
            lower = name.lower()
            if (
                "mini_dev_sqlite" in lower
                or lower.endswith(".sqlite")
                or ("dev_databases/" in lower and lower.endswith(".csv"))
                or lower.endswith("dev_tables.json")
                or lower.endswith("tables.json")
            ):
                target = BIRD_DIR / name
                target.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(info, "r") as src, target.open("wb") as dst:
                    while True:
                        buf = src.read(131072)
                        if not buf:
                            break
                        dst.write(buf)
                extracted += 1
    print(f"[BIRD] Extracted {extracted} SQLite-related files into {BIRD_DIR}", flush=True)
    sqlite_files = sorted(BIRD_DIR.rglob("*.sqlite"))
    json_files = sorted(BIRD_DIR.rglob("*mini_dev_sqlite*.json*"))
    print(f"[BIRD] Found {len(sqlite_files)} .sqlite databases and {len(json_files)} mini_dev_sqlite json files:", flush=True)
    for jf in json_files:
        print(f"  - {jf}", flush=True)
    for sf in sqlite_files:
        tbl_cnt = verify_sqlite_readable(sf)
        print(f"  - DB {sf.stem:28s} | {sf.stat().st_size:11,d} bytes | {tbl_cnt} tables", flush=True)
    return 0


def http_json(method: str, url: str, payload: dict[str, Any] | None = None, token: str | None = None, timeout: int = 300) -> dict[str, Any]:
    headers = {"Accept": "application/json"}
    data = None
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {exc.code} {method} {url}: {body}") from exc


def stratified_sample(rows: list[dict[str, Any]], max_count: int, seed: int) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    by_db: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for r in rows:
        by_db[r["db_id"]].append(r)
    for db_id in by_db:
        rng.shuffle(by_db[db_id])
    db_keys = sorted(by_db.keys())
    selected: list[dict[str, Any]] = []
    round_idx = 0
    while len(selected) < max_count:
        added_any = False
        for db_id in db_keys:
            bucket = by_db[db_id]
            if round_idx < len(bucket):
                selected.append(bucket[round_idx])
                added_any = True
                if len(selected) >= max_count:
                    break
        if not added_any:
            break
        round_idx += 1
    return selected


def infer_sql_difficulty(sql: str) -> str:
    u = sql.upper()
    score = 0
    if " JOIN " in u:
        score += 1
    if " GROUP BY " in u or " HAVING " in u:
        score += 1
    if " INTERSECT " in u or " EXCEPT " in u or " UNION " in u or u.count("SELECT ") >= 2:
        score += 2
    if score >= 3:
        return "HARD"
    if score >= 1:
        return "MEDIUM"
    return "EASY"


def locate_bird_mini_dev_json() -> tuple[Path, Path]:
    jsons = sorted(BIRD_DIR.rglob("mini_dev_sqlite.json"))
    if not jsons:
        raise FileNotFoundError(f"mini_dev_sqlite.json not found under {BIRD_DIR}")
    json_path = jsons[0]
    db_dirs = sorted(BIRD_DIR.rglob("dev_databases"))
    if not db_dirs:
        raise FileNotFoundError(f"dev_databases directory not found under {BIRD_DIR}")
    return json_path, db_dirs[0]


def cmd_import_train_examples(args: argparse.Namespace) -> int:
    base_url = args.base_url.rstrip("/")
    login = http_json("POST", f"{base_url}/auth/login", {"username": args.username, "password": args.password})
    token = login["data"]["token"]

    # 1. SPIDER_TRAIN
    spider_dev = json.loads((SPIDER_DIR / "dev.json").read_text(encoding="utf-8"))
    spider_dev_dbs = {r["db_id"].strip().lower() for r in spider_dev}
    spider_dev_qs = {r["question"].strip().lower() for r in spider_dev}

    spider_train_raw = json.loads((SPIDER_DIR / "train_spider.json").read_text(encoding="utf-8"))
    spider_safe = [
        r
        for r in spider_train_raw
        if r.get("db_id", "").strip().lower() not in spider_dev_dbs
        and r.get("question", "").strip().lower() not in spider_dev_qs
        and r.get("query", "").strip()
    ]
    spider_sample = stratified_sample(spider_safe, args.spider_count, seed=20261204)
    spider_items = [
        {
            "datasetSplit": "SPIDER_TRAIN",
            "sourceDbCode": r["db_id"].strip(),
            "question": r["question"].strip(),
            "sqlText": r["query"].strip(),
            "schemaHint": r["db_id"].strip(),
            "difficulty": infer_sql_difficulty(r["query"]),
            "isApproved": True,
        }
        for r in spider_sample
    ]
    print(
        f"[IMPORT] Uploading {len(spider_items)} DB-disjoint SPIDER_TRAIN examples "
        f"(excluded {len(spider_dev_dbs)} dev DBs) ...",
        flush=True,
    )
    sp_resp = http_json(
        "POST",
        f"{base_url}/eval/examples/bulk",
        {
            "datasetSplit": "SPIDER_TRAIN",
            "replaceSplit": True,
            "forbiddenDbCodes": sorted(spider_dev_dbs),
            "items": spider_items,
        },
        token=token,
    )
    print(f"[IMPORT] SPIDER_TRAIN -> {sp_resp['data']}", flush=True)

    # 2. BIRD_TRAIN
    bird_dev_json, _ = locate_bird_mini_dev_json()
    bird_dev = json.loads(bird_dev_json.read_text(encoding="utf-8"))
    bird_dev_dbs = {r["db_id"].strip().lower() for r in bird_dev}
    bird_dev_qs = {r["question"].strip().lower() for r in bird_dev}

    bird_train_path = BIRD_DIR / "train_filtered.jsonl"
    bird_train_raw: list[dict[str, Any]] = []
    for line in bird_train_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        row = json.loads(line)
        sql = (row.get("SQL") or row.get("query") or "").strip()
        q = (row.get("question") or "").strip()
        db_id = (row.get("db_id") or "").strip()
        if not sql or not q or not db_id:
            continue
        if db_id.lower() in bird_dev_dbs or q.lower() in bird_dev_qs:
            continue
        bird_train_raw.append({"db_id": db_id, "question": q, "sql": sql, "evidence": (row.get("evidence") or "").strip()})

    bird_sample = stratified_sample(bird_train_raw, args.bird_count, seed=20261204)
    bird_items = [
        {
            "datasetSplit": "BIRD_TRAIN",
            "sourceDbCode": r["db_id"],
            "question": r["question"],
            "sqlText": r["sql"],
            "schemaHint": r["evidence"][:240] if r["evidence"] else r["db_id"],
            "difficulty": infer_sql_difficulty(r["sql"]),
            "isApproved": True,
        }
        for r in bird_sample
    ]
    print(
        f"[IMPORT] Uploading {len(bird_items)} DB-disjoint BIRD_TRAIN examples "
        f"(excluded {len(bird_dev_dbs)} Mini-Dev DBs) ...",
        flush=True,
    )
    bd_resp = http_json(
        "POST",
        f"{base_url}/eval/examples/bulk",
        {
            "datasetSplit": "BIRD_TRAIN",
            "replaceSplit": True,
            "forbiddenDbCodes": sorted(bird_dev_dbs),
            "items": bird_items,
        },
        token=token,
    )
    print(f"[IMPORT] BIRD_TRAIN -> {bd_resp['data']}", flush=True)
    return 0


def git_head(repo_dir: Path) -> str:
    if not repo_dir.is_dir():
        return "missing"
    proc = subprocess.run(["git", "-C", str(repo_dir), "rev-parse", "HEAD"], capture_output=True, text=True, check=False)
    return proc.stdout.strip() if proc.returncode == 0 else "unknown"


def cmd_freeze_protocol(args: argparse.Namespace) -> int:
    base_url = args.base_url.rstrip("/")
    login = http_json("POST", f"{base_url}/auth/login", {"username": args.username, "password": args.password})
    token = login["data"]["token"]
    backend_cfg = http_json("GET", f"{base_url}/eval/config", token=token)["data"]

    spider_dev_path = SPIDER_DIR / "dev.json"
    spider_gold_path = SPIDER_DIR / "dev_gold.sql"
    spider_tables_path = SPIDER_DIR / "tables.json"
    spider_train_path = SPIDER_DIR / "train_spider.json"
    spider_dev_rows = json.loads(spider_dev_path.read_text(encoding="utf-8"))
    spider_dev_dbs = sorted({r["db_id"] for r in spider_dev_rows})
    spider_train_rows = json.loads(spider_train_path.read_text(encoding="utf-8"))
    spider_train_dbs = sorted({r["db_id"] for r in spider_train_rows})
    spider_overlap_dbs = sorted(set(spider_dev_dbs) & set(spider_train_dbs))

    bird_dev_json, bird_db_dir = locate_bird_mini_dev_json()
    bird_gold_candidates = sorted(BIRD_DIR.rglob("mini_dev_sqlite_gold.sql"))
    bird_dev_rows = json.loads(bird_dev_json.read_text(encoding="utf-8"))
    bird_dev_dbs = sorted({r["db_id"] for r in bird_dev_rows})
    bird_train_path = BIRD_DIR / "train_filtered.jsonl"
    bird_train_dbs = sorted({json.loads(l)["db_id"] for l in bird_train_path.read_text(encoding="utf-8").splitlines() if l.strip()})
    bird_overlap_dbs = sorted(set(bird_dev_dbs) & set(bird_train_dbs))

    matrix_path = EVAL_DIR / "ablation_matrix.json"
    protocol = {
        "protocol_id": "P3-01-FROZEN-20261204",
        "frozen_at": datetime.now().isoformat(timespec="seconds"),
        "project_title": "基于检索增强生成的自然语言数据库查询系统设计与实现",
        "runtime_backend_config": backend_cfg,
        "ablation_matrix": {
            "path": str(matrix_path.relative_to(EVAL_DIR.parent)).replace("\\", "/"),
            "sha256": sha256_file(matrix_path),
            "config_keys": list(json.loads(matrix_path.read_text(encoding="utf-8"))["configs"].keys()),
        },
        "datasets": {
            "spider_1_0": {
                "source": "HuggingFace Chinastark/spider_datasets (canonical Yale Spider 1.0)",
                "dev_questions": len(spider_dev_rows),
                "dev_databases": len(spider_dev_dbs),
                "dev_db_list": spider_dev_dbs,
                "train_questions_total": len(spider_train_rows),
                "train_imported_stratified": args.spider_count,
                "train_dev_db_overlap_count": len(spider_overlap_dbs),
                "files": {
                    "dev_json_sha256": sha256_file(spider_dev_path),
                    "dev_gold_sql_sha256": sha256_file(spider_gold_path),
                    "tables_json_sha256": sha256_file(spider_tables_path),
                    "train_spider_json_sha256": sha256_file(spider_train_path),
                },
                "sqlite_databases": sha256_dir_sqlite(SPIDER_DIR / "database", spider_dev_dbs),
                "official_scorer": {
                    "repo": "https://github.com/taoyds/test-suite-sql-eval",
                    "commit": git_head(BENCH_DIR / "test-suite-sql-eval"),
                    "flags": "--etype all (NO --plug_value; full value prediction evaluated)",
                    "metrics": ["EM (Exact Set Match)", "EX (Execution Accuracy)", "TSA (when test-suite DBs supplied)"],
                },
            },
            "bird_mini_dev_sqlite": {
                "source": "https://bird-bench.oss-cn-beijing.aliyuncs.com/minidev.zip + birdsql/bird23-train-filtered",
                "dev_questions": len(bird_dev_rows),
                "dev_databases": len(bird_dev_dbs),
                "dev_db_list": bird_dev_dbs,
                "evidence_setting": "Fixed use_evidence=1 for main BIRD run (+ optional use_evidence=0 ablation)",
                "train_imported_stratified": args.bird_count,
                "train_dev_db_overlap_count": len(bird_overlap_dbs),
                "files": {
                    "mini_dev_sqlite_json": str(bird_dev_json.relative_to(EVAL_DIR.parent)).replace("\\", "/"),
                    "mini_dev_sqlite_json_sha256": sha256_file(bird_dev_json),
                    "mini_dev_sqlite_gold_sql_sha256": sha256_file(bird_gold_candidates[0]) if bird_gold_candidates else None,
                    "train_filtered_jsonl_sha256": sha256_file(bird_train_path),
                },
                "sqlite_databases": sha256_dir_sqlite(bird_db_dir, bird_dev_dbs),
                "official_scorer": {
                    "repo": "https://github.com/bird-bench/mini_dev",
                    "commit": git_head(BENCH_DIR / "bird_mini_dev_repo"),
                    "scripts": ["evaluation/evaluation_ex.py", "evaluation/evaluation_ves.py"],
                    "metrics": ["EX", "R-VES (BIRD 2024-08 official reward-based efficiency score)", "VES (legacy sqrt ratio)"],
                },
            },
        },
        "anti_leakage_invariants": [
            "SPIDER_TRAIN imported strictly from train_spider.json with 0 database overlap and 0 question overlap against Spider Dev.",
            "BIRD_TRAIN imported strictly from bird23-train-filtered with 0 database overlap and 0 question overlap against BIRD Mini-Dev.",
            "Runtime example retrieval strictly filters kb_fewshot_example by exampleDatasetSplit (SPIDER_TRAIN vs BIRD_TRAIN vs DEMO_CURATED).",
            "Chinese synthetic demo DBs (campus_demo, order_demo) are strictly isolated from Spider/BIRD benchmark scores.",
            "Benchmark mode returns JSqlParser-validated originalSql without artificial preview LIMIT 200 and forbids silent local-mock fallback on API error.",
        ],
    }

    out_path = EVAL_DIR / "p3_01_frozen_protocol.json"
    out_path.write_text(json.dumps(protocol, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[FREEZE] Wrote frozen P3-01 protocol to {out_path}", flush=True)
    print(
        f"[FREEZE] Spider Dev={len(spider_dev_rows)}q/{len(spider_dev_dbs)}db (overlap={len(spider_overlap_dbs)}) | "
        f"BIRD Mini-Dev={len(bird_dev_rows)}q/{len(bird_dev_dbs)}db (overlap={len(bird_overlap_dbs)})",
        flush=True,
    )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Phase 3 (P3-01) benchmark downloader, importer & protocol freezer")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("download-spider")
    sub.add_parser("extract-bird")

    p_imp = sub.add_parser("import-train-examples")
    p_imp.add_argument("--base-url", default="http://127.0.0.1:8080/api/v1")
    p_imp.add_argument("--username", default="admin")
    p_imp.add_argument("--password", default="demo-password")
    p_imp.add_argument("--spider-count", type=int, default=400)
    p_imp.add_argument("--bird-count", type=int, default=400)

    p_frz = sub.add_parser("freeze-protocol")
    p_frz.add_argument("--base-url", default="http://127.0.0.1:8080/api/v1")
    p_frz.add_argument("--username", default="admin")
    p_frz.add_argument("--password", default="demo-password")
    p_frz.add_argument("--spider-count", type=int, default=400)
    p_frz.add_argument("--bird-count", type=int, default=400)

    args = parser.parse_args()
    if args.cmd == "download-spider":
        return cmd_download_spider(args)
    if args.cmd == "extract-bird":
        return cmd_extract_bird(args)
    if args.cmd == "import-train-examples":
        return cmd_import_train_examples(args)
    if args.cmd == "freeze-protocol":
        return cmd_freeze_protocol(args)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
