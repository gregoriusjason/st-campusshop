"""Check one registration against the packaged JAR and a local HTTP tariff provider."""

import json
import re
import subprocess
import time
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]


class TariffStub(BaseHTTPRequestHandler):
    def do_GET(self):
        self.server.requests.append(self.path)
        status, reply = 503, {}
        if self.path == "/tariffs/TRF-1":
            status, reply = 200, {
                "tariffCode": "TRF-1",
                "serviceName": "Standard",
                "baseFee": 4.50,
                "pricePerKg": 1.20,
                "fuelSurchargeRate": 0.10,
                "transitDays": 2,
            }
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(reply).encode())

    def log_message(self, format, *args):
        pass


@contextmanager
def running_hub(jar, provider_port):
    with TemporaryDirectory() as directory:
        log_path = Path(directory) / "application.log"
        with log_path.open("wb") as log:
            process = subprocess.Popen([
                "java", "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0",
                "--spring.profiles.active=inmemory", "--tariff-service.mode=rest",
                f"--tariff-service.url=http://127.0.0.1:{provider_port}",
            ], stdout=log, stderr=subprocess.STDOUT)
        try:
            yield wait_for_hub(process, log_path)
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


def wait_for_hub(process, log_path):
    # read the port Tomcat picked for this run
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline and process.poll() is None:
        messages = log_path.read_text(errors="replace")
        port = re.search(r"Tomcat started on port (\d+)", messages)
        if port and "Started DispatchApplication" in messages:
            return f"http://127.0.0.1:{port[1]}"
        time.sleep(0.1)
    raise RuntimeError("Application startup failed:\n" + log_path.read_text(errors="replace")[-2000:])


def request(url, expected_status, body=None):
    req = Request(url, data=body, headers={"Content-Type": "application/json"})
    try:
        response = urlopen(req, timeout=10)
    except HTTPError as error:
        response = error
    with response:
        content = response.read()
        if response.status != expected_status:
            raise AssertionError(f"{req.get_method()} {url}: expected {expected_status}, got {response.status}: {content!r}")
        return content


def expect(description, actual, expected):
    if actual != expected:
        raise AssertionError(f"{description}: expected {expected!r}, got {actual!r}")


def check_registration(base_url, provider):
    payload = {
        "manifestNo": str(uuid4()),
        "carrier": {"carrierId": str(uuid4()), "contactEmail": "ops@example.test"},
        "dispatchDate": "2026-11-20",
        "partnerNote": "Livraison à Édimbourg",
        "parcels": [
            {"tariffCode": "TRF-1", "weightKg": 2.5},
            {"tariffCode": "TRF-511", "weightKg": 1},
        ],
    }
    # Whitespace and accents make changes to the archived bytes easier to catch.
    raw = json.dumps(payload, ensure_ascii=False, indent=2).encode()
    manifest_url = base_url + "/dispatch/manifests"
    health = json.loads(request(base_url + "/actuator/health", 200))
    expect("health", health["status"], "UP")

    record = json.loads(request(manifest_url, 201, raw))
    expect("parcel count", record["parcelCount"], 2)
    expect("total charge", record["totalCharge"], 8.25)
    prices = [(parcel["rating"], parcel["charge"]) for parcel in record["parcels"]]
    expect("parcel ratings and charges", prices, [("RATED", 8.25), ("UNRATED", None)])

    shipment_ref = record["shipmentRef"]
    archived = request(f"{base_url}/shipments/{shipment_ref}/manifest", 200)
    expect("archived bytes", archived, raw)

    # a duplicate should stop before the next tariff lookup
    duplicate = json.loads(request(manifest_url, 409, raw))
    expect("duplicate code", duplicate["errorCode"], "DUPLICATE_MANIFEST")
    expect("provider calls", provider.requests, ["/tariffs/TRF-1", "/tariffs/TRF-511"])
    print("PASS: health 200; mixed-tariff registration 201; rated 8.25, unrated null; "
          "archive 200 with exact bytes; retry 409; two provider calls in total.")


def main():
    jar = ROOT / "target" / "dispatch-manifest-hub-cw2.jar"
    if not jar.is_file():
        raise SystemExit("Build the service with ./mvnw clean verify before running this check.")
    with HTTPServer(("127.0.0.1", 0), TariffStub) as provider:
        provider.requests = []
        worker = Thread(target=provider.serve_forever, daemon=True)
        worker.start()
        try:
            with running_hub(jar, provider.server_port) as base_url:
                check_registration(base_url, provider)
        finally:
            provider.shutdown()
            worker.join()


if __name__ == "__main__":
    main()
