"""Windows per-user supervisor for the existing daily DBs and the HTTPS API."""
import argparse
import http.client
import json
import logging
from logging.handlers import RotatingFileHandler
import msvcrt
import os
from pathlib import Path
import socket
import ssl
import subprocess as sp
import sys
import threading
import time
import winreg

ROOT = Path(__file__).resolve().parents[1]
STATE = ROOT / ".local/private"
ORIGIN = STATE / "https"
DOMAIN = "appa.braveniu.top"
STOP = STATE / "stop"
API = STATE / "youpu-demo.exe"
DB = "youpu-campus-v2-db-1"
RELAY = "youpu-market-relay-db-1"
CACHE = "youpu-campus-v2-cache-1"
RUN = r"Software\Microsoft\Windows\CurrentVersion\Run"
DOCKER = Path(os.environ["ProgramFiles"]) / "Docker/Docker/Docker Desktop.exe"


def command(*args):
    return sp.check_output(args, stderr=sp.DEVNULL, timeout=12, creationflags=sp.CREATE_NO_WINDOW).decode(errors="replace").strip()


def launch(exe, *args):
    sp.Popen([exe, *args], cwd=ROOT, creationflags=sp.CREATE_NO_WINDOW,
             stdin=sp.DEVNULL, stdout=sp.DEVNULL, stderr=sp.DEVNULL)


def running():
    try:
        with (STATE / "guard").open("ab") as guard:
            msvcrt.locking(guard.fileno(), msvcrt.LK_NBLCK, 1)
    except PermissionError:
        return True
    return False


def listen(port):
    try:
        with socket.create_connection(("127.0.0.1", port), 2):
            return True
    except OSError:
        return False


def verify_entry(remote):
    if not remote:
        ctx = ssl.create_default_context(cafile=str(ORIGIN / "ca.pem"))
    start = time.monotonic()
    for path, expected in (("/api/v1/health", 200), ("/api/v1/me", 401)):
        if remote:
            # Use Windows certificate chain validation for the public endpoint.
            status = int(command("curl.exe", "-q", "--noproxy", "*", "--max-time", "10",
                                 "-sS", "-o", "NUL", "-w", "%{http_code}", f"https://{DOMAIN}{path}"))
        else:
            with socket.create_connection(("127.0.0.1", 18772), 8) as conn, \
                    ctx.wrap_socket(conn, server_hostname="host.docker.internal") as tls:
                tls.sendall(f"GET {path} HTTP/1.1\r\nHost: {DOMAIN}\r\nConnection: close\r\n\r\n".encode())
                with http.client.HTTPResponse(tls) as response:
                    response.begin()
                    status = response.status
        if status != expected:
            raise RuntimeError(f"HTTPS {path} status {status}")
    return round(1000 * (time.monotonic() - start))


def endpoint(name, internal="5432"):
    port = command("docker", "port", name, internal)
    if not port.startswith("127.0.0.1:") or not port[10:].isdigit():
        raise RuntimeError("Port not private")
    return port


def capture_api(stream):
    # Bound reads even when a child writes indefinitely without a newline.
    limit = 8192
    while chunk := stream.readline(limit):
        logging.info("%s", chunk.decode(errors="replace").strip()[:512])
        while len(chunk) == limit and not chunk.endswith(b"\n"):
            chunk = stream.readline(limit)


def start_api(data):
    for name in (DB, RELAY):
        if command("docker", "inspect", "-f", "{{.State.Running}}", name) != "true":
            command("docker", "start", name)
        if command("docker", "inspect", "-f", "{{.State.Health.Status}}", name) != "healthy":
            raise RuntimeError("Waiting for DB")
    if listen(18765) or listen(18772):
        raise RuntimeError("Port in use")
    local = data / ".local"
    main = (local / "campus-v2/database-password").read_text().strip()
    relay = (local / "market-relay/app-password").read_text().strip()
    env = {k: v for k, v in os.environ.items() if not k.startswith("YOUPU_")}
    # The API refuses task sync without this key. Never rotate it at startup.
    task_key = STATE / "task-key"
    if task_key.is_file():
        secret = task_key.read_text(encoding="ascii").strip()
        if len(secret) == 64 and all(c in "0123456789abcdefABCDEF" for c in secret):
            env["YOUPU_TASK_KEY"] = secret
        else:
            logging.error("Invalid task-key, task sync unavailable")
    if (STATE / "student-teams.enabled").is_file():
        env["YOUPU_STUDENT_TEAMS"] = "1"
    if (STATE / "cache.enabled").is_file():
        try:
            if command("docker", "inspect", "-f", "{{.State.Running}}", CACHE) != "true":
                command("docker", "start", CACHE)
            env["YOUPU_REDIS_URL"] = f"redis://{endpoint(CACHE, '6379')}/"
            logging.info("Redis configured for campus data")
        except (OSError, RuntimeError, sp.SubprocessError):
            logging.warning("Redis unavailable, starting with in-process cache only")
    env.update(YOUPU_USB="1", YOUPU_HTTPS_DIR=str(ORIGIN),
               DATABASE_URL=f"postgres://postgres:{main}@{endpoint(DB)}/youpu_campus",
               YOUPU_MARKET_KEY=(local / "market-relay/payload-key").read_text().strip(),
               YOUPU_MARKET_RELAYS=json.dumps({"hitwh": f"postgres://market_app:{relay}@{endpoint(RELAY)}/market_hitwh"}))
    proc = sp.Popen([API], cwd=data, env=env, stdin=sp.DEVNULL, stdout=sp.PIPE,
                    stderr=sp.STDOUT, creationflags=sp.CREATE_NO_WINDOW)
    threading.Thread(target=capture_api, args=(proc.stdout,), daemon=True).start()
    return proc


def supervise(data):
    guard = (STATE / "guard").open("ab")
    msvcrt.locking(guard.fileno(), msvcrt.LK_NBLCK, 1)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s",
                        handlers=[RotatingFileHandler(STATE / "api.log", maxBytes=10485760, backupCount=2, encoding="utf8")])
    proc = None
    failures = 0
    check = 0
    try:
        while not STOP.exists():
            try:
                if proc is None or proc.poll() is not None:
                    if not check % 6:
                        if "Docker Desktop.exe" not in command("tasklist", "/FI", "IMAGENAME eq Docker Desktop.exe", "/FO", "CSV"):
                            launch(DOCKER)
                    proc = start_api(data)
                    logging.info("started API pid=%d", proc.pid)
                    failures = 0
                elif not check % 3:
                    try:
                        verify_entry(False)
                        command("docker", "exec", DB, "pg_isready", "-U", "postgres")
                        command("docker", "exec", RELAY, "pg_isready", "-U", "postgres")
                        failures = 0
                    except (OSError, RuntimeError, sp.SubprocessError):
                        failures += 1
                        if failures >= 3:
                            logging.warning("unhealthy, restarting")
                            proc.terminate()
                            proc.wait(timeout=10)
            except (OSError, RuntimeError, sp.SubprocessError) as exc:
                logging.warning("waiting: %s", type(exc).__name__)
            check += 1
            for _ in range(10):
                if STOP.exists():
                    break
                time.sleep(1)
    finally:
        if proc and proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=10)
        guard.close()


def compose_control(root, action):
    compose = ["docker", "compose", "-p", "youpu-daily", "-f", str(root / "infra/linux/https.yaml")]
    if action == "status":
        sp.run([*compose, "--profile", "admin", "ps", "-a", "--format", "{{.Name}} {{.Status}}"], check=True)
    elif action == "check":
        # The API has no Windows port. Verify the same TLS name as the connector.
        code = """import http.client,ssl
for path, expected in [('/api/v1/health', 200), ('/api/v1/me', 401)]:
    c = http.client.HTTPSConnection('appa',18772,timeout=8,context=ssl.create_default_context(cafile='/run/origin/ca.pem'))
    c.request('GET',path,headers={'Host':'appa.braveniu.top'})
    if c.getresponse().status != expected: raise SystemExit('Unexpected response: ' + path)
    c.close()
"""
        sp.run([*compose, "exec", "-T", "appa", "python", "-c", code], check=True)
        print("Container HTTPS verified, login required", flush=True)
        print("Remote HTTPS verified, login required in", verify_entry(True), "ms")
    elif action == "stop":
        sp.run([*compose, "--profile", "admin", "stop"], check=True)
    elif action in ("start", "restart"):
        if action == "restart":
            sp.run([*compose, "restart", "--no-deps", "appa", "cloudflared"], check=True)
        sp.run([*compose, "up", "-d", "--no-build", "--pull", "never", "--wait"], check=True)
    elif action in ("admin-start", "admin-stop"):
        cmd = ["up", "-d", "--no-build", "--pull", "never", "--wait"] if action == "admin-start" else ["stop"]
        sp.run([*compose, "--profile", "admin", *cmd, "admin", "prometheus", "alertmanager"], check=True)
        if action == "admin-start":
            print("Admin: https://127.0.0.1:18766")
    else:
        raise SystemExit("Compose deployment active. Do not start the Windows supervisor.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["install", "uninstall", "start", "stop", "restart", "watch", "status", "check", "admin-start", "admin-stop"])
    parser.add_argument("--data", type=Path)
    opt = parser.parse_args()
    marker = ROOT / ".local/compose-root"
    if marker.exists():
        return compose_control(Path(marker.read_text(encoding="utf8").strip()), opt.action)
    if opt.action.startswith("admin-"):
        raise SystemExit("No Compose deployment configured")
    config = STATE / "daily.txt"
    if opt.action == "install":
        data = (opt.data or ROOT).resolve()
        for path in (API, ORIGIN / "key.pem", ORIGIN / "server.pem", ORIGIN / "ca.pem", data / ".local/demo-usb/key.pem", data / ".local/market-relay/payload-key"):
            if not path.is_file():
                raise SystemExit(f"Missing {path.name}")
        config.write_text(str(data), encoding="utf8")
    if opt.action in ("install", "uninstall"):
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, RUN) as key:
            if opt.action == "install":
                winreg.SetValueEx(key, "YoupuPrivateAPI", 0, winreg.REG_SZ, sp.list2cmdline(
                    [str(Path(sys.executable).with_name("pythonw.exe")), str(Path(__file__).resolve()), "start"]))
            else:
                try:
                    winreg.DeleteValue(key, "YoupuPrivateAPI")
                except FileNotFoundError:
                    pass
    if opt.action in ("stop", "restart", "uninstall"):
        STOP.touch()
        for _ in range(50):
            if not running():
                break
            time.sleep(0.5)
        if running():
            raise SystemExit("Supervisor has not yet stopped")
    if opt.action in ("start", "restart", "install"):
        if not running():
            STOP.unlink(missing_ok=True)
            launch(sys.executable, Path(__file__).resolve(), "watch")
        # Docker Desktop can take longer than the API itself to start after sign-in.
        for _ in range(60):
            if running() and listen(18772):
                verify_entry(False)
                print("HTTPS API ready")
                return
            time.sleep(1)
        raise SystemExit("Not ready yet. Check .local/private/api.log. Supervisor will retry.")
    elif opt.action == "watch":
        supervise(Path(config.read_text(encoding="utf8")))
    elif opt.action == "status":
        print("Supervisor", running(), "USB", listen(18765), "HTTPS", listen(18772))
        for name in (DB, RELAY):
            print(name, command("docker", "inspect", "-f", "{{.State.Health.Status}}", name))
    elif opt.action == "check":
        for remote in (False, True):
            print("remote" if remote else "local", "HTTPS verified, login required", "in", verify_entry(remote), "ms")


if __name__ == "__main__":
    main()
