"""Exercise the packaged JAR, including a restart between two frames."""

import json
import os
import secrets
import socket
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler

from websockets.sync.client import connect

JAR = Path(__file__).resolve().parents[1] / "target" / "wayline-fleet.jar"
OPS = secrets.token_hex(24)
DEVICE = secrets.token_hex(24)
http = build_opener(ProxyHandler({}))


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@contextmanager
def running(directory, web, tcp):
    env = dict(
        os.environ,
        PORT=str(web),
        TCP_PORT=str(tcp),
        API_KEY=OPS,
        FEED_KEY=DEVICE,
        BIND_ADDRESS="127.0.0.1",
        DATABASE_URL="jdbc:h2:file:./var/runtime;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0",
        DB_USER="sa",
        DB_PASSWORD="",
        REDIS_URL="",
        KAFKA_BOOTSTRAP="",
    )
    with (directory / "app.log").open("ab") as log:
        proc = subprocess.Popen(
            ["java", "-Xmx384m", "-jar", str(JAR)],
            cwd=directory,
            env=env,
            stdout=log,
            stderr=subprocess.STDOUT,
        )
        try:
            for _ in range(120):
                if proc.poll() is not None:
                    break
                try:
                    with socket.create_connection(("127.0.0.1", tcp), timeout=0.5):
                        pass
                except (TimeoutError, ConnectionRefusedError):
                    time.sleep(0.4)
                    continue
                yield proc
                return
            raise RuntimeError(
                (directory / "app.log").read_text(errors="replace")[-3000:]
            )
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=15)


def run():
    web, tcp = port(), port()

    def api(path, data=None, key=OPS, expect=200):
        request = Request(
            f"http://127.0.0.1:{web}/api/{path}",
            data=json.dumps(data).encode() if data is not None else None,
            headers={"Content-Type": "application/json", "X-API-Key": key},
        )
        try:
            with http.open(request, timeout=5) as response:
                assert response.status == expect
                return json.load(response)
        except HTTPError as err:
            if expect != err.code:
                raise AssertionError((path, err.code, err.read())) from err

    def frame(i):
        return {
            "vehicle": "TR1",
            "fixes": [
                {
                    "messageId": f"p{i}",
                    "timeMs": 1700000000000 + i * 10000,
                    "lat": 22.5,
                    "lon": 114 if i < 3 else 114.01,
                    "accuracyM": 4,
                }
            ],
        }

    with tempfile.TemporaryDirectory() as tmp:
        with running(Path(tmp), web, tcp):
            api("vehicles", key=DEVICE, expect=401)
            api("vehicles", {"id": "TR1", "label": "Blue"}, expect=201)
            api(
                "sites",
                dict(
                    id="S1",
                    label="North",
                    lat=22.5,
                    lon=114,
                    radiusM=100,
                    marginM=20,
                    dwellSec=20,
                    exitSec=10,
                    minFixes=3,
                    maxGapSec=30,
                    maxAccuracyM=25,
                    overstaySec=0,
                ),
                expect=201,
            )
            api("fixes", {"vehicle": "TR1", "fixes": []}, expect=400)
            api("fixes", frame(0), key=DEVICE)
            with socket.create_connection(("127.0.0.1", tcp), timeout=5) as sock:
                reader = sock.makefile("rb")
                packet = b"".join(
                    json.dumps(dict(key=DEVICE, batch=frame(i))).encode() + b"\n"
                    for i in (1, 1)
                )
                sock.sendall(packet[:17])
                sock.sendall(packet[17:])
                assert json.loads(reader.readline())["accepted"] == 1
                assert json.loads(reader.readline())["duplicate"] == 1
                reader.close()
        with running(Path(tmp), web, tcp):
            recovered = api("vehicles/TR1/track")
            assert len(recovered) == 2, recovered
            receipt = api("fixes", frame(2))
            assert len(receipt["events"]) == 1, (receipt, api("visits"), recovered)
            arrival = receipt["events"][0]
            assert arrival["kind"] == "ARRIVAL"
            with connect(
                f"ws://127.0.0.1:{web}/stream", proxy=None, open_timeout=5
            ) as ws:
                ws.send(json.dumps({"key": OPS, "after": 0}))
                assert json.loads(ws.recv(timeout=5)) == [arrival]
                for i in range(3, 6):
                    api("fixes", frame(i))
                leave = json.loads(ws.recv(timeout=5))
                assert [e["kind"] for e in leave] == ["DEPARTURE"]
                assert api(f"events?after={arrival['id']}") == leave
            assert len(api("vehicles/TR1/track")) == 6
            print(
                "PASS: scoped keys, TCP framing, duplicate, restart, WebSocket catch-up and live delivery"
            )


if __name__ == "__main__":
    run()
