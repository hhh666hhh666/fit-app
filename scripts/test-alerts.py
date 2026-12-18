"""隔离宿主信号与 SMTP 模拟测试。"""
import importlib.util
import json
import ssl
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("alerts", Path(__file__).with_name("server-alerts.py"))
alerts = importlib.util.module_from_spec(spec)
spec.loader.exec_module(alerts)


class Tests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = alerts.ROOT = Path(tmp.name)
        alerts.STATUS = self.root / "log-status"
        alerts.STATUS.mkdir()
        alerts.CONFIG = self.root / "mail"
        alerts.STATE = self.root / "state"
        self.health = self.root / "log-health"
        self.health.mkdir()
        self.now = 1800000000
        self.c = dict(environment="test", enabled=True, authorized=True, host="mail.invalid",
                      sender="sender@example.invalid", recipient="admin@example.invalid",
                      username="fixture", password="synthetic")
        alerts.atomic(alerts.CONFIG, json.dumps(self.c))

    def test_disk_thresholds(self):
        self.assertTrue(alerts.disk_signal((2 << 30) - 1))
        self.assertIsNone(alerts.disk_signal(2 << 30))
        self.assertFalse(alerts.disk_signal(2304 << 20))

    def test_maintenance_and_heartbeat(self):
        now = self.now
        state = {}
        marker = alerts.STATUS / "maintenance"
        alerts.atomic(marker, f"{now} {now+120}")
        with patch.object(alerts, "container", return_value=("exited", "none", 1)):
            self.assertIsNone(alerts.collect(now, state)["service"])
            self.assertTrue(alerts.collect(now+120, state)["service"])
        marker.unlink()
        with patch.object(alerts, "container", side_effect=OSError):
            self.assertTrue(alerts.collect(now, state)["monitor"])
        with patch.object(alerts, "container", return_value=("running", "healthy", 1000)):
            path = self.health / "sample"
            for stamp, generation in [(now-91, 2000), (now, 999), (now+1, 2000)]:
                alerts.atomic(path, f"{stamp} {generation} dev 10 FAILED")
                result = alerts.collect(now, state)
                self.assertTrue(result["monitor"])
                self.assertIsNone(result["database"])
            alerts.atomic(path, f"{now} 2000 dev 10 FAILED")
            result = alerts.collect(now, state)
            self.assertTrue(result["database"] and result["errors"])
            self.assertFalse(result["service"])
            self.assertIsNone(alerts.collect(now, state)["database"])
            path.unlink()
            path.symlink_to(alerts.CONFIG)
            self.assertTrue(alerts.collect(now, state)["monitor"])

    def test_jobs(self):
        for name in ("db", "file", "backup"):
            due, limit = alerts.recent(self.now, name)
            self.assertIsNone(alerts.job(due, name))
            self.assertTrue(alerts.job(due + limit, name))
            for code in ("FAILED", "OK"):
                alerts.atomic(alerts.STATUS / name, f"{name} {due} {due} {due} {code} 0")
                self.assertEqual(alerts.job(due, name), code != "OK")

    def test_disabled_db_is_neither_failure_nor_recovery_before_migration(self):
        due, limit = alerts.recent(self.now, "db")
        now = due + limit
        path = alerts.STATUS / "db"
        for last, count in [(due, 0), (0, 1)]:
            alerts.atomic(path, f"db {due} {due} {last} DISABLED {count}")
            self.assertTrue(alerts.job(now, "db"))
        alerts.atomic(path, f"db {due} {due} 0 DISABLED 0")
        self.assertIsNone(alerts.job(now, "db"))
        marker = alerts.STATUS / "db-required"
        marker.touch()
        self.assertTrue(alerts.job(now, "db"))
        marker.unlink()
        marker.symlink_to(self.root / "missing")
        self.assertTrue(alerts.job(now, "db"))

    def test_smtp_timeout_preserves_all_counters_and_releases_lock(self):
        signals = {"disk": True, "file": True, "database": True}
        with patch.object(alerts, "collect", return_value=signals), \
                patch.object(alerts, "ROUND_SECONDS", 0.2), \
                patch.object(alerts, "notify", side_effect=lambda *_: alerts.time.sleep(5)) as notify:
            alerts.main()
            self.assertEqual(notify.call_count, 1)
            state = json.loads(alerts.STATE.read_text())
            self.assertEqual(state["send_failures"], 1)
            self.assertEqual([item["bad"] for item in state["events"].values()], [1, 1, 1])
            with patch.object(alerts.time, "time", return_value=(state["minute"] + 1) * 60), \
                    patch.object(alerts, "notify", return_value=True):
                alerts.main()
            state = json.loads(alerts.STATE.read_text())
            self.assertEqual([item["bad"] for item in state["events"].values()], [2, 2, 2])

    def test_windows(self):
        item = {}
        for i in range(7):
            outcome = alerts.advance(item, "errors", i == 0, self.now + 60*i, 1)
            if i == 0:
                self.assertEqual(outcome, "fault")
                item["sent"] = self.now
            else:
                self.assertEqual(outcome, "recovery" if i == 6 else None)

    def test_persistence_and_recovery(self):
        state = {}
        samples = [True, True, None, True, True, True, True, False, False, False]
        with patch.object(alerts, "collect", side_effect=[{"database": v} for v in samples]), \
                patch.object(alerts, "notify", return_value=True) as notify:
            for i in range(len(samples)):
                alerts.tick(self.now + 60*i, self.c, state)
                state = json.loads(alerts.read(alerts.STATE, 4096, True))
                self.assertEqual(notify.call_count, int(i >= 5) + int(i >= 8))
            self.assertTrue(notify.call_args.args[-1])

    @patch("time.sleep")
    @patch("smtplib.SMTP_SSL")
    def test_tls_and_revocation(self, smtp, sleep):
        def send():
            return alerts.notify(self.c, "disk", "dev", self.now, self.now, False)
        self.assertTrue(send())
        self.assertEqual(smtp.call_args.kwargs["context"].verify_mode, ssl.CERT_REQUIRED)
        message = smtp.return_value.__enter__.return_value.send_message.call_args.args[0]
        self.assertEqual(message["To"], self.c["recipient"])
        self.assertNotIn("synthetic", str(message))
        smtp.reset_mock()
        smtp.side_effect = TimeoutError()
        self.assertFalse(send())
        self.assertEqual(smtp.call_count, 3)
        smtp.reset_mock()
        sleep.side_effect = lambda _: alerts.CONFIG.unlink()
        self.assertFalse(send())
        self.assertFalse(send())
        self.assertEqual(smtp.call_count, 1)


if __name__ == "__main__":
    unittest.main()
