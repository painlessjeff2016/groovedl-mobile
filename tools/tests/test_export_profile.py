import json
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / 'export_profile.py'

class ExportTests(unittest.TestCase):
    def test_private_export_and_no_overwrite(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'providers.json').write_text(json.dumps({'providers': [{'name': 'Tido', 'base_url': 'https://addon.example/config', 'enabled': True, 'settings': {'quality': 'LOSSLESS'}}]}))
            (root / 'eclipse-session.json').write_text(json.dumps({'token': 'fixture-secret-token'}))
            output = root / 'setup.json'
            command = [sys.executable, str(SCRIPT), '--config-dir', str(root), '--output', str(output)]
            result = subprocess.run(command, capture_output=True, text=True)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertNotIn('fixture-secret-token', result.stdout + result.stderr)
            self.assertEqual(0o600, stat.S_IMODE(output.stat().st_mode))
            data = output.read_bytes()
            self.assertEqual('fixture-secret-token', json.loads(data)['accountToken'])
            self.assertNotEqual(0, subprocess.run(command, capture_output=True).returncode)
            self.assertEqual(data, output.read_bytes())

    def test_invalid_provider_never_creates_file(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'providers.json').write_text(json.dumps({'providers': [{'name': 'Tido', 'base_url': 'http://unsafe.example'}]}))
            (root / 'eclipse-session.json').write_text(json.dumps({'token': 'fixture-secret-token'}))
            output = root / 'setup.json'
            result = subprocess.run([sys.executable, str(SCRIPT), '--config-dir', str(root), '--output', str(output)], capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode)
            self.assertFalse(output.exists())
            self.assertNotIn('fixture-secret-token', result.stdout + result.stderr)

if __name__ == '__main__':
    unittest.main()
