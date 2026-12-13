"""只使用临时目录。Linux 下同时核验 /proc 中的真实句柄。"""
import argparse
import gzip
import importlib.util
import json
import sys
import tempfile
import unittest
from unittest.mock import patch
import os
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

    @unittest.skipUnless(sys.platform == "linux", "Linux O_NOFOLLOW")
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

    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_restore_isolates_reused_user_and_keeps_original_expiry(self):
        # 恢复前后复用账号编号和操作编号，只有请求编号能区分两次访问。
        with gzip.open(self.first, "wb") as out:
            out.write(self.row("2026-12-13T23:55Z", 7))
        self.second.write_bytes(self.row("2026-12-14T00:00Z", 7))
        self.assertEqual(2, len(self.scan()[0]))
        temp = self.folder / "error-2026-12-13.0.log.42.tmp"
        temp.write_bytes(b"partial")
        old = self.folder.rename(logs.ROOT / "isolated-20261214000100")
        self.assertEqual([], self.scan()[0])
        self.folder.mkdir(mode=0o700)
        self.assertEqual(([], "无匹配"), self.scan())

        restored = json.loads(self.row("2026-12-14T00:02Z", 7))
        restored["traceId"] = "c" * 32
        self.second.write_text(json.dumps(restored) + "\n", encoding="utf-8")
        for operation, user in ((self.args.operation, None), (None, 7)):
            with patch.object(self.args, "operation", operation):
                hits, status = logs.scan(self.args, *self.window, user)
                self.assertFalse(status)
                self.assertEqual([restored["traceId"]], [hit["traceId"] for hit in hits])
                self.assertNotIn("userId", hits[0])
        with patch.object(self.args, "operation", None), patch.object(self.args, "trace", "b" * 32):
            self.assertEqual(([], "无匹配"), self.scan())

        # 隔离不重置留期。写入日相同的两份记录一起到期。
        logs.now = lambda: logs.instant("2026-12-25T23:59:59Z")
        logs.clean()
        self.assertEqual({self.first.name, self.second.name, temp.name}, {f.name for f in old.iterdir()})
        logs.now = lambda: logs.instant("2026-12-26T00:00Z")
        logs.clean()
        self.assertEqual([old / self.second.name], list(old.iterdir()))
        self.assertEqual(1, len(self.scan()[0]))
        logs.now = lambda: logs.instant("2026-12-27T00:00Z")
        self.assertEqual(([], "已过期"), self.scan())
        logs.clean()
        self.assertEqual([], list(old.iterdir()))
        self.assertEqual([], list(self.folder.iterdir()))

    def test_old_runtime_stops_before_clean(self):
        with patch.object(sys, "version_info", (3, 6, 8)), patch.object(sys, "argv", ["logs", "clean"]), \
                patch.object(logs, "clean") as clean:
            with self.assertRaisesRegex(SystemExit, "Python 3.11"):
                logs.main()
            clean.assert_not_called()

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


    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_active_file_growth_and_probe_race_do_not_invalidate_removal(self):
        expired = self.folder / "access-2026-12-01.0.log"
        expired.write_bytes(b"old")
        self.second.write_bytes(b"active")
        probe = self.folder / "probe-11.tmp"
        probe.touch()
        unlink = Path.unlink

        def concurrent_write(path):
            if path == expired:
                with self.second.open("ab") as active:
                    active.write(b"x" * 8192)
                unlink(probe)
            unlink(path)

        with patch.object(Path, "unlink", concurrent_write):
            logs.clean()
        self.assertFalse(expired.exists())
        self.assertGreater(self.second.stat().st_size, 8192)

    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_crash_temps_and_archive_restart(self):
        probe = self.folder / "probe-1.tmp"
        probe.touch()
        os.utime(probe, (1, 1))
        fresh = self.folder / "probe-2.tmp"
        fresh.touch()
        plain = self.first.with_suffix("")
        record = self.row("2026-12-13T23:55Z", 7)
        plain.write_bytes(record)
        temp = self.folder / (plain.name + ".0.tmp")
        temp.write_bytes(b"partial")
        with probe.open("rb"):
            with self.assertRaisesRegex(OSError, "busy"):
                logs.clean()
        self.assertTrue(probe.exists())
        with patch.object(logs.shutil, "copyfileobj", side_effect=OSError("interrupted")):
            with self.assertRaisesRegex(OSError, "interrupted"):
                logs.clean()
        self.assertFalse(probe.exists())
        self.assertTrue(fresh.exists())
        self.assertFalse(temp.exists())
        self.assertEqual(plain.read_bytes(), record)
        logs.clean()
        self.assertEqual(gzip.decompress(self.first.read_bytes()), record)
        # 模拟 rename 已完成但原件尚未移除。
        plain.write_bytes(record)
        logs.clean()
        self.assertFalse(plain.exists())
        self.assertEqual(gzip.decompress(self.first.read_bytes()), record)

    @unittest.skipUnless(sys.platform == "linux", "Linux O_NOFOLLOW")
    def test_operation_rechecks_only_intersecting_buckets(self):
        self.window = logs.window("2026-12-13T23:55Z", "2026-12-14T00:00Z")
        self.first.write_bytes(gzip.compress(self.row("2026-12-13T23:59Z", 7)))
        self.second.touch()
        original = logs.open_regular

        def change_today(path):
            self.second.write_bytes(b"new log")
            return original(path)

        with patch.object(logs, "open_regular", side_effect=change_today):
            hits, status = self.scan()
        self.assertEqual(1, len(hits))
        self.assertFalse(status)

        def add_shard(path):
            (self.folder / "access-2026-12-13.1.log").touch()
            return original(path)

        with patch.object(logs, "open_regular", side_effect=add_shard):
            hits, status = self.scan()
        self.assertFalse(hits)
        self.assertIn("完整请求编号", status)

    @unittest.skipUnless(sys.platform == "linux", "Linux O_NOFOLLOW")
    def test_truncated_gzip_preserves_rows_but_never_proves_identity(self):
        self.first.write_bytes(gzip.compress(self.row("2026-12-13T23:59Z", 7))[:-4])
        self.second.write_bytes(self.row("2026-12-14T00:02Z", 7))
        hits, status = self.scan()
        self.assertFalse(hits)
        self.assertIn("完整请求编号", status)
        self.args.operation = None
        hits, status = self.scan()
        self.assertEqual(2, len(hits))
        self.assertIn("损坏或截断", status)
        self.assertIn("续查", status)
        self.assertNotIn("userId", str(hits))


if __name__ == "__main__":
    unittest.main()
