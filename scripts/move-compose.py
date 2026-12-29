"""Cold transfer of the default youpu-daily stack between trusted Windows PCs."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess as sp

ROOT = Path(__file__).resolve().parents[1]
STATE = ROOT / ".local/daily"
MARKER = STATE.parent / "compose-root"
FILES = """database relay payload task cloudflare.pem origin/ca.pem origin/key.pem
origin/server.pem admin/master admin/key.pem admin/server.pem admin/monitor-password
admin/scrape admin/web.yml""".split()


def output(*args):
    return sp.check_output(args, cwd=ROOT).decode("utf8").strip()


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def config():
    require(output("docker", "info", "--format", "{{.OSType}}/{{.Architecture}}")
            == "linux/x86_64", "Use local Docker Desktop Linux x86_64.")
    require(not output("git", "status", "--porcelain", "--untracked-files=no"),
            "Use a clean deployment checkout.")
    cfg = json.loads(output("docker", "compose", "-p", "youpu-daily", "-f",
                            "infra/linux/https.yaml", "--profile", "admin", "config",
                            "--format", "json"))
    services = cfg["services"]
    volumes = {key: spec["name"] for key, spec in cfg["volumes"].items()}
    require(all(v == "youpu-daily-" + k for k, v in volumes.items())
            and Path(cfg["secrets"]["database"]["file"]) == STATE / "database"
            and services["db"]["environment"]["POSTGRES_DB"] == "youpu_campus"
            and services["appa"]["environment"]["YOUPU_STUDENT_TEAMS"] == "0",
            "Non-default deployment. Review paths and settings before moving.")
    return volumes, sorted({s["image"] for s in services.values()}), services["appa"]["image"]


def checksum(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def transfer(volume, image, archive, restore):
    # Pipe tar as bytes, preserving Linux permissions and numeric user IDs.
    mount = f"type=volume,src={volume},dst=/data"
    with archive.open("rb" if restore else "xb") as stream:
        sp.run(["docker", "run", "--rm", "-i", "--pull", "never", "--network", "none",
                "--user", "0:0", "--mount", mount if restore else mount + ",readonly",
                "--entrypoint", "tar", image, "--numeric-owner", "-C", "/data",
                *(["-xpf", "-"] if restore else ["-cpf", "-", "."])],
               stdin=stream if restore else sp.DEVNULL, stdout=None if restore else stream,
               check=True)


def private_dir(path):
    path.mkdir(parents=True)
    sid = sp.check_output(["whoami", "/user", "/fo", "csv", "/nh"]).decode(
        "ascii", "ignore").strip().split(",")[-1].strip('"')
    sp.run(["icacls", str(path), "/inheritance:r", "/grant:r",
            f"*{sid}:(OI)(CI)F", "*S-1-5-18:(OI)(CI)F"], check=True, stdout=sp.DEVNULL)


def copy_state(source, dest):
    for name in FILES:
        (dest / name).parent.mkdir(exist_ok=True)
        shutil.copyfile(source / name, dest / name)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("action", choices=["check", "export", "restore"])
    cli.add_argument("directory", nargs="?", type=Path)
    args = cli.parse_args()
    volumes, images, image = config()
    revision = output("git", "rev-parse", "HEAD")
    existing = set(output("docker", "volume", "ls", "-q").splitlines())
    project = "label=com.docker.compose.project=youpu-daily"
    if args.action != "restore":
        require(Path(MARKER.read_text("utf8").strip()) == ROOT, "Use the live checkout.")
        require(all((STATE / name).stat().st_size for name in FILES), "Empty state file.")
        require(set(volumes.values()) <= existing, "Missing volume.")
        output("docker", "image", "inspect", "--format", "{{.Id}}", *images)
        print(f"Source ready: {revision}, {len(volumes)} volumes, {len(images)} images.")
        if args.action == "check":
            return
    require(args.directory, "Supply an encrypted transfer directory.")
    kit = args.directory.resolve()
    require(not kit.is_relative_to(ROOT), "Store backups outside the repository.")
    files = ["revision.txt", "images.tar", *[f"{v}.tar" for v in volumes],
             *["state/" + name for name in FILES]]
    if args.action == "export":
        require(not output("docker", "ps", "-q", "--filter", project),
                "Stop the entire stack before exporting.")
        for name in ("db", "relay"):
            require(output("docker", "inspect", "--format", "{{.State.Status}}/{{.State.ExitCode}}",
                           f"youpu-daily-{name}-1") == "exited/0", "Database did not stop cleanly.")
        for volume in volumes.values():
            require(not output("docker", "ps", "-q", "--filter", "volume=" + volume),
                    "Volume still in use: " + volume)
        kit.mkdir()
        (kit / "revision.txt").write_text(revision, encoding="ascii")
        (kit / "state").mkdir()
        copy_state(STATE, kit / "state")
        sp.run(["docker", "image", "save", "-o", str(kit / "images.tar"), *images], check=True)
        for name, volume in volumes.items():
            transfer(volume, image, kit / f"{name}.tar", False)
        hashes = {name: checksum(kit / name) for name in files}
        (kit / "sha256.json").write_text(json.dumps(hashes, indent=2), encoding="utf8")
        print("Export complete. Keep the old stack stopped.")
    else:
        require(not (STATE.exists() or MARKER.exists() or existing.intersection(volumes.values())
                     or output("docker", "ps", "-aq", "--filter", project)),
                "Destination already in use. Nothing overwritten.")
        hashes = json.loads((kit / "sha256.json").read_text("utf8"))
        require(set(hashes) == set(files) and all(checksum(kit / n) == hashes[n] for n in files),
                "Backup incomplete or damaged.")
        require((kit / "revision.txt").read_text("ascii") == revision, "Checkout revision.txt first.")
        for tag in images:
            require(not output("docker", "image", "ls", "-q", tag), "Image tag exists: " + tag)
        sp.run(["docker", "image", "load", "-i", str(kit / "images.tar")], check=True)
        output("docker", "image", "inspect", "--format", "{{.Id}}", *images)
        private_dir(STATE)
        copy_state(kit / "state", STATE)
        for name, volume in volumes.items():
            output("docker", "volume", "create", volume)
            transfer(volume, image, kit / f"{name}.tar", True)
        MARKER.write_text(str(ROOT), encoding="utf8")
        print("Restore complete. Verify appa before configuring the tunnel.")


if __name__ == "__main__":
    main()
