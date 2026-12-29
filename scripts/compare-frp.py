"""Compare the two daily HTTPS paths without credentials or school traffic."""
import http.client
import socket
import ssl
import statistics
import time
import tomllib
from pathlib import Path

import certifi

STATE = Path(__file__).resolve().parents[1] / ".local/daily"
DOMAIN = "appa.braveniu.top"
CHECKS = [("health", 200), ("me", 401), ("health", 200)]


def sample(address, hostname, context):
    conn = http.client.HTTPSConnection(hostname, timeout=9, context=context)
    times = []
    start = time.perf_counter()
    try:
        with socket.create_connection(address, timeout=9) as raw:
            conn.sock = context.wrap_socket(raw, server_hostname=hostname)
            for path, expected in CHECKS:
                if conn.sock is None:
                    raise RuntimeError("HTTP connection was not reusable")
                conn.request("GET", "/api/v1/" + path, headers={"Host": DOMAIN})
                response = conn.getresponse()
                response.read()
                end = time.perf_counter()
                if response.status != expected:
                    raise RuntimeError(f"{path}: expected {expected}, got {response.status}")
                times.append(round((end - start) * 1000, 1))
                start = end
    finally:
        conn.close()
    return times


def main():
    config = tomllib.loads((STATE / "frp/frpc.toml").read_text(encoding="utf-8"))
    gateway = (config["serverAddr"], config["proxies"][0]["remotePort"])
    routes = {
        "Cloudflare": ((DOMAIN, 443), DOMAIN, ssl.create_default_context(cafile=certifi.where())),
        "FRP": (gateway, "appa", ssl.create_default_context(cafile=STATE / "origin/ca.pem")),
    }
    results = {name: [] for name in routes}
    print("round route health-new(ms) me-reused(ms) health-reused(ms) total(ms)")
    for i in range(8):
        for name in (routes if i % 2 == 0 else reversed(routes)):
            values = sample(*routes[name])
            values.append(round(sum(values), 1))
            results[name].append(values)
            print(i + 1, name, *values, flush=True)
        time.sleep(0.3)
    for name, rows in results.items():
        print("median", name, *(round(statistics.median(col), 1) for col in zip(*rows)))


if __name__ == "__main__":
    main()
