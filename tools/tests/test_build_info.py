import importlib.util
import sys
from pathlib import Path
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
import build_info as bi


class BuildInfoTest(unittest.TestCase):
    def setUp(self):
        self.data = {'variants': [
            {'name': flavor + mode.title(), 'buildType': mode, 'flavors': {'model': flavor}}
            for flavor in ['gigaam', 'parakeet', 'tinyasr'] for mode in ['debug', 'release']]}

    def test_all_release_and_debug_variants_are_independent(self):
        self.assertEqual({'gigaamRelease', 'parakeetRelease', 'tinyasrRelease'},
                         {v['name'] for v in bi.variants(self.data, 'release', 'all')})
        self.assertEqual({'gigaamDebug', 'parakeetDebug', 'tinyasrDebug'},
                         {v['name'] for v in bi.variants(self.data, 'debug', 'all')})

    def test_one_flavor_selects_only_its_build(self):
        self.assertEqual(['tinyasrRelease'], [v['name'] for v in bi.variants(self.data, 'release', 'tinyasr')])
        self.assertEqual(['parakeetRelease'], [v['name'] for v in bi.variants(self.data, 'release', 'parakeet')])
        self.assertEqual(['gigaamDebug'], [v['name'] for v in bi.variants(self.data, 'debug', 'gigaam')])

    def test_full_variant_name_selects_matching_verification_counterpart(self):
        self.assertEqual(['parakeetDebug'], [v['name'] for v in bi.variants(self.data, 'debug', 'parakeetRelease')])

    def test_invalid_and_unknown_choices_do_not_select_all(self):
        with self.assertRaises(ValueError):
            bi.variants(self.data, 'release', 'typo')
        for name in ['../all', 'all;echo', '', 'a/b']:
            with self.assertRaises(ValueError): bi.selection(name)

    def test_bootstrap_reads_only_public_properties(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            props = {'app.buildInfoSchema': '1', 'app.slug': 'example', 'app.versionName': '1.2.3',
                     'app.versionCode': '7', 'app.applicationId': 'app.example', 'app.compileSdk': '37',
                     'app.compileSdkMinor': '1', 'app.minSdk': '26', 'app.targetSdk': '35',
                     'SIGNING_PASSWORD': 'never-include-this'}
            (root / 'gradle.properties').write_text('\n'.join(k + '=' + v for k,v in props.items()))
            public = bi.bootstrap(root)
            self.assertEqual('1.2.3', public['versionName'])
            self.assertNotIn('SIGNING_PASSWORD', public)
            self.assertNotIn('never-include-this', str(public))
