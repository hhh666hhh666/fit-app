"""用固定时间和临时目录验证宿主状态机，不访问生产实例。"""
import copy
import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("renew", Path(__file__).with_name("server-log-renew.py"))
r = importlib.util.module_from_spec(spec)
spec.loader.exec_module(r)
NOW = 1800000000
DAY = r.DAY
FIRST = "binlog.000014"
LAST = "binlog.000015"


class Renewal(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.directory = self.root / "log-status"
        self.directory.mkdir(mode=0o700)
        self.path = self.directory / "retention"
        self.snapshot = self.root / "log-renewal.json"
        self.manual()
        (self.directory / "db-required").touch()
        self.clean(NOW)
        self.current = dict(instance="test", access="ok", limit=1024, copies="ok",
                            started=NOW-20*DAY, active=LAST, shards={
                                FIRST: [NOW-60*DAY, NOW-20*DAY, 4321],
                                LAST: [NOW-20*DAY, NOW-1, 200]})
        mock = patch.object(r, "inspect", return_value=self.current)
        self.inspect = mock.start()
        self.addCleanup(mock.stop)

    def manual(self):
        r.publish(self.path, f"recovery-v1 {NOW} {NOW+r.MONTH} 2592000 0 0 0 0 0 0\n")

    def clean(self, now):
        for name, offset in (("file", 0), ("db", 300)):
            plan = now - (now-offset) % 3600
            r.publish(self.directory / name, f"{name} {plan} {now} {now} OK 0\n")

    def check(self, code, now=NOW, mode="--cron"):
        self.assertEqual(r.run(self.root, mode, now), code)

    def enable(self):
        self.check("OK", mode="--enable")
        self.assertEqual(self.path.stat().st_mode & 0o777, 0o600)

    def test_opt_in_revocation_and_strict_input(self):
        self.check("OFF")
        manual = self.path.read_text()
        for bad in (manual+" ", manual.replace("0\n", "1\n"), manual.replace("2592000", "3600")):
            r.publish(self.path, bad)
            with self.assertRaises(r.Stop):
                r.run(self.root, "--enable", NOW)
        self.inspect.assert_not_called()
        self.manual()
        self.enable()
        self.path.unlink()
        self.check("OFF", NOW+25*DAY)
        self.assertFalse(self.path.exists())
        self.path.symlink_to(self.directory / "file")
        with self.assertRaises(r.Stop):
            r.run(self.root, "--cron", NOW)

    def test_daily_retry_boundary_and_expiry(self):
        self.enable()
        self.check("SKIP", NOW+DAY-1)
        self.inspect.assert_called_once()
        for days in (23, 24):
            now = NOW+days*DAY
            self.clean(now)
            self.check("OK", now)
            expiry = NOW+r.MONTH if days == 23 else now+r.MONTH
            self.assertEqual(int(self.path.read_text().split()[3]), expiry)
        self.inspect.side_effect = subprocess.TimeoutExpired("mysql", 3)
        self.check("RETRY", expiry)
        self.assertEqual(int(self.path.read_text().split()[3]), expiry)
        self.inspect.side_effect = None
        self.clean(expiry+3600)
        self.check("OK", expiry+3600)
        self.assertEqual(int(self.path.read_text().split()[3]), expiry+3600+r.MONTH)

    def test_cleanup_blocks_until_success(self):
        self.enable()
        self.check("CLEANUP", NOW+DAY)
        self.clean(NOW+DAY+3600)
        self.inspect.side_effect = subprocess.TimeoutExpired("mysql", 3)
        self.check("CLEANUP", NOW+DAY+3600)
        self.inspect.side_effect = None
        self.clean(NOW+DAY+7200)
        self.check("OK", NOW+DAY+7200)
        self.check("PAUSED", NOW+DAY+3601, "--pause")
        self.check("PAUSED", NOW+DAY*2)

    def test_sensitive_drift_stays_blocked_after_settings_revert(self):
        for key, code in (("access", "ACCESS"), ("copies", "COPIES"), ("instance", "INSTANCE")):
            self.manual()
            self.enable()
            self.inspect.return_value = {**self.current, key: "changed"}
            self.check(code, NOW+DAY)
            self.inspect.return_value = self.current
            self.clean(NOW+2*DAY)
            self.check(code, NOW+2*DAY)
            self.clean(NOW)

    def test_wait_is_not_reset_and_successful_purge_is_accepted(self):
        self.enable()
        previous = copy.deepcopy(self.current)
        self.clean(NOW+24*DAY)
        self.check("OK", NOW+24*DAY)
        self.current["started"] = NOW+24*DAY+1
        self.check("PURGE", NOW+25*DAY)
        del self.current["shards"][FIRST]
        r.compare(self.current, previous, NOW+25*DAY)
        self.check("PURGE", NOW+26*DAY)

    def test_first_overdue_or_missing_inventory_blocks(self):
        self.current["shards"][FIRST][1] = NOW-31*DAY
        self.check("PURGE", mode="--enable")
        self.manual()
        self.current["shards"][FIRST][1] = NOW-29*DAY
        self.enable()
        (self.root / "log-renewal.json").unlink()
        self.check("EVIDENCE", NOW+DAY)

    def test_backwards_clock_and_rotation_after_deadline(self):
        self.enable()
        self.check("EVIDENCE", NOW-1)
        self.manual()
        self.enable()
        self.current["active"] = "binlog.000016"
        self.current["shards"]["binlog.000016"] = [NOW+12*DAY, NOW+12*DAY, 42]
        self.check("PURGE", NOW+12*DAY)

    def test_revoke_during_scan_never_recreates_proof(self):
        self.enable()
        self.clean(NOW+DAY)
        before = self.snapshot.read_bytes()
        self.inspect.side_effect = lambda now: (self.path.unlink(), self.current)[1]
        with self.assertRaises(FileNotFoundError):
            r.run(self.root, "--cron", NOW+DAY)
        self.assertFalse(self.path.exists())
        self.assertEqual(self.snapshot.read_bytes(), before)

    def test_replacement_during_scan_keeps_old_inventory(self):
        self.enable()
        before = self.snapshot.read_bytes()
        self.clean(NOW+DAY)
        self.inspect.side_effect = lambda now: (self.manual(), self.current)[1]
        with self.assertRaisesRegex(r.Stop, "EVIDENCE"):
            r.run(self.root, "--cron", NOW+DAY)
        self.assertEqual(self.snapshot.read_bytes(), before)
        self.assertTrue(self.path.read_text().startswith("recovery-v1 "))

    def test_failed_proof_publish_preserves_previous_pair_and_allows_retry(self):
        self.enable()
        before = self.snapshot.read_bytes(), self.path.read_bytes()
        self.clean(NOW+DAY)
        publish = r.publish

        def fail_proof(path, data):
            if path == self.path:
                raise OSError("write failed")
            publish(path, data)

        with patch.object(r, "publish", side_effect=fail_proof), self.assertRaises(OSError):
            r.run(self.root, "--cron", NOW+DAY)
        self.assertEqual((self.snapshot.read_bytes(), self.path.read_bytes()), before)
        self.check("OK", NOW+DAY)

    def test_dangling_link_is_not_an_opt_out(self):
        self.path.unlink()
        self.path.symlink_to(self.root / "missing")
        with self.assertRaisesRegex(r.Stop, "EVIDENCE"):
            r.run(self.root, "--cron", NOW)

    def test_pause_is_success_only_for_explicit_pause_command(self):
        self.enable()
        for mode, expected in (("--pause", 0), ("--cron", 1)):
            with (patch.object(r, "ROOT", self.root),
                  patch.object(r.sys, "argv", ["renew", mode]),
                  patch.object(r, "open", return_value=tempfile.TemporaryFile(), create=True)):
                self.assertEqual(r.main(), expected)
        self.assertTrue(self.path.read_text().endswith(" PAUSED\n"))


if __name__ == "__main__":
    unittest.main()
