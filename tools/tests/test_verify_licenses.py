import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class LicenseVersionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.version = '3.0.0-rc.1'
        self.code = 957
        self.manifest = dict(versionName=self.version, versionCode=self.code,
                             license_texts={}, components=[], native_and_model_notices=[])
        (self.root / 'licenses').mkdir()
        (self.root / 'licenses/manifest.json').write_text(json.dumps(self.manifest))
        runtime = self.root / 'app/src/main/assets/licenses'
        runtime.mkdir(parents=True)
        (runtime / 'manifest.json').write_text(json.dumps(dict(
            versionName=self.version, versionCode=self.code, components=[])))
        (runtime / 'THIRD_PARTY_NOTICES.txt').write_text(
            f'Golos {self.version} (versionCode {self.code})\n')

    def public_properties(self):
        properties = {'app.buildInfoSchema': '1', 'app.slug': 'golos',
                      'app.versionName': self.version, 'app.versionCode': str(self.code),
                      'app.applicationId': 'com.dimowner.audiorecorder',
                      'app.compileSdk': '37', 'app.compileSdkMinor': '1',
                      'app.minSdk': '26', 'app.targetSdk': '37'}
        (self.root / 'gradle.properties').write_text(
            '\n'.join(key + '=' + value for key, value in properties.items()))

    def verify(self):
        verifier = Path(__file__).resolve().parents[1] / 'verify-licenses.py'
        return subprocess.run([sys.executable, str(verifier), '--repo', str(self.root)],
                              capture_output=True, text=True)

    def test_public_properties_need_no_gradle_or_sdk_execution(self):
        self.public_properties()
        self.assertFalse((self.root / 'app/build.gradle.kts').exists())
        result = self.verify()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('Golos 3.0.0-rc.1/957:', result.stdout)

    def test_historical_literal_version_remains_supported(self):
        (self.root / 'app/build.gradle.kts').write_text(
            'versionName = "3.0.0-rc.1"\nversionCode = 957\n')
        result = self.verify()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('Golos 3.0.0-rc.1/957:', result.stdout)

    def test_public_version_must_match_license_inventory(self):
        self.public_properties()
        self.manifest['versionCode'] = 956
        (self.root / 'licenses/manifest.json').write_text(json.dumps(self.manifest))
        result = self.verify()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Application version and license inventory disagree', result.stderr)
