"""Measured HTTP batch ingestion. Uses only a disposable PostgreSQL database."""

import json
import os
import secrets
import subprocess
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.request import Request
from stream import port, JAR, OPS, http

VEHICLES, UNIQUE, WORKERS = 200, 100, 12


def run():
    url = os.environ["BENCH_DATABASE_URL"]
    assert url.split("?")[0].endswith("/wayline"), (
        "use a dedicated wayline benchmark DB"
    )
    prefix = "trial-" + secrets.token_hex(4)
    web = port()

    def call(path, obj=None):
        req = Request(
            f"http://127.0.0.1:{web}/{path}",
            headers={"X-API-Key": OPS, "Content-Type": "application/json"},
            data=None if obj is None else json.dumps(obj).encode(),
        )
        with http.open(req, timeout=45) as r:
            return json.load(r)

    def process(number):
        ident = f"{prefix}-{number}"
        points = [
            dict(
                messageId=str(i),
                timeMs=1700000000000 + i * 10000,
                lat=22.56,
                lon=113.9 if 20 <= i < 60 else 113.91,
                accuracyM=5,
            )
            for i in range(UNIQUE)
        ]
        start = time.perf_counter()
        answer = call("api/fixes", {"vehicle": ident, "fixes": points + points[:20]})
        elapsed = time.perf_counter() - start
        assert answer["accepted"] == UNIQUE and answer["duplicate"] == 20, answer
        assert [e["kind"] for e in answer["events"] if e["site"] == prefix] == [
            "ARRIVAL",
            "DEPARTURE",
        ]
        return elapsed

    with (
        tempfile.TemporaryDirectory() as tmp,
        open(Path(tmp) / "server.log", "wb") as stream,
    ):
        env = dict(
            os.environ,
            PORT=str(web),
            TCP_PORT="-1",
            API_KEY=OPS,
            BIND_ADDRESS="127.0.0.1",
            DATABASE_URL=url,
            REDIS_URL="",
            KAFKA_BOOTSTRAP="",
            DB_POOL="12",
        )
        proc = subprocess.Popen(
            ["java", "-Xmx512m", "-jar", str(JAR)],
            env=env,
            cwd=tmp,
            stdout=stream,
            stderr=stream,
        )
        try:
            for _ in range(100):
                try:
                    if call("actuator/health")["status"] == "UP":
                        break
                except OSError:
                    time.sleep(0.5)
            else:
                raise RuntimeError("Server did not start")
            if call("api/sites"):
                raise RuntimeError(
                    "The benchmark needs a fresh database. No data was removed."
                )
            call(
                "api/sites",
                dict(
                    id=prefix,
                    label="Benchmark",
                    lat=22.56,
                    lon=113.9,
                    radiusM=100,
                    marginM=25,
                    dwellSec=20,
                    exitSec=10,
                    minFixes=3,
                    maxGapSec=20,
                    maxAccuracyM=25,
                    overstaySec=0,
                ),
            )
            for n in range(VEHICLES + 3):
                call("api/vehicles", dict(id=f"{prefix}-{n}", label="Synthetic"))
            for n in range(VEHICLES, VEHICLES + 3):
                process(n)
            with ThreadPoolExecutor(max_workers=WORKERS) as pool:
                start = time.perf_counter()
                elapsed = sorted(pool.map(process, range(VEHICLES)))
                total = time.perf_counter() - start
            events = call("api/events?after=0&limit=500")
            assert len(events) == (VEHICLES + 3) * 2
            assert len(call(f"api/vehicles/{prefix}-0/track")) == UNIQUE
            report = {
                "scenario": "single JVM and PostgreSQL, loopback HTTP, 1 site, 3 warmup batches excluded",
                "workers": WORKERS,
                "batches": VEHICLES,
                "pointsPerBatch": 120,
                "unique": VEHICLES * UNIQUE,
                "duplicates": VEHICLES * 20,
                "events": VEHICLES * 2,
                "wallSeconds": round(total, 3),
                "batchP95ms": round(elapsed[int(0.95 * VEHICLES) - 1] * 1000, 1),
                "acceptedPerSecond": round(VEHICLES * UNIQUE / total),
            }
            print(json.dumps(report, indent=2))
            if os.environ.get("SAVE_EVIDENCE") == "1":
                path = Path(__file__).resolve().parents[1] / "sample" / "workload.json"
                path.parent.mkdir(exist_ok=True)
                path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        finally:
            proc.terminate()
            proc.wait(timeout=15)


if __name__ == "__main__":
    run()
