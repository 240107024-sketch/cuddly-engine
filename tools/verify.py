"""Exercise HTTP, JDBC and the two range algorithms. Uses an isolated test database."""
import csv
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def verify(url, label, build, results):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    env = dict(os.environ, INVENTORY_DB_URL=url, INVENTORY_PORT=str(port))
    output = tempfile.TemporaryFile(mode="w+")
    command = ["java", "-cp", os.pathsep.join((str(build), "lib/*")), "Main"]
    server = subprocess.Popen(command, cwd=ROOT, env=env, stdout=output, stderr=output)

    def request(path, body=None, expected=200):
        req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=body,
                                     headers={"X-Inventory-Request": "inventory-dashboard"})
        try:
            with OPENER.open(req, timeout=120) as response:
                assert response.status == expected
                return json.load(response)
        except urllib.error.HTTPError as error:
            assert error.code == expected, error.read()
            return json.load(error)

    try:
        for _ in range(80):
            assert server.poll() is None, "Java process failed"
            try:
                assert request("/api/meta")["database"] == label
                break
            except urllib.error.URLError:
                time.sleep(.1)
        else:
            raise RuntimeError("Java server failed to bind")
        if request("/api/meta")["operations"]:
            raise SystemExit("Verification requires an empty, disposable database.")

        demo = request("/api/demo", b"")
        assert demo["activity"]["added"] > 10000 and demo["activity"]["invalid"] == 0
        assert request("/api/demo", b"")["activity"]["duplicates"] == demo["activity"]["added"]
        results[label] = request("/api/benchmark")
        assert all(result["validated"] for result in results[label])

        # Verify each actual range total against a direct count of the bundled records.
        historical = "/api/dashboard?zone=United+Kingdom&start=2011-11-01&end=2011-11-30&previousStart=2011-10-01&previousEnd=2011-10-31"
        payload = request(historical)
        expected = {month: [0, 0] for month in ["2011-10", "2011-11"]}
        with (ROOT / "data/uci-activity.csv").open() as data:
            for row in csv.DictReader(data):
                month = row["date"][:7]
                if row["zone"] == "United Kingdom" and month in expected:
                    expected[month][row["type"] == "CANCELLATION"] += int(row["quantity"])
        for period, month in [("current", "2011-11"), ("previous", "2011-10")]:
            assert payload[period]["purchased"] == expected[month][0]
            assert payload[period]["cancelled"] == expected[month][1]
            assert payload[period]["returnRate"] is None
        results[label + " example"] = {period: payload[period] for period in ["current", "previous"]}

        # Synthetic fixtures check edge cases. They are imported after real-data measurements.
        catalog = b'sku,name\r\nEDGE,"Test, item"\r\n'
        assert request("/api/import?type=catalog", catalog)["added"] == 1
        data = b"id,date,sku,zone,type,quantity,purchase_id\n"
        data += b"r1,2026-07-04,EDGE,Almaty,RETURN,5,p1\n"
        data += b"p1,2026-06-10,EDGE,Almaty,PURCHASE,40,\n"
        data += b"r2,2026-07-05,EDGE,Almaty,RETURN,36,p1\n"
        data += b"p2,2026-05-10,EDGE,Almaty,PURCHASE,10,\n"
        data += b"p3,2026-06-10,EDGE,Astana,PURCHASE,100,\n"
        imported = request("/api/import?type=activity", data)
        assert imported["added"] == 4 and imported["invalid"] == 1, imported
        assert request("/api/import?type=activity", data)["duplicates"] == 4
        dashboard = "/api/dashboard?sku=EDGE&zone=Almaty&start=2026-06-01&end=2026-06-30&previousStart=2026-05-01&previousEnd=2026-05-31"
        payload = request(dashboard)
        assert payload["current"]["purchased"] == 40
        assert payload["current"]["returned"] == 5
        assert payload["current"]["net"] == 35
        assert payload["current"]["returnRate"] == 12.5
        assert payload["previous"]["purchased"] == 10
        assert request("/api/correct?id=p1&quantity=4", b"", 400)["error"]
        assert request("/api/correct?id=r1&quantity=6", b"")["updated"]
        assert request(dashboard)["current"]["returnRate"] == 15
    finally:
        server.terminate()
        if server.wait(timeout=10) not in (0, 143):
            output.seek(0)
            print(output.read(), file=sys.stderr)
        output.close()


def main():
    output_file = Path(sys.argv[1])
    with tempfile.TemporaryDirectory() as tmp:
        build = Path(tmp) / "build"
        build.mkdir()
        subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main",
                        "-d", str(build), *map(str, sorted((ROOT / "src").glob("*.java")))],
                       check=True, cwd=ROOT)
        results = {}
        verify("jdbc:sqlite:" + str(Path(tmp) / "test.db"), "SQLite", build, results)
        if len(sys.argv) > 2:
            verify(sys.argv[2], "PostgreSQL", build, results)
            assert results["SQLite example"] == results["PostgreSQL example"]
        output_file.write_text(json.dumps(results, indent=2), encoding="utf-8")
        print("HTTP and database verification passed:", output_file)


if __name__ == "__main__":
    main()
