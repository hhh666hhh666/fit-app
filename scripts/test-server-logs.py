"""只使用临时目录。Linux 下同时核验 /proc 中的真实句柄。"""
import argparse
import gzip
import importlib.util
import json
import sys
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("logs", Path(__file__).with_name("server-logs.py"))
logs = importlib.util.module_from_spec(spec)
spec.loader.exec_module(logs)


class LogTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        logs.ROOT = Path(temp.name).resolve()
        logs.now = lambda: logs.instant("2026-12-14T00:10+00:00")
        self.folder = logs.ROOT / "current"
        self.folder.mkdir()
        self.args = argparse.Namespace(category="access", trace=None, error=None, operation="a" * 32)
        self.window = logs.window("2026-12-14T07:55", "2026-12-14T08:05")
        self.first = self.folder / "access-2026-12-13.0.log.gz"
        self.second = self.folder / "access-2026-12-14.0.log"

    def row(self, stamp, user):
        return (json.dumps(dict(time=stamp, type="access", schemaVersion=1, userId=user,
                                traceId="b" * 32, operationId=self.args.operation)) + "\n").encode()

    def scan(self):
        return logs.scan(self.args, *self.window, None)

    def test_cross_day_conflict_partial_and_missing(self):
        with gzip.open(self.first, "wb") as out:
            out.write(self.row("2026-12-13T23:55Z", 7))
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 8))
        self.assertEqual(([], "多主体冲突"), self.scan())
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 7) + self.row("2026-12-14T00:05Z", 8))
        hits, status = self.scan()
        self.assertEqual(2, len(hits))
        self.assertNotIn("userId", str(hits))
        self.assertFalse(status)
        self.second.write_bytes(b'{"incomplete"')
        self.assertIn("完整请求编号", self.scan()[1])
        self.second.write_bytes(self.row("2026-12-14T00:00Z", None))
        self.assertIn("身份缺失", self.scan()[1])
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 7) * 100)
        self.assertIn("截断", self.scan()[1])

    def test_limits(self):
        with self.assertRaises(ValueError):
            logs.window("2026-12-13T07:55", "2026-12-14T08:05")
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 8))
        logs.now = lambda: logs.instant("2026-12-27T00:00Z")
        self.assertEqual(([], "已过期"), self.scan())

    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_held_inode_and_isolated_directory(self):
        old = logs.ROOT / "isolated-20261213000000"
        old.mkdir()
        file = old / "access-2026-12-01.0.log"
        file.write_bytes(b"synthetic")
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 7))
        with file.open("rb"):
            with self.assertRaisesRegex(OSError, "busy"):
                logs.clean()
            self.assertTrue(file.exists())
        old_day = self.folder / "access-2026-12-13.0.log"
        record = self.row("2026-12-13T23:55Z", 7)
        old_day.write_bytes(record)
        logs.clean()
        self.assertFalse(old_day.exists())
        self.assertEqual(gzip.decompress(self.first.read_bytes()), record)
        self.assertFalse(file.exists())
        self.assertTrue(self.second.exists())
        file.symlink_to(self.second)
        with self.assertRaises(OSError):
            logs.clean()
        self.assertTrue(self.second.exists())


if __name__ == "__main__":
    unittest.main()
