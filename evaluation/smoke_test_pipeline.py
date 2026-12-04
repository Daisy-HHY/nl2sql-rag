#!/usr/bin/env python3
"""
End-to-end self-verification fixture for the P2-06 Spider & BIRD evaluation pipeline.
Builds a tiny synthetic SQLite database in Spider/BIRD directory layout (`concert_smoke`),
registers it via POST /api/v1/eval/register-sqlite, runs BOTH Spider (A0 & A7) and BIRD
(A7 with evidence=1) through `run_benchmark.py`, and verifies all output artifacts
(`pred_sql.txt`, `gold_sql.txt`, `predict_dev.json`, `manifest.json`) without downloading
external multi-GB datasets.
"""

from __future__ import annotations

import json
import sqlite3
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path


EVAL_DIR = Path(__file__).resolve().parent
RUNNER = EVAL_DIR / "run_benchmark.py"
BASE_URL = "http://127.0.0.1:8080/api/v1"


def cleanup_smoke_db(db_code: str) -> None:
    try:
        login_req = urllib.request.Request(
            f"{BASE_URL}/auth/login",
            data=json.dumps({"username": "admin", "password": "demo-password"}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(login_req, timeout=15) as resp:
            token = json.loads(resp.read().decode("utf-8"))["data"]["token"]
        del_req = urllib.request.Request(
            f"{BASE_URL}/eval/databases/{db_code}",
            headers={"Authorization": f"Bearer {token}"},
            method="DELETE",
        )
        with urllib.request.urlopen(del_req, timeout=15) as resp:
            res = json.loads(resp.read().decode("utf-8"))
            print(f"[CLEANUP] Removed temporary benchmark DB '{db_code}': {res.get('data')}")
    except Exception as exc:
        print(f"[CLEANUP WARN] Could not delete '{db_code}': {exc}", file=sys.stderr)


def build_concert_smoke_db(db_file: Path) -> None:
    db_file.parent.mkdir(parents=True, exist_ok=True)
    if db_file.exists():
        db_file.unlink()
    conn = sqlite3.connect(db_file)
    try:
        conn.executescript(
            """
            PRAGMA foreign_keys = ON;
            CREATE TABLE stadium (
                stadium_id INTEGER PRIMARY KEY,
                name TEXT NOT NULL,
                location TEXT NOT NULL,
                capacity INTEGER NOT NULL
            );
            CREATE TABLE singer (
                singer_id INTEGER PRIMARY KEY,
                name TEXT NOT NULL,
                country TEXT NOT NULL,
                age INTEGER NOT NULL
            );
            CREATE TABLE concert (
                concert_id INTEGER PRIMARY KEY,
                concert_name TEXT NOT NULL,
                stadium_id INTEGER NOT NULL REFERENCES stadium(stadium_id),
                year INTEGER NOT NULL
            );
            CREATE TABLE singer_in_concert (
                concert_id INTEGER NOT NULL REFERENCES concert(concert_id),
                singer_id INTEGER NOT NULL REFERENCES singer(singer_id),
                PRIMARY KEY (concert_id, singer_id)
            );
            INSERT INTO stadium VALUES (1, 'Stark Park', 'France', 12000), (2, 'Arena Dome', 'USA', 25000);
            INSERT INTO singer VALUES (1, 'Alice', 'France', 28), (2, 'Bob', 'USA', 35), (3, 'Claire', 'France', 24);
            INSERT INTO concert VALUES (1, 'Summer Fest', 1, 2024), (2, 'Winter Gala', 2, 2025);
            INSERT INTO singer_in_concert VALUES (1, 1), (1, 3), (2, 2);
            """
        )
        conn.commit()
    finally:
        conn.close()


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="nl2sql_p206_smoke_") as tmp:
        tmp_dir = Path(tmp)
        db_dir = tmp_dir / "database"
        db_file = db_dir / "concert_smoke" / "concert_smoke.sqlite"
        build_concert_smoke_db(db_file)

        spider_dev = tmp_dir / "spider_dev_smoke.json"
        spider_dev.write_text(
            json.dumps(
                [
                    {
                        "db_id": "concert_smoke",
                        "question": "How many singers do we have?",
                        "query": "SELECT COUNT(*) FROM singer",
                    },
                    {
                        "db_id": "concert_smoke",
                        "question": "Show the country and number of singers for each country.",
                        "query": "SELECT country, COUNT(*) FROM singer GROUP BY country",
                    },
                ],
                ensure_ascii=False,
                indent=2,
            ),
            encoding="utf-8",
        )

        bird_dev = tmp_dir / "bird_dev_smoke.json"
        bird_dev.write_text(
            json.dumps(
                [
                    {
                        "question_id": 0,
                        "db_id": "concert_smoke",
                        "question": "List the names of singers who performed in concerts held at Stark Park.",
                        "evidence": "Stark Park refers to stadium.name = 'Stark Park'",
                        "SQL": "SELECT s.name FROM singer s JOIN singer_in_concert sc ON s.singer_id = sc.singer_id JOIN concert c ON sc.concert_id = c.concert_id JOIN stadium st ON c.stadium_id = st.stadium_id WHERE st.name = 'Stark Park'",
                        "difficulty": "moderate",
                    }
                ],
                ensure_ascii=False,
                indent=2,
            ),
            encoding="utf-8",
        )

        try:
            # 1. Spider A7 run (with auto-registration)
            cmd_spider = [
                sys.executable,
                str(RUNNER),
                "--benchmark",
                "spider",
                "--dataset",
                str(spider_dev),
                "--db-dir",
                str(db_dir),
                "--config",
                "A7",
                "--register-dbs",
                "--db-prefix",
                "smoke_",
                "--run-name",
                "p206_smoke_spider_A7",
            ]
            print("[SMOKE] Running Spider A7 pipeline check...")
            r1 = subprocess.run(cmd_spider, check=False)
            if r1.returncode != 0:
                return r1.returncode

            # 2. BIRD A7 run (with evidence=1, reusing registered DB)
            cmd_bird = [
                sys.executable,
                str(RUNNER),
                "--benchmark",
                "bird",
                "--dataset",
                str(bird_dev),
                "--db-dir",
                str(db_dir),
                "--config",
                "A7",
                "--use-evidence",
                "1",
                "--db-prefix",
                "smoke_",
                "--run-name",
                "p206_smoke_bird_A7",
            ]
            print("\n[SMOKE] Running BIRD A7 (+evidence) pipeline check...")
            r2 = subprocess.run(cmd_bird, check=False)
            if r2.returncode != 0:
                return r2.returncode

            # Verify generated official artifacts exist and parse cleanly
            for run_name, required_files in [
                ("p206_smoke_spider_A7", ["pred_sql.txt", "gold_sql.txt", "manifest.json", "predictions.jsonl"]),
                ("p206_smoke_bird_A7", ["predict_dev.json", "manifest.json", "predictions.jsonl"]),
            ]:
                run_dir = EVAL_DIR / "reports" / run_name
                for fname in required_files:
                    fp = run_dir / fname
                    if not fp.is_file() or fp.stat().st_size == 0:
                        print(f"[SMOKE FAIL] Missing or empty artifact: {fp}", file=sys.stderr)
                        return 1
                manifest = json.loads((run_dir / "manifest.json").read_text(encoding="utf-8"))
                print(
                    f"[SMOKE OK] {run_name}: EX={manifest['metrics']['ex_count']}/{manifest['total_questions']} "
                    f"R-VES={manifest['metrics']['rves_mean']} tokens={manifest['metrics']['total_tokens']}"
                )
        finally:
            cleanup_smoke_db("smoke_concert_smoke")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
