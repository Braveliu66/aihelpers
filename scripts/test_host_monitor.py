import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

if __package__:
    from . import host_monitor as monitor
else:
    import host_monitor as monitor


class MonitorTests(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "win32", "Windows collector")
    def test_host_runs_without_docker_and_recovers_at_half_cadence(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            ticks = []

            def next_tick(_):
                ticks.append(json.loads((root / "current.json").read_bytes()))
                if len(ticks) == 3:
                    (root / "stop").touch()

            with patch.object(monitor.time, "sleep", side_effect=next_tick), \
                 patch.object(monitor, "host", side_effect=[{"sampled_at": n} for n in (15, 30, 45)]), \
                 patch.object(monitor, "containers", side_effect=[OSError(), [{"name": "db"}]]):
                monitor.watch(root)
            self.assertEqual([t["host"]["sampled_at"] for t in ticks], [15, 30, 45])
            self.assertEqual([t["containers"] for t in ticks], [[], [], [{"name": "db"}]])
            self.assertIsNone(ticks[0]["containers_at"])
            self.assertFalse(monitor.running(root))

    def test_counters_reset_or_sleep_is_a_gap(self):
        self.assertEqual(monitor.rate(330, 30, 15), 20)
        for previous, elapsed in ((None, 15), (500, 15), (100, 0), (100, 80)):
            self.assertIsNone(monitor.rate(330, previous, elapsed))

    def test_docker_only_includes_known_project_services(self):
        info = """/youpu-daily-appa-1 youpu-daily appa running 2
/youpu-daily-admin-1 youpu-daily admin exited 1
/youpu-daily-db-1 unrelated db running 0
/other-private-1 other private running 0"""
        stats = "youpu-daily-appa-1 132.40% 20.5MiB / 2GiB\nother-private-1 2% 1MiB / 9GiB"
        with patch.object(monitor, "docker", side_effect=[info, stats]) as cli:
            rows = monitor.containers()
        self.assertEqual(len(rows), 2)
        self.assertEqual(rows[0], dict(name="appa", state="running", cpu_percent=132.4,
                                       memory_bytes=21495808, restarts=2))
        self.assertEqual(rows[1], dict(name="admin", state="exited", cpu_percent=None,
                                       memory_bytes=None, restarts=1))
        self.assertEqual(cli.call_args.args[-1], "youpu-daily-appa-1")
        self.assertNotIn("youpu-daily-db-1", cli.call_args.args)

    def test_unavailable_counters_are_not_zero(self):
        with patch.object(monitor, "docker", side_effect=[
            "/youpu-web-student-web-1 youpu-web student-web running 0",
            "youpu-web-student-web-1 -- -- / --"
        ]):
            row = monitor.containers()[0]
        self.assertIsNone(row["cpu_percent"])
        self.assertIsNone(row["memory_bytes"])

    def test_publish_keeps_only_latest_complete_snapshot(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            monitor.publish(root, {"old": True})
            monitor.publish(root, {"host": None, "containers_at": None, "containers": []})
            self.assertEqual([f.name for f in root.iterdir()], ["current.json"])
            file = root / "current.json"
            self.assertNotIn("old", json.loads(file.read_bytes()))
            with self.assertRaises(ValueError):
                monitor.publish(root, {"cpu": float("nan")})
            self.assertEqual(json.loads(file.read_bytes())["containers"], [])


if __name__ == "__main__":
    unittest.main()
