"""H2 startup checks use a simulated clock and process. No container or device needed."""
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, call, patch

from runtime import Container


class NetworkNamespaceTest(unittest.TestCase):
    def setUp(self):
        self.process = Container.__new__(Container)
        self.process.pid = 42
        self.process.alive = Mock(return_value=True)
        self.clock = self.enterContext(patch("runtime.time"))
        self.clock.monotonic.return_value = 1
        self.stat = self.enterContext(patch("runtime.os")).stat
        self.host = SimpleNamespace(st_ino=1)
        self.guest = SimpleNamespace(st_ino=2)

    def test_wait_for_same_process(self):
        self.stat.side_effect = [PermissionError(), self.guest, self.host]
        self.assertEqual(self.process._network_namespace(12), 2)
        guest = call("/proc/42/ns/net")
        self.assertEqual(self.stat.call_args_list, [guest, guest, call("/proc/self/ns/net")])

    def test_permission_denied_until_startup_deadline(self):
        self.clock.monotonic.side_effect = [1, 11, 12]
        self.stat.side_effect = PermissionError()
        with self.assertRaisesRegex(RuntimeError, "未能确认"):
            self.process._network_namespace(12)
        self.assertEqual(self.stat.call_count, 2)

    def test_process_exits_during_retry_or_read(self):
        self.process.alive.side_effect = [True, False]
        self.stat.side_effect = PermissionError()
        with self.assertRaisesRegex(RuntimeError, "未能确认"):
            self.process._network_namespace(12)
        self.assertEqual(self.stat.call_count, 1)
        self.process.alive.side_effect = [True, False]
        self.stat.side_effect = [self.guest, self.host]
        with self.assertRaisesRegex(RuntimeError, "进程已变动"):
            self.process._network_namespace(12)

    def test_other_failures_never_retry(self):
        self.stat.side_effect = FileNotFoundError()
        with self.assertRaises(FileNotFoundError):
            self.process._network_namespace(12)
        self.stat.side_effect = [self.guest, PermissionError()]
        with self.assertRaises(PermissionError):
            self.process._network_namespace(12)
        self.stat.side_effect = [self.host, self.host]
        with self.assertRaisesRegex(RuntimeError, "共享网络"):
            self.process._network_namespace(12)
        self.clock.sleep.assert_not_called()


if __name__ == "__main__":
    unittest.main()
