"""Verify the local read-only dashboard, including real request counts."""
import json
import ssl
from pathlib import Path
from urllib.request import build_opener, HTTPSHandler, ProxyHandler
from urllib.error import HTTPError

cert = Path(__file__).resolve().parents[2] / ".local/cert.pem"
client = build_opener(ProxyHandler({}), HTTPSHandler(context=ssl.create_default_context(cafile=str(cert))))
ui = "http://127.0.0.1:8080"
api = "https://127.0.0.1:8443"

def metrics():
    return json.load(client.open(ui + "/status", timeout=4))

assert "运行概览" in client.open(ui + "/", timeout=3).read().decode()
before = metrics()
assert before["database"] and len(before["sources"]) == 2
client.open(api + "/api/v1/feed", timeout=4).read()
after = metrics()
assert after["requests"] > before["requests"]
assert any(e["route"] == "/api/v1/feed" for e in after["recent"])
assert all(c["status"] == "disabled" for c in after["sources"])
assert "password" not in json.dumps(after).lower()
for url in [api + "/status", ui + "/api/v1/feed"]:
    try:
        client.open(url, timeout=4)
        raise AssertionError(url)
    except HTTPError as e:
        assert e.code == 404
print("Read-only monitor isolated from public API. Counts verified.")
