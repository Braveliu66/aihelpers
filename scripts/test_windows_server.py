import io
import runpy
import sys
import unittest
from pathlib import Path


@unittest.skipUnless(sys.platform == "win32", "Windows supervisor")
class SupervisorLogTest(unittest.TestCase):
    def test_capture_bounds_reads_and_skips_only_the_long_line_tail(self):
        capture = runpy.run_path(str(Path(__file__).with_name("windows-server.py")))["capture_api"]

        class Pipe(io.BytesIO):
            def readline(self, size=-1):
                if not 0 < size <= 8192:
                    raise AssertionError("unbounded log read")
                return super().readline(size)

        data = b"a" * 8192 + b"\n" + b"b" * 65536 + b"omitted\r\n\xff\nlast"
        with self.assertLogs(level="INFO") as logs:
            capture(Pipe(data))
        self.assertEqual([r.getMessage() for r in logs.records], ["a" * 512, "b" * 512, "\ufffd", "last"])


if __name__ == "__main__":
    unittest.main()
