import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('publish_build', Path(__file__).parents[1] / 'publish_build.py')
publish = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publish)


class PublishBuildTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.apk = Path(self.temp.name) / 'fixture.apk'
        self.apk.write_bytes(b'Synthetic APK fixture')
        self.badging = "package: name='org.groovedl.android' versionCode='7' versionName='0.1.0-alpha7'"
        self.certificate = 'Signer #1 certificate SHA-256 digest: ' + 'ab' * 32

    def test_public_manifest_has_canonical_version_size_and_digest(self):
        tag, name, manifest, key = publish.metadata(self.badging, self.certificate, self.apk, 'Fixture notes', True)
        self.assertEqual(tag, 'v0.1.0-alpha7')
        self.assertEqual(manifest['versionCode'], 7)
        self.assertEqual(manifest['size'], self.apk.stat().st_size)
        self.assertEqual(manifest['sha256'], publish.hashlib.sha256(self.apk.read_bytes()).hexdigest())
        self.assertTrue(manifest['url'].endswith('/' + name))
        self.assertEqual(key, 'ab' * 32)
        self.assertTrue(manifest['preview'])

    def test_wrong_app_and_unsafe_versions_are_rejected(self):
        for badging in [self.badging.replace('org.groovedl.android', 'some.other.app'), self.badging.replace('0.1.0-alpha7', '../unsafe')]:
            with self.assertRaises(ValueError):
                publish.metadata(badging, self.certificate, self.apk, '', True)

    def test_missing_verified_signer_is_rejected(self):
        with self.assertRaises(ValueError):
            publish.metadata(self.badging, '', self.apk, '', True)
