"""Run isolated Linux Compose on Docker Desktop or Linux. No daily DB mounts."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess as sp
from datetime import datetime, timezone

import bcrypt
from pair import Usage, issue, new_key, private, provision

ROOT = Path(__file__).resolve().parents[1]
FILE = ROOT / "infra/linux/compose.yaml"
HOME = ROOT / ".local/private/linux"
DBS = {"db": "youpu_campus", "relay": "market_hitwh"}


def init(lab):
    HOME.mkdir(parents=True, mode=0o700)
    admin = HOME / "admin"
    admin.mkdir()
    for file in ["db", "relay", "db_root", "relay_root", "payload", "admin/master",
                 "admin/monitor-password", "admin/grafana-password", "admin/scrape"]:
        (HOME / file).write_text(secrets.token_hex(32))
    hashed = bcrypt.hashpw((admin / "monitor-password").read_bytes(), bcrypt.gensalt(10))
    (admin / "web.yml").write_text("basic_auth_users:\n  youpu: " + hashed.decode() + "\n")
    key = new_key()
    ca, cert = issue("Admin", key.public_key(), Usage.SERVER_AUTH, "127.0.0.1")
    (admin / "key.pem").write_bytes(private(key))
    (admin / "server.pem").write_bytes(cert)
    (HOME / "admin-ca.pem").write_bytes(ca)
    if lab:
        key = new_key()
        provision(HOME / "fixture", "127.0.0.1:18773", key.public_key())
        (HOME / "lab.key").write_bytes(private(key))
    (HOME / "image").write_text("youpu-linux:paired")
    (HOME / "pair-name").write_text("fixture" if lab else "phone")
    if os.name == "posix":
        # The containing directory remains 0700. Docker mounts individual files.
        admin.chmod(0o755)
        for path in [*admin.iterdir(), *(HOME / f for f in ("db", "db_root", "relay", "relay_root", "payload"))]:
            path.chmod(0o444)


def env():
    pair = HOME / (HOME / "pair-name").read_text().strip()
    if pair.name not in ("fixture", "phone") or not (pair / "client-ca.pem").exists():
        raise SystemExit("Missing paired device")
    if os.name == "posix":
        pair.chmod(0o755)
        for path in pair.glob("*.pem"):
            path.chmod(0o444)
    return dict(os.environ, YOUPU_STATE=HOME.as_posix(), YOUPU_PAIR=pair.as_posix(),
                YOUPU_IMAGE=(HOME / "image").read_text().strip(),
                YOUPU_METRICS_PASSWORD=(HOME / "admin/monitor-password").read_text().strip())


def compose(*args, **kwargs):
    return sp.run(["docker", "compose", "-f", FILE, "-p", "youpu-linux", *args],
                  env=env(), check=True, **kwargs)


def snapshot():
    ids = compose("ps", "-a", "-q", stdout=sp.PIPE, text=True).stdout.split()
    if not ids:
        return
    usage = sp.check_output(["docker", "stats", "--no-stream", "--format",
                            "{{.Name}} {{.CPUPerc}} {{.MemUsage}}", *ids], text=True)
    samples = {line.split()[0]: line.split()[1:3] for line in usage.splitlines()}
    status = sp.check_output(["docker", "inspect", "--format",
                             "{{.Name}} {{.State.Status}} {{.RestartCount}}", *ids], text=True)
    rows = []
    for line in status.splitlines():
        name, state, count = line.lstrip("/").split()
        cpu, memory = samples.get(name, (None, None))
        rows.append(dict(name=name, state=state, restarts=int(count), cpu=cpu, memory=memory))
    temp = HOME / "admin/containers.tmp"
    temp.write_text(json.dumps(rows))
    if os.name == "posix":
        temp.chmod(0o444)
    temp.replace(HOME / "admin/containers.json")


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def sql(service, query, name=None):
    return compose("exec", "-T", service, "psql", "-XAtq", "-U", "postgres", "-d",
                   name or DBS[service], "-v", "ON_ERROR_STOP=1", input=query.encode(), stdout=sp.PIPE).stdout


def counts(service, name):
    # Snapshot writes have been stopped. Include empty tables and sequence positions.
    query = """SELECT format('SELECT %L, count(*) FROM %I.%I', schemaname||'.'||tablename,schemaname,tablename)
       FROM pg_tables WHERE schemaname NOT IN ('pg_catalog','information_schema') ORDER BY 1
       """
    statements = sql(service, query, name).decode().splitlines()
    statements.append("SELECT schemaname, sequencename, last_value FROM pg_sequences ORDER BY 1,2")
    return hashlib.sha256(sql(service, ";".join(statements), name)).hexdigest()


def stop_writers():
    compose("--profile", "schedule", "stop", "schedule", "admin", "api")


def backup():
    name = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    path = HOME / "backups" / name
    path.mkdir(parents=True)
    meta = {"image": (HOME / "image").read_text(), "keys": [digest(HOME / f) for f in ("payload", "admin/master")]}
    # Record the actual current image, independent of subsequently rebuilt tags.
    tag = "youpu-linux:backup-" + name.lower()
    current = compose("ps", "-q", "api", stdout=sp.PIPE, text=True).stdout.strip()
    image_id = sp.check_output(["docker", "inspect", "--format", "{{.Image}}", current], text=True).strip()
    sp.run(["docker", "tag", image_id, tag], check=True)
    stop_writers()
    meta["rollback"] = tag
    for service, db in DBS.items():
        dump = path / (service + ".dump")
        with dump.open("xb") as f:
            compose("exec", "-T", service, "pg_dump", "-Fc", "-U", "postgres", db, stdout=f)
        meta[service] = [digest(dump), counts(service, db)]
    (path / "manifest.json").write_text(json.dumps(meta))
    print("Backup", name, flush=True)
    return name


def restore(name, activate):
    if not name or not re.fullmatch("[0-9]{8}T[0-9]{6}Z", name):
        raise SystemExit("Specify a backup timestamp")
    path = HOME / "backups" / name
    meta = json.loads((path / "manifest.json").read_text())
    if meta["keys"] != [digest(HOME / f) for f in ("payload", "admin/master")]:
        raise SystemExit("Mismatched external keys")
    for service in DBS:
        if digest(path / (service + ".dump")) != meta[service][0]:
            raise SystemExit("Corrupt backup")
    compose("up", "-d", "--wait", "db", "relay")
    stage = "verify_" + secrets.token_hex(5)
    for service, db in DBS.items():
        owner = "youpu" if service == "db" else "market_app"
        sql(service, f"CREATE DATABASE {stage} OWNER {owner} TEMPLATE template0")
        with (path / (service + ".dump")).open("rb") as f:
            compose("exec", "-T", service, "pg_restore", "-U", "postgres", "--exit-on-error", "-d", stage, stdin=f)
        if counts(service, stage) != meta[service][1]:
            raise SystemExit("Restore check failed in " + stage)
    print("Both databases restored and verified", stage)
    if not activate:
        for service in DBS:
            sql(service, f"DROP DATABASE {stage}")
        return
    sp.run(["docker", "image", "inspect", meta["rollback"]], stdout=sp.DEVNULL, check=True)
    stop_writers()
    old = "retired_" + secrets.token_hex(5)
    for service, db in DBS.items():
        sql(service, f"ALTER DATABASE {db} RENAME TO {old}", "postgres")
        sql(service, f"ALTER DATABASE {stage} RENAME TO {db}", "postgres")
    print("Previous databases preserved as", old)
    (HOME / "image").write_text(meta["rollback"])
    compose("up", "-d", "--wait")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices="init init-lab up down backup verify rollback upgrade status snapshot admin pair-phone grafana schedule".split())
    parser.add_argument("value", nargs="?")
    opt = parser.parse_args()
    action = opt.action
    os.umask(0o077)
    if action in ("init", "init-lab"):
        init(action == "init-lab")
    elif action == "up":
        compose("up", "-d", "--wait")
        snapshot()
    elif action == "down":
        compose("--profile", "*", "down")
    elif action == "backup":
        backup()
        compose("up", "-d", "--wait")
    elif action in ("verify", "rollback"):
        restore(opt.value, action == "rollback")
    elif action == "upgrade":
        if (not opt.value or not re.fullmatch("youpu-linux:[a-zA-Z0-9_.-]+", opt.value)
                or opt.value == (HOME / "image").read_text().strip() or opt.value.startswith("youpu-linux:backup-")):
            raise SystemExit("Specify a new local version tag")
        sp.run(["docker", "build", "-t", opt.value, "-f", ROOT / "infra/linux/Dockerfile", ROOT], check=True)
        name = backup()
        (HOME / "image").write_text(opt.value)
        try:
            compose("up", "-d", "--wait")
        except sp.CalledProcessError:
            restore(name, True)
            raise
    elif action == "status":
        compose("--profile", "*", "ps", "-a")
    elif action == "snapshot":
        snapshot()
    elif action == "admin":
        compose("exec", "admin", "start", "admin", "setup")
    elif action == "pair-phone":
        if not (HOME / "phone/client-ca.pem").exists():
            raise SystemExit("Pair phone first")
        (HOME / "pair-name").write_text("phone")
        compose("up", "-d", "--wait", "--force-recreate", "--no-deps", "api")
    else:
        compose("--profile", action, "up", "-d", "--wait", action)


if __name__ == "__main__":
    main()
