"""Windows 整机与问小懂 Docker 资源。只替换一份数值快照，历史由 API 汇总。"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time

import psutil


INTERVAL = 15
PROJECTS = {
    "youpu-daily": ("appa", "db", "relay", "cache", "cloudflared", "admin", "prometheus", "alertmanager"),
    "youpu-web": ("student-web",),
    "youpu-frp": ("frpc",),
}
NAMES = {f"{project}-{name}-1": (project, name)
         for project, services in PROJECTS.items() for name in services}


def rate(value, previous, elapsed):
    if value is None or previous is None or value < previous or not 0 < elapsed <= INTERVAL * 3:
        return None
    return round((value - previous) / elapsed)


def host(previous):
    now = time.monotonic()
    elapsed = now - previous.get("at", now)
    cpu = psutil.cpu_percent()
    mem = psutil.virtual_memory()
    drives = []
    for part in psutil.disk_partitions():
        if "fixed" not in part.opts or not re.fullmatch(r"[A-Za-z]:\\", part.mountpoint):
            continue
        try:
            disk = psutil.disk_usage(part.mountpoint)
        except OSError:
            continue
        if disk.total:
            drives.append(dict(name=part.mountpoint[:2].upper(), used_bytes=disk.used,
                               total_bytes=disk.total))
    counters = {"rx_bps": None, "tx_bps": None, "read_bps": None, "write_bps": None}
    try:
        net = psutil.net_io_counters(nowrap=False)
        if net:
            counters.update(rx_bps=net.bytes_recv, tx_bps=net.bytes_sent)
    except OSError:
        pass
    try:
        io = psutil.disk_io_counters(nowrap=False)
        if io:
            counters.update(read_bps=io.read_bytes, write_bps=io.write_bytes)
    except OSError:
        pass
    speeds = {k: rate(v, previous.get(k), elapsed) for k, v in counters.items()}
    previous.update(counters, at=now)
    return dict(sampled_at=int(time.time()), cpu_percent=cpu if 0 < elapsed <= INTERVAL * 3 else None,
                memory_used_bytes=mem.used, memory_total_bytes=mem.total,
                uptime_seconds=max(0, int(time.time() - psutil.boot_time())), drives=drives, **speeds)


def docker(*args):
    # 固定使用本机 Docker Desktop。只接收指定字段，不收集完整 inspect 输出或容器日志。
    exe = Path(os.environ["ProgramFiles"]) / "Docker/Docker/resources/bin/docker.exe"
    result = sp.run([exe, "-H", "npipe:////./pipe/dockerDesktopLinuxEngine", *args],
                    stdout=sp.PIPE, stderr=sp.DEVNULL, stdin=sp.DEVNULL,
                    creationflags=sp.CREATE_NO_WINDOW, timeout=5)
    # 选装的容器不存在时 inspect 会以非零状态返回已找到的容器。
    if not result.stdout.strip():
        raise OSError("Docker unavailable")
    return result.stdout.decode("ascii", errors="replace")


def containers():
    fmt = ('{{.Name}} {{index .Config.Labels "com.docker.compose.project"}} '
           '{{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} {{.RestartCount}}')
    records = {}
    for line in docker("inspect", "--type", "container", "--format", fmt, *NAMES).splitlines():
        parts = line.lstrip("/").split()
        if len(parts) != 5:
            continue
        key, project, name, state, restarts = parts
        if NAMES.get(key) == (project, name) and restarts.isdigit():
            records[key] = dict(name=name, state=state, restarts=int(restarts),
                                cpu_percent=None, memory_bytes=None)
    running = [key for key, row in records.items() if row["state"] == "running"]
    if running:
        stats = docker("stats", "--no-stream", "--format", "{{.Name}} {{.CPUPerc}} {{.MemUsage}}", *running)
        for line in stats.splitlines():
            parts = line.split()
            if len(parts) < 3 or parts[0] not in running:
                continue
            row = records[parts[0]]
            if re.fullmatch(r"\d+(\.\d+)?%", parts[1]):
                row["cpu_percent"] = float(parts[1][:-1])
            size = re.fullmatch(r"(\d+(?:\.\d+)?)(B|KiB|MiB|GiB|TiB)", parts[2])
            if size:
                unit = ("B", "KiB", "MiB", "GiB", "TiB").index(size[2])
                row["memory_bytes"] = round(float(size[1]) * 1024 ** unit)
    return list(records.values())


def publish(directory, data):
    content = json.dumps(data, allow_nan=False, separators=(",", ":")).encode("ascii")
    temp = directory / "next.tmp"
    temp.write_bytes(content)
    temp.replace(directory / "current.json")


def acquire(guard):
    import msvcrt
    try:
        msvcrt.locking(guard.fileno(), msvcrt.LK_NBLCK, 1)
        return True
    except PermissionError:
        return False


def running(directory):
    with (directory / "guard").open("ab") as guard:
        return not acquire(guard)


def watch(directory):
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "guard").open("ab") as guard:
        if not acquire(guard):
            return
        previous = {}
        refresh_docker = True
        rows, when = [], None

        def save():
            try:
                publish(directory, dict(host=machine, containers=rows, containers_at=when))
            except OSError:
                pass  # Windows 正在读取或暂时无法写入。下个周期覆盖，不积压。

        while not (directory / "stop").exists():
            start = time.monotonic()
            try:
                machine = host(previous)
            except (OSError, psutil.Error):
                machine = None
            # 先发布整机读数，避免 Docker 的查询延迟影响 15 秒采样间隔。
            save()
            if refresh_docker:
                try:
                    rows = containers()
                    when = int(time.time())
                except (OSError, sp.TimeoutExpired):
                    rows, when = [], None
                save()
            refresh_docker = not refresh_docker
            time.sleep(max(1, INTERVAL - (time.monotonic() - start)))


def manage(action):
    import winreg
    root = Path(__file__).resolve().parents[1]
    marker = root / ".local/compose-root"
    if marker.is_file():
        root = Path(marker.read_text(encoding="utf-8").strip()).resolve(strict=True)
    if not (root / "infra/linux/https.yaml").is_file():
        raise SystemExit("Cannot locate the Compose deployment")
    state = root / ".local/daily"
    directory = state / "host-monitor"
    directory.mkdir(parents=True, exist_ok=True)
    # 将运行副本放在部署目录，避免切换开发分支影响自启。只挂载快照目录。
    agent = state / "host-monitor-agent.py"
    stop = directory / "stop"
    command = [str(Path(sys.executable).with_name("pythonw.exe")), "-I", "-B",
               str(agent), "watch", str(directory)]
    key_name = r"Software\Microsoft\Windows\CurrentVersion\Run"
    value_name = "WenXiaoDongHostMonitor"
    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, key_name) as key:
        try:
            current = winreg.QueryValueEx(key, value_name)[0]
        except FileNotFoundError:
            current = None
        if current and str(agent) not in current:
            raise SystemExit("Autostart belongs to a different deployment")
        if action == "status":
            print("Autostart:", current == sp.list2cmdline(command), "Running:", running(directory))
            return
        if action == "install":
            sp.run([command[0], "-I", "-B", "-c", "import psutil"], check=True)
            temp = agent.with_suffix(".tmp")
            temp.write_bytes(Path(__file__).read_bytes())
        if action in ("stop", "uninstall", "install"):
            stop.touch()
            for _ in range(200):
                if not running(directory):
                    break
                time.sleep(0.1)
            else:
                raise SystemExit("Collector is still stopping")
            if action == "uninstall" and current:
                winreg.DeleteValue(key, value_name)
            if action != "install":
                return
        if action == "install":
            temp.replace(agent)
            winreg.SetValueEx(key, value_name, 0, winreg.REG_SZ, sp.list2cmdline(command))
        if not agent.exists():
            raise SystemExit("Install the collector first")
        stop.unlink(missing_ok=True)
        if not running(directory):
            sp.Popen(command, cwd=state, creationflags=sp.CREATE_NO_WINDOW,
                     stdin=sp.DEVNULL, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
            for _ in range(50):
                time.sleep(0.1)
                if running(directory):
                    return
            raise SystemExit("Collector did not start")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("action", choices=("install", "start", "stop", "status", "uninstall", "watch"))
    cli.add_argument("directory", type=Path, nargs="?")
    args = cli.parse_args()
    if args.action == "watch":
        if not args.directory:
            cli.error("watch requires a directory")
        watch(args.directory)
    else:
        manage(args.action)
