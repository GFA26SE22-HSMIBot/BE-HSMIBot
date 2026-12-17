"""Run from the backend host using libpq PG* environment settings and psycopg 3."""
import argparse
import json
import math
import statistics
import time

import psycopg


def measure(samples):
    started = time.perf_counter()
    with psycopg.connect(connect_timeout=5, autocommit=True,
                         application_name="hsmi_latency_probe",
                         options="-c default_transaction_read_only=on -c statement_timeout=3000") as connection:
        connect_ms = (time.perf_counter() - started) * 1000
        timings = []
        for _ in range(samples):
            started = time.perf_counter()
            connection.execute("select 1", prepare=False).fetchone()
            timings.append((time.perf_counter() - started) * 1000)
        sessions, oldest = connection.execute("""
            select count(*), coalesce(max(extract(epoch from now() - xact_start)), 0)
            from pg_stat_activity where datname = current_database()
              and state in ('idle in transaction', 'idle in transaction (aborted)')
        """).fetchone()
    return {
        "connect_ms": round(connect_ms, 2),
        "samples": samples,
        "select_1_median_ms": round(statistics.median(timings), 2),
        "select_1_p95_ms": round(sorted(timings)[math.ceil(samples * .95) - 1], 2),
        "visible_idle_transactions": sessions,
        "oldest_visible_idle_transaction_seconds": round(float(oldest), 2),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--samples", type=int, default=20)
    args = parser.parse_args()
    if not 1 <= args.samples <= 200:
        parser.error("--samples must be between 1 and 200")
    print(json.dumps(measure(args.samples), indent=2))
