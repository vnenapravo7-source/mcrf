"""Safety regression checks; no SDK, compiler or network is started."""
import unittest
from pathlib import Path
import tempfile
from unittest.mock import patch
import storage_guard as guard


class StorageGuardTests(unittest.TestCase):
    def test_211_exception_is_explicit_scoped_and_keeps_default_limits(self):
        with patch.dict(guard.os.environ,{'MCRF_ANDROID_RELEASE_211_TEMP_STORAGE':'1'}):
            self.assertEqual(guard.operation_limits(),(48_000_000_000,12_000_000_000,60_000_000_000))
        with patch.dict(guard.os.environ,{'MCRF_ANDROID_RELEASE_211_TEMP_STORAGE':'0'}):
            self.assertEqual(guard.operation_limits(),(30_000_000_000,10_000_000_000))
    def setUp(self):
        scratch='D:/MCRF/Work' if guard.sys.platform=='win32' else None
        temporary=tempfile.TemporaryDirectory(prefix='storage-guard-tests-',dir=scratch)
        self.addCleanup(temporary.cleanup)
        isolated=patch.object(guard,'MAINTENANCE_LOCK',Path(temporary.name)/'maintenance.lock')
        isolated.start();self.addCleanup(isolated.stop)

    @unittest.skipUnless(guard.sys.platform=='win32','Windows maintenance lock')
    @patch.object(guard,'measure')
    def test_build_refused_during_storage_maintenance(self,meter):
        with guard.maintenance_lease():
            with self.assertRaisesRegex(RuntimeError,'maintenance'):guard.check()
        meter.assert_not_called()
        guard.assert_no_maintenance()

    @unittest.skipUnless(guard.sys.platform=='win32','NTFS allocation check')
    def test_file_scope_and_parent_scope_count_the_same_file_once(self):
        scratch=Path('D:/MCRF/Work')
        with tempfile.TemporaryDirectory(prefix='storage-meter-regression-',dir=scratch) as root:
            folder=Path(root)
            archive=folder/'toolchain.tar.gz'
            archive.write_bytes(bytes(range(256))*32)
            allocated=guard.measure([archive])
            self.assertGreater(allocated,0)
            self.assertEqual(guard.measure([archive,archive]),allocated)
            self.assertEqual(guard.measure([folder,archive]),allocated)
            self.assertEqual(guard.measure([archive,folder]),allocated)

    def test_reserved_peak_counts(self):
        self.assertTrue(guard.decision(28_000_000_000,2_000_000_000,30_000_000_000))
        self.assertFalse(guard.decision(28_000_000_001,2_000_000_000,30_000_000_000))

    def test_negative_budget_rejected(self):
        with self.assertRaises(ValueError):guard.decision(0,-1,30_000_000_000)

    @patch.object(guard.sys,'platform','win32')
    @patch.object(guard,'measure',return_value=10_000_000_001)
    def test_c_overflow_stops_before_d_scan(self,meter):
        with self.assertRaisesRegex(RuntimeError,'C:'):guard.check()
        self.assertEqual(meter.call_count,1)

    @patch.object(guard.sys,'platform','win32')
    @patch.object(guard,'android_d_roots',return_value=[])
    @patch.object(guard,'measure',side_effect=[1_000_000_000,29_000_000_000])
    def test_d_overflow_includes_reserved_growth(self,meter,roots):
        with self.assertRaisesRegex(RuntimeError,'D:'):guard.check()

    @patch.object(guard.sys,'platform','win32')
    @patch.object(guard,'android_d_roots',return_value=[])
    @patch.object(guard,'measure',side_effect=[9_500_000_000,28_500_000_000])
    def test_release_allowance_keeps_permanent_caps_and_counts_full_reserve(self,meter,roots):
        result=guard.check(8_000_000_000,3_000_000_000,40_000_000_000,20_000_000_000)
        self.assertEqual((result['temporaryD'],result['temporaryC']),(40_000_000_000,20_000_000_000))
        self.assertEqual((result['permanentD'],result['permanentC']),(15_000_000_000,5_000_000_000))

    @patch.object(guard.sys,'platform','win32')
    @patch.object(guard,'android_d_roots',return_value=[])
    @patch.object(guard,'measure',side_effect=[16_000_000_000,38_000_000_000])
    def test_release_allowance_rejects_combined_peak_within_each_drive_cap(self,meter,roots):
        with self.assertRaisesRegex(RuntimeError,r'C\+D:'):
            guard.check(1_000_000_000,500_000_000,40_000_000_000,20_000_000_000,55_000_000_000)

    @patch.object(guard.sys,'platform','win32')
    @patch.object(guard,'measure',side_effect=OSError('unreadable'))
    def test_unreadable_storage_cannot_pass(self,meter):
        with self.assertRaises(OSError):guard.check()

    @patch.object(guard.sys,'platform','linux')
    @patch.object(guard,'measure')
    def test_cloud_linux_does_not_use_windows_drive_policy(self,meter):
        guard.check();meter.assert_not_called()


if __name__=='__main__':unittest.main()
