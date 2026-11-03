import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from installer import Device, Refused


class SafeUpdateTests(unittest.TestCase):
    def setUp(self):
        self.device = Device('isolated-test', 'test01')

    def test_only_enrolled_pilot_uses_version_14(self):
        pilot = Device('isolated-test', '3e02f2')
        self.assertEqual(pilot.target, 14)
        self.assertEqual(self.device.target, 13)
        self.assertNotEqual(pilot.digest, self.device.digest)

    def test_corrupt_download_never_contacts_device(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(self.device, 'adb') as adb:
            apk = Path(folder) / 'damaged.apk'
            apk.write_bytes(b'truncated')
            with self.assertRaises(Refused):
                self.device.install(apk, Path(folder))
            adb.assert_not_called()

    def test_android_rejection_is_terminal(self):
        with patch.object(self.device, 'check_artifact'), patch.object(self.device, 'ready', return_value=True), patch.object(self.device, 'inspect', return_value=(10, 'playlist')), patch.object(self.device, 'adb', return_value='Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]') as adb:
            with self.assertRaises(Refused):
                self.device.install(Path('release.apk'), Path('.'))
            adb.assert_called_once_with('install', '-r', 'release.apk', timeout=180)

    def test_same_version_and_downgrade_are_refused(self):
        for installed in (13, 14):
            with self.subTest(installed=installed), patch.object(self.device, 'check_artifact'), patch.object(self.device, 'inspect', return_value=(installed, 'playlist')), patch.object(self.device, 'adb') as adb:
                with self.assertRaises(Refused):
                    self.device.install(Path('release.apk'), Path('.'))
                adb.assert_not_called()


if __name__ == '__main__':
    unittest.main()
