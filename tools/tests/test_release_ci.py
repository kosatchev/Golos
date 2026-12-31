import base64
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
import zipfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('release_ci', Path(__file__).resolve().parents[1] / 'release_ci.py')
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)


class ReleaseCiTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name) / 'repo'
        self.root.mkdir()
        self.enterContext(patch.dict(os.environ, ANDROID_BUILD_VARIANT='all'))
        (self.root / 'app').mkdir()
        output_override = patch.object(ci, 'ARTIFACTS_ROOT', self.root / 'artifacts')
        output_override.start()
        self.addCleanup(output_override.stop)
        self.der = b'public test certificate bytes'
        self.cert = hashlib.sha256(self.der).hexdigest()
        override = patch.object(ci, 'EXPECTED_CERT', self.cert)
        override.start()
        self.addCleanup(override.stop)
        self.version = '1.2.3-rc.1'
        self.tag = 'v' + self.version
        build = 'versionName = "' + self.version + '"\nversionCode = 123\n'
        (self.root / ('app/build.gradle' if ci.PROJECT == 'reader404' else 'app/build.gradle.kts')).write_text(build)
        if ci.PROJECT == 'reader404':
            (self.root / 'tools').mkdir()
            (self.root / 'tools/release_config.py').write_text(
                f"VERSION = {self.version!r}\nVERSION_CODE = 123\nAPPLICATION_ID = 'app.reader404'\nEXPECTED_SIGNER_SHA256 = {self.cert!r}\n")
        self.runner = Path(self.temporary.name) / 'runner'
        self.runner.mkdir()
        self.env = {name: 'test-password-value' for name in ci.secret_names()}
        self.env[ci.secret_names()[2]] = 'test-alias'
        self.env[ci.secret_names()[0]] = base64.b64encode(b'not a real private keystore').decode()
        self.env.update(RUNNER_TEMP=str(self.runner), JAVA_HOME='/fake/jdk', GOLOS_RELEASE_CERT_SHA256=self.cert)
        self.commit = 'a' * 40

    def test_rejects_wrong_version_before_git(self):
        with patch.object(ci, 'git') as git, self.assertRaisesRegex(ValueError, 'tag'):
            ci.validate_tag('v9.9', self.root)
        git.assert_not_called()

    def test_manual_run_accepts_new_tag(self):
        missing = subprocess.CalledProcessError(1, ['git'])
        with patch.object(ci, 'git', side_effect=[self.commit, missing]):
            self.assertEqual(self.commit, ci.validate_tag(self.tag, self.root, allow_new=True)['source_commit'])
        with patch.object(ci, 'git', side_effect=[self.commit, missing]), self.assertRaisesRegex(ValueError, 'does not exist'):
            ci.validate_tag(self.tag, self.root)

    def test_existing_tag_must_match_checkout(self):
        with patch.object(ci, 'git', side_effect=[self.commit, 'b' * 40]), self.assertRaisesRegex(ValueError, 'Checkout'):
            ci.validate_tag(self.tag, self.root)

    def test_accepts_matching_tag_and_version(self):
        with patch.object(ci, 'git', return_value=self.commit) as git:
            result = ci.validate_tag(self.tag, self.root)
        self.assertEqual(self.commit, result['source_commit'])
        self.assertEqual(('rev-parse', '--verify', 'refs/tags/' + self.tag + '^{commit}'), git.call_args.args[1:])

    def test_missing_credentials_report_names_only(self):
        with self.assertRaises(ValueError) as failure:
            ci.preflight({}, self.root)
        self.assertIn(ci.secret_names()[0], str(failure.exception))
        self.assertNotIn('test-password-value', str(failure.exception))

    def configure_baseline(self):
        build = self.root / 'app/build.gradle.kts'
        build.write_text(build.read_text() + '\nbaseline = file("lint-baseline.xml")\n')
        baseline = self.root / 'app/lint-baseline.xml'
        baseline.write_text('<issues format="6" />\n')
        return baseline

    def test_baseline_requires_selected_source_configuration(self):
        (self.root / 'app/lint-baseline.xml').write_text('untracked caller file')
        with patch.object(ci, 'git') as git:
            self.assertIsNone(ci.lint_baseline(self.root))
        git.assert_not_called()

    def test_versioned_baseline_matches_selected_source(self):
        baseline = self.configure_baseline()
        with patch.object(ci, 'git', return_value='a' * 40) as git:
            self.assertEqual(baseline, ci.lint_baseline(self.root))
        self.assertEqual(('rev-parse', 'HEAD:app/lint-baseline.xml'), git.call_args_list[0].args[1:])

    def test_missing_selected_source_baseline_fails_closed(self):
        baseline = self.configure_baseline()
        baseline.unlink()
        with self.assertRaisesRegex(ValueError, 'baseline is missing'):
            ci.lint_baseline(self.root)

    def test_modified_baseline_fails_closed(self):
        self.configure_baseline()
        with patch.object(ci, 'git', side_effect=['a' * 40, 'b' * 40]):
            with self.assertRaisesRegex(ValueError, 'differs from the selected source'):
                ci.lint_baseline(self.root)

    def export_certificate(self, command, **kwargs):
        self.assertNotIn('test-password-value', command)
        self.assertIn('-storepass:env', command)
        Path(command[command.index('-file') + 1]).write_bytes(self.der)
        return subprocess.CompletedProcess(command, 0)

    def test_signing_material_is_private_and_removed(self):
        with patch.object(ci.subprocess, 'run', side_effect=self.export_certificate):
            directory, key = ci.prepare_signing(self.env, self.root)
        self.assertEqual(0o700, directory.stat().st_mode & 0o777)
        self.assertEqual(0o600, key.stat().st_mode & 0o777)
        self.assertEqual(b'not a real private keystore', key.read_bytes())
        ci.cleanup(directory, self.env)
        self.assertFalse(directory.exists())

    def test_wrong_certificate_cleans_up_on_failure(self):
        def wrong(command, **kwargs):
            Path(command[command.index('-file') + 1]).write_bytes(b'wrong certificate')
            return subprocess.CompletedProcess(command, 0)
        with patch.object(ci.subprocess, 'run', side_effect=wrong), self.assertRaisesRegex(ValueError, 'certificate mismatch'):
            ci.prepare_signing(self.env, self.root)
        self.assertEqual([], list(self.runner.iterdir()))

    def test_malformed_base64_cleans_up(self):
        self.env[ci.secret_names()[2]] = 'test-alias'
        self.env[ci.secret_names()[0]] = '!!not-base64!!'
        with self.assertRaises(ValueError):
            ci.prepare_signing(self.env, self.root)
        self.assertEqual([], list(self.runner.iterdir()))

    def test_cleanup_rejects_unowned_directory(self):
        other = self.runner / 'unrelated'
        other.mkdir()
        with self.assertRaisesRegex(ValueError, 'unowned'):
            ci.cleanup(other, self.env)
        self.assertTrue(other.is_dir())

    def test_known_private_and_agent_paths_rejected(self):
        for path in ['signing/release.p12', '.signing/404Reader.p12', 'other/key.jks', 'docs/AGENTS.md', '.claude/settings.json', '.aws/credentials', 'tools/__pycache__/test.pyc', 'local.properties',
                     'local/plans/work.md', 'local/notes/screenshots/SCREENSHOTS_RC1.md', 'local/audits/verification.json']:
            self.assertTrue(ci.private_source_path(path), path)
        self.assertFalse(ci.private_source_path('third_party/library/LICENSE'))
        self.assertFalse(ci.private_source_path('app/src/main/cpp/native.c'))
        self.assertFalse(ci.private_source_path('app/src/main/java/example/local/Helper.kt'))

    @staticmethod
    def elf(alignment):
        data = bytearray(120)
        data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<Q', data, 32, 64)
        struct.pack_into('<HH', data, 54, 56, 1)
        struct.pack_into('<I', data, 64, 1)
        struct.pack_into('<Q', data, 112, alignment)
        return io.BytesIO(data)

    def test_native_16k_alignment(self):
        ci.check_elf(self.elf(16384))
        with self.assertRaisesRegex(ValueError, '16 KiB'):
            ci.check_elf(self.elf(4096))

    def publish_fixture(self, existing, remote=None, missing=False):
        output = ci.release_directory(self.root)
        output.mkdir(parents=True)
        info = dict(ci.identity(self.root), tag=self.tag, source_commit=self.commit, controller_commit=self.commit)
        (output / 'build.json').write_text(json.dumps(info))
        (output / 'application.apk').write_bytes(b'release artifact fixture')
        (output / 'SHA256SUMS').write_text(''.join(ci.checksum(p) + '  ' + p.name + '\n' for p in sorted(output.iterdir())))
        self.enterContext(patch.object(ci, 'validate_tag', return_value=info))
        self.enterContext(patch.object(ci, 'release_notes', return_value='Release notes'))
        self.enterContext(patch.object(ci, 'verify_published_release', return_value='https://github.com/owner/project/releases/tag/' + self.tag))
        self.enterContext(patch.object(ci, 'git', return_value=self.commit))
        self.enterContext(patch.dict(os.environ, GH_REPO='owner/project'))
        self.enterContext(patch.object(ci.subprocess, 'check_output', return_value=json.dumps({'object': {'type': 'commit', 'sha': remote or self.commit}})))
        def response(command, **kwargs):
            if command[:2] == ['gh', 'api']:
                if missing:
                    return subprocess.CompletedProcess(command, 1, '', 'HTTP 404')
                return subprocess.CompletedProcess(command, 0, json.dumps({'object': {'type': 'commit', 'sha': remote or self.commit}}), '')
            return existing
        self.enterContext(patch.object(ci.subprocess, 'run', side_effect=response))
        calls = self.enterContext(patch.object(ci, 'run'))
        return output, calls

    def test_manual_publication_creates_tag_at_built_commit(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), missing=True)
        ci.publish(self.tag, self.root, allow_new=True)
        command = ci.subprocess.check_output.call_args.args[0]
        self.assertIn('POST', command)
        self.assertIn('ref=refs/tags/' + self.tag, command)
        self.assertIn('sha=' + self.commit, command)
        self.assertEqual(3, calls.call_count)

    def test_push_run_does_not_recreate_deleted_remote_tag(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), missing=True)
        with self.assertRaisesRegex(ValueError, 'unavailable'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_published_release_cannot_be_overwritten(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': False, 'body': ''}), ''))
        with self.assertRaisesRegex(ValueError, 'published'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_unrelated_draft_cannot_be_overwritten(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': True, 'body': 'human draft'}), ''))
        with self.assertRaisesRegex(ValueError, 'unrelated'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_remote_tag_change_blocks_publication(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), remote='b' * 40)
        with self.assertRaisesRegex(ValueError, 'Remote tag changed'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_downloaded_artifact_tampering_blocks_publication(self):
        output, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        (output / 'application.apk').write_bytes(b'tampered')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_new_prerelease_is_published_after_upload(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        ci.publish(self.tag, self.root)
        commands = [x.args[0] for x in calls.call_args_list]
        self.assertIn('--verify-tag', commands[0])
        self.assertIn('--draft', commands[0])
        self.assertIn('--prerelease', commands[0])
        self.assertEqual(['gh', 'release', 'upload'], commands[1][:3])
        self.assertEqual(['gh', 'release', 'edit', self.tag, '--draft=false'], commands[2])

    def test_owned_draft_retry_resumes_upload(self):
        marker = '<!-- ci-release-source:' + self.commit + ' -->'
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': True, 'body': marker}), ''))
        ci.publish(self.tag, self.root)
        commands = [x.args[0] for x in calls.call_args_list]
        self.assertEqual(2, len(commands))
        self.assertEqual(['gh', 'release', 'upload'], commands[0][:3])
        self.assertIn('--clobber', commands[0])


    def initialize_history(self):
        self.build_path = self.root / ('app/build.gradle' if ci.PROJECT == 'reader404' else 'app/build.gradle.kts')
        def write_build(version, modern):
            content = 'versionName = "' + version + '"\nversionCode = 123\ncompileSdk = 37\n'
            if ci.PROJECT == 'reader404':
                content = content.replace('compileSdk = 37', 'compileSdk 37')
                if modern:
                    content = content.replace('compileSdk 37', 'compileSdk { version = release(37) { minorApiLevel = 1 } }')
                (self.root / 'tools/release_config.py').write_text(
                    f"VERSION = {version!r}\nVERSION_CODE = 123\nAPPLICATION_ID = 'app.reader404'\n")
            elif modern:
                content += 'compileSdkMinor = 1\nval selectedSpeechModel = "gigaam"\n'
            self.build_path.write_text(content)
        def git(*args):
            return subprocess.check_output(['git', '-C', str(self.root), *args], stderr=subprocess.PIPE, text=True).strip()
        self.local_git = git
        git('init', '-q')
        git('config', 'user.name', 'Release fixture')
        git('config', 'user.email', 'fixture@example.invalid')
        write_build('1.0', False)
        (self.root / 'README.md').write_text('Early release\n')
        git('add', '.')
        git('commit', '-qm', 'Early')
        self.early = git('rev-parse', 'HEAD')
        write_build(self.version, True)
        catalog = self.root / ci.CATALOG_PATH
        catalog.parent.mkdir(exist_ok=True)
        catalog.write_text(json.dumps({'schema': 1, 'releases': {'1.0': {'commit': self.early, 'code': 123}}}))
        git('add', '.')
        git('commit', '-qm', 'Current')
        self.current = git('rev-parse', 'HEAD')

    def test_historical_snapshot_does_not_require_a_workflow(self):
        self.initialize_history()
        destination = Path(self.temporary.name) / 'historical-source'
        with patch.dict(os.environ, {}, clear=False):
            result = ci.prepare_source('1.0', destination, self.root, allow_new=True)
        self.assertEqual(self.early, result['source_commit'])
        self.assertEqual('37', result['sdk'])
        self.assertFalse((destination / '.github/workflows/release.yml').exists())
        self.assertEqual(self.current, self.local_git('rev-parse', 'HEAD'))
        self.assertTrue(result['new_tag'])

    def test_current_version_uses_current_controller_commit(self):
        self.initialize_history()
        result = ci.resolve_source(self.tag, self.root, allow_new=True)
        self.assertEqual(self.current, result['source_commit'])

    def test_existing_tag_wins_over_catalog(self):
        self.initialize_history()
        self.local_git('tag', 'v1.0', self.early)
        catalog = self.root / ci.CATALOG_PATH
        catalog.write_text(json.dumps({'releases': {'1.0': {'commit': self.current}}}))
        result = ci.resolve_source('v1.0', self.root, allow_new=True)
        self.assertEqual(self.early, result['source_commit'])
        self.assertFalse(result['new_tag'])

    def test_unknown_version_has_no_invented_snapshot(self):
        self.initialize_history()
        with self.assertRaisesRegex(ValueError, 'No source snapshot'):
            ci.resolve_source('v0.99', self.root, allow_new=True)

    def test_profile_distinguishes_sdk_and_speech_stages(self):
        self.initialize_history()
        current = ci.profile(self.root)
        self.assertEqual('37.1', current['sdk'])
        self.assertEqual(['gigaam', 'parakeet'] if ci.PROJECT == 'golos' else [], current['models'])
        destination = Path(self.temporary.name) / 'early'
        ci.checkout_source(self.early, destination, self.root)
        self.assertEqual({'sdk': '37', 'models': []}, ci.profile(destination))

    def test_source_asset_corruption_is_detected(self):
        assets = self.root / 'app/src/main/assets/licenses'
        assets.mkdir(parents=True)
        (assets / 'NOTICE.txt').write_bytes(b'The actual license')
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, 'w') as archive:
            archive.writestr('assets/licenses/NOTICE.txt', b'An incorrect license')
        with zipfile.ZipFile(payload) as archive, self.assertRaisesRegex(ValueError, 'source asset mismatch'):
            ci.verify_source_assets(archive, self.root)

    def test_sources_contain_only_selected_tracked_snapshot(self):
        self.initialize_history()
        (self.root / 'private.p12').write_bytes(b'Untracked fixture')
        output = Path(self.temporary.name) / 'output'
        output.mkdir()
        archive = ci.package_sources(output, self.root)
        with zipfile.ZipFile(archive) as source:
            self.assertNotIn('private.p12', source.namelist())
            self.assertEqual(self.build_path.read_bytes(), source.read(self.build_path.relative_to(self.root).as_posix()))

    def test_controller_provenance_mismatch_blocks_publication(self):
        output, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        receipt = json.loads((output / 'build.json').read_text())
        receipt['controller_commit'] = 'b' * 40
        (output / 'build.json').write_text(json.dumps(receipt))
        with self.assertRaisesRegex(ValueError, 'controller provenance'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()


    def test_catalog_code_mismatch_rejects_selected_source(self):
        self.initialize_history()
        catalog = self.root / ci.CATALOG_PATH
        catalog.write_text(json.dumps({'schema': 1, 'releases': {'1.0': {'commit': self.early, 'code': 999}}}))
        destination = Path(self.temporary.name) / 'wrong-code'
        with self.assertRaisesRegex(ValueError, 'versionCode'):
            ci.prepare_source('v1.0', destination, self.root, allow_new=True)

    def published_fixture(self):
        output = self.root / 'release-files'
        output.mkdir()
        (output / 'application.apk').write_bytes(b'verified APK')
        release = {'draft': False, 'prerelease': True, 'tag_name': self.tag,
                   'html_url': 'https://github.com/owner/project/releases/tag/' + self.tag,
                   'assets': [{'name': 'application.apk', 'digest': 'sha256:' + ci.checksum(output / 'application.apk')}]}
        return output, release

    def test_server_digest_mismatch_rejects_published_files(self):
        output, release = self.published_fixture()
        release['assets'][0]['digest'] = 'sha256:' + '0' * 64
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_remote_asset_set_must_match_verified_files(self):
        output, release = self.published_fixture()
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'asset set mismatch'):
            ci.verify_published_release(self.tag, {'application.apk', 'missing.apk'}, output, 'owner/project')

    def test_draft_does_not_count_as_published(self):
        output, release = self.published_fixture()
        release['draft'] = True
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'identity/status'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_missing_server_digest_downloads_and_checks_bytes(self):
        output, release = self.published_fixture()
        release['assets'][0]['digest'] = None
        def download(args):
            (Path(args[args.index('--dir') + 1]) / 'application.apk').write_bytes(b'wrong bytes')
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), patch.object(ci, 'run', side_effect=download), self.assertRaisesRegex(ValueError, 'Downloaded published asset'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_source_selection_failure_still_produces_a_safe_summary(self):
        destination = self.root / 'failed-selection-summary.md'
        env = {'GITHUB_STEP_SUMMARY': str(destination), 'SUMMARY_SOURCE': 'failure',
               'SUMMARY_JOB': 'failure', 'RELEASE_PUBLISH': 'false',
               'SIGNING_PASSWORD': 'never-copy-this-secret'}
        ci.write_summary('build', self.root / 'checkout-not-created', env)
        content = destination.read_text()
        self.assertIn('failure', content)
        self.assertIn('Publication requested: `false`', content)
        self.assertNotIn('never-copy-this-secret', content)
        self.assertNotIn('[Published release]', content)

    def test_failed_summary_does_not_claim_qa_or_publication(self):
        destination = self.root / 'summary.md'
        env = {'GITHUB_STEP_SUMMARY': str(destination), 'SUMMARY_BUILD': 'failure',
               'SUMMARY_PUBLISH': 'skipped', 'RELEASE_URL': 'https://example.invalid/not-confirmed',
               'GOLOS_RELEASE_STORE_PASSWORD': 'never-copy-this-secret'}
        ci.write_summary('publish', self.root, env)
        content = destination.read_text()
        self.assertIn('failure', content)
        self.assertIn('Publication has not been confirmed', content)
        self.assertNotIn('[Published release]', content)
        self.assertNotIn('never-copy-this-secret', content)

    def test_flavor_release_packages_distinct_versioned_apks_in_one_manifest(self):
        self.initialize_history()
        with self.build_path.open('a') as source:
            source.write('\nproductFlavors { create("gigaam") { dimension = "speechModel" }; create("parakeet") { dimension = "speechModel" } }\n')
        self.local_git('add', '.')
        self.local_git('commit', '-qm', 'Declare model flavors')
        self.current = self.local_git('rev-parse', 'HEAD')
        output = ci.release_directory(self.root)
        output.mkdir(parents=True)
        expected = set()
        for model in ['gigaam', 'parakeet']:
            name = 'golos-' + self.version + '-' + model + '-universal.apk'
            expected.add(name)
            apk = output / name
            apk.write_bytes(('APK fixture for ' + model).encode())
            row = dict(ci.identity(self.root), source_commit=self.current,
                       controller_commit=self.current, model=model, apk=name,
                       sha256=ci.checksum(apk), abis=sorted(ci.ABIS), signature_verified=True)
            (output / (name[:-4] + '-build.json')).write_text(json.dumps(row))
        with patch.object(ci, 'build_tools', return_value={'runtime': {'java': '21'}}):
            ci.finish(self.root)
        manifest = json.loads((output / 'build.json').read_text())
        self.assertEqual(expected, {item['apk'] for item in manifest['artifacts']})
        self.assertEqual({'gigaam', 'parakeet'}, {item['model'] for item in manifest['artifacts']})
        self.assertTrue((output / 'SHA256SUMS').is_file())
        self.assertEqual([], list(output.glob('*-build.json')))

    def test_model_release_has_one_manifest_and_separate_lint_reports(self):
        self.initialize_history()
        output = ci.release_directory(self.root)
        output.mkdir(parents=True)
        for model in ['gigaam', 'parakeet']:
            stem = 'golos-' + model + '-release-universal'
            apk = output / (stem + '.apk')
            apk.write_bytes(b'verified APK fixture')
            row = dict(ci.identity(self.root), source_commit=self.current,
                       controller_commit=self.current, model=model, apk=apk.name,
                       sha256=ci.checksum(apk), abis=sorted(ci.ABIS), signature_verified=True)
            (output / (stem + '-build.json')).write_text(json.dumps(row))
        reports = self.root / 'app/build/reports'
        reports.mkdir(parents=True)
        (reports / 'lint-results-releaseConfigRelease.xml').write_text('<issues/>')
        with patch.object(ci, 'build_tools', return_value={'runtime': {'java': '21'}}):
            ci.finish(self.root)
        manifest = json.loads((output / 'build.json').read_text())
        self.assertEqual({'gigaam', 'parakeet'}, {r['model'] for r in manifest['artifacts']})
        self.assertEqual([], list(output.glob('*-build.json')))
        self.assertEqual([], list(output.glob('*lint*.xml')))
        self.assertTrue((reports / 'lint-results-releaseConfigRelease.xml').is_file())
        self.assertIn('build.json', (output / 'SHA256SUMS').read_text())
        self.assertEqual('21', manifest['tools']['runtime']['java'])

    def test_legacy_source_tools_remain_supported(self):
        old = self.root / 'scripts/fetch-gigaam-model.py'
        old.parent.mkdir()
        old.write_text('SIZE = 1\n')
        self.assertEqual(old, ci.source_tool(self.root, old.name))
        new = self.root / 'tools' / old.name
        new.parent.mkdir(exist_ok=True)
        new.write_text('SIZE = 2\n')
        self.assertEqual(new, ci.source_tool(self.root, old.name))

    def test_historical_source_exports_to_controller_artifacts(self):
        self.assertEqual(self.root / 'artifacts' / self.version, ci.release_directory(self.root))
        self.assertNotIn('app/build', str(ci.release_directory(self.root)))



class HistoricalVerificationProfileTest(unittest.TestCase):
    def test_controller_owns_resource_profile_for_historical_sources(self):
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary)
            (source / 'app').mkdir()
            (source / 'app/build.gradle.kts').write_text('compileSdk = 37\nversionName = "1.0"\nversionCode = 1\n')
            (source / 'gradle').mkdir()
            historical = source / 'gradle/bounded-tests.gradle'
            historical.write_text('// Historical repository overrides must not be loaded.\n')
            with (
                patch.dict(os.environ, {'ANDROID_BUILD_VARIANT': 'all'}),
                patch.object(ci, 'run'),
                patch.object(ci, 'gradle') as gradle,
            ):
                ci.checks(source)
            expected = ci.CONTROL_ROOT / 'gradle/bounded-tests.gradle'
            self.assertEqual(['--init-script', expected], gradle.call_args_list[0].kwargs['extra'])
            self.assertNotIn(historical, gradle.call_args_list[0].kwargs['extra'])


class ControllerCacheIsolationTest(unittest.TestCase):
    def test_checks_keep_historical_checkout_clean_without_a_cache_ignore(self):
        with tempfile.TemporaryDirectory() as temporary:
            controller = Path(temporary) / 'controller'
            source = Path(temporary) / 'historical'
            (controller / 'gradle').mkdir(parents=True)
            (controller / 'gradle/bounded-tests.gradle').write_text('// Controller profile.\n')
            (source / 'app').mkdir(parents=True)
            (source / 'app/build.gradle.kts').write_text('compileSdk = 37\nversionName = "1.0"\nversionCode = 1\n')
            (source / '.gitignore').write_text('.gradle/\nbuild/\n')
            (source / 'tools').mkdir()
            (source / 'tools/verify-licenses.py').write_text('# Historical verifier.\n')
            (source / 'gradle').mkdir()
            (source / 'gradle/license-inventory.gradle').write_text('// Historical inventory task.\n')
            git = ['git', '-C', str(source)]
            for args in [['init', '-q'], ['config', 'user.name', 'Release fixture'],
                         ['config', 'user.email', 'fixture@example.invalid'],
                         ['add', '.'], ['commit', '-qm', 'Historical source']]:
                subprocess.run(git + args, check=True)

            def simulate_tools(command, **kwargs):
                args = [str(value) for value in command]
                if 'golosLicenseInventory' in args:
                    path = Path(next(value.split('=', 1)[1] for value in args if value.startswith('-Dgolos.inventory.output=')))
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text('{"components": []}\n')
                return subprocess.CompletedProcess(command, 0)

            with (patch.object(ci, 'CONTROL_ROOT', controller),
                  patch.dict(os.environ, {'ANDROID_BUILD_VARIANT': 'all'}),
                  patch.object(ci, 'run', side_effect=simulate_tools) as run):
                ci.checks(source)
            calls = [call for call in run.call_args_list if call.args[0][0] == source / 'gradlew']
            self.assertEqual(3, len(calls))
            for call in calls:
                temp = Path(call.kwargs['env']['TMPDIR'])
                self.assertTrue(temp.is_relative_to(controller / '.cache/build'))
                self.assertTrue(temp.is_dir())
                test_arg = next(str(value) for value in call.args[0] if str(value).startswith('-Dgolos.test.tmpdir='))
                self.assertTrue(Path(test_arg.split('=', 1)[1]).is_relative_to(controller / '.cache/tests'))
            inventory = next(controller.glob('.cache/build/sources/*/licenses/inventory.json'))
            self.assertTrue(inventory.is_file())
            self.assertFalse((source / '.cache').exists())
            self.assertEqual('', subprocess.check_output(git + ['status', '--porcelain'], text=True))

    def test_bounded_profile_uses_the_external_test_directory(self):
        controller = Path(__file__).resolve().parents[2]
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary) / 'source'
            source.mkdir()
            external = Path(temporary) / 'external-tests'
            (source / 'settings.gradle').write_text("rootProject.name = 'bounded-temp-fixture'\n")
            (source / 'build.gradle').write_text("""
plugins { id 'java' }
tasks.register('testTempReport') {
    doLast {
        def prefix = '-Djava.io.tmpdir='
        def option = tasks.named('test').get().allJvmArgs.find { it.startsWith(prefix) }
        println('TEST_TEMP=' + option?.substring(prefix.length()))
    }
}
""")
            command = [str(controller / 'gradlew'), '--project-dir', str(source),
                       '--no-daemon', '--max-workers=1', '--offline', '--quiet',
                       '-Dorg.gradle.jvmargs=-Xmx384m -XX:+UseSerialGC -XX:ActiveProcessorCount=1',
                       '-Dgolos.test.tmpdir=' + str(external),
                       '--init-script', str(controller / 'tools/gradle/repositories.init.gradle'),
                       '--init-script', str(controller / 'tools/gradle/lint-policy.init.gradle'),
                       '--init-script', str(controller / 'gradle/bounded-tests.gradle'), 'testTempReport']
            result = subprocess.run(command, cwd=source, capture_output=True, text=True, check=True)
            actual = next(line.split('=', 1)[1] for line in result.stdout.splitlines() if line.startswith('TEST_TEMP='))
            self.assertEqual(str(external), actual)
            self.assertTrue(external.is_dir())
            self.assertFalse((source / '.cache').exists())


class GradleRepositoryPolicyTest(unittest.TestCase):
    """Exercise the real init script without compiling or running application tests."""
    def report(self, override=None):
        controller = Path(__file__).resolve().parents[2]
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'settings.gradle').write_text("""
pluginManagement {
    repositories { mavenCentral(); google(); gradlePluginPortal(); maven { url = uri('https://jitpack.io') } }
}
dependencyResolutionManagement {
    repositories { mavenCentral(); google(); maven { url = uri('https://jitpack.io') } }
}
rootProject.name = 'repository-policy-fixture'
gradle.settingsEvaluated { settings ->
    gradle.ext.policySettings = [
        plugins: settings.pluginManagement.repositories.collect { it.url.toString() },
        dependencies: settings.dependencyResolutionManagement.repositories.collect { it.url.toString() }
    ]
}
""")
            (root / 'build.gradle').write_text("""
plugins { id 'java' }
repositories { mavenCentral(); google(); maven { url = uri('https://jitpack.io') } }
tasks.withType(Test).configureEach {
    systemProperty 'robolectric.dependency.repo.url', 'https://repo.maven.apache.org/maven2'
}
tasks.register('repositoryPolicyReport') {
    doLast {
        def result = gradle.ext.policySettings + [
            project: repositories.collect { it.url.toString() },
            robolectric: tasks.named('test').get().systemProperties['robolectric.dependency.repo.url']
        ]
        println('REPOSITORY_POLICY=' + groovy.json.JsonOutput.toJson(result))
    }
}
""")
            command = [str(controller / 'gradlew'), '--project-dir', str(root),
                       '--no-daemon', '--max-workers=1', '--offline', '--quiet',
                       '-Dorg.gradle.jvmargs=-Xmx384m -XX:+UseSerialGC -XX:ActiveProcessorCount=1',
                       '--init-script', str(controller / 'tools/gradle/repositories.init.gradle')]
            if override:
                command.append('-PandroidMavenCentralUrl=' + override)
            result = subprocess.run(command + ['repositoryPolicyReport'], cwd=root,
                                    capture_output=True, text=True, check=True)
            line = next(line for line in result.stdout.splitlines() if line.startswith('REPOSITORY_POLICY='))
            return json.loads(line.split('=', 1)[1])

    def assert_policy(self, result, expected):
        for scope in ['plugins', 'dependencies', 'project']:
            urls = [url.rstrip('/') for url in result[scope]]
            self.assertIn(expected, urls)
            self.assertIn('https://jitpack.io', urls)
            self.assertTrue(any('dl.google.com' in url for url in urls))
            self.assertNotIn('https://repo.maven.apache.org/maven2', urls)
            self.assertNotIn('https://repo1.maven.org/maven2', urls)
        self.assertEqual(expected, result['robolectric'])

    def test_mirror_applies_to_all_dependency_loaders(self):
        self.assert_policy(self.report(), 'https://maven-central.storage-download.googleapis.com/maven2')

    def test_explicit_mirror_override_is_shared_by_all_loaders(self):
        endpoint = 'https://mirror.example.invalid/maven2'
        self.assert_policy(self.report(endpoint), endpoint)


if __name__ == '__main__':
    unittest.main()


class TinyAsrPackageTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.files = {
            'assets/models/en-ru-uk.tzf': b'medium',
            'assets/models/silero_vad.onnx': b'vad',
            'assets/models/tinylid.bin': b'lid',
            'assets/licenses/tinyasr-model.txt': b'model license',
            'assets/licenses/tinyasr-engine.txt': b'engine license',
            'assets/licenses/tinyasr-silero-vad.txt': b'silero license',
            'assets/licenses/tinyasr.txt': b'per-row INT8',
            **{f'lib/{abi}/libgolos_tinyasr.so': b'jni' for abi in ci.ABIS},
        }
        license_file = self.root / 'third_party/transcribe.cpp/src/third_party/silero_vad/LICENSE'
        license_file.parent.mkdir(parents=True)
        license_file.write_bytes(b'silero license')
        pins = self.root / 'tools/tinyasr/prepare.py'
        pins.parent.mkdir(parents=True)
        pins.write_text(''.join(f'{key} = "{hashlib.sha256(value).hexdigest()}"\n' for key, value in [
            ('MEDIUM_SHA256', b'medium'), ('VAD_SHA256', b'vad'), ('LICENSE_HASH', b'model license'),
            ('LID_SHA256', b'lid'),
            ('ENGINE_LICENSE_HASH', b'engine license')]))

    def verify(self, files, abis=ci.ABIS):
        data = io.BytesIO()
        with zipfile.ZipFile(data, 'w') as archive:
            for name, value in files.items():
                archive.writestr(name, value)
        with zipfile.ZipFile(data) as archive:
            ci.verify_tinyasr(archive, self.root, abis)

    def test_medium_accepts_only_the_expected_runtime_and_assets(self):
        self.verify(self.files)
        for path, replacement in [
            ('assets/models/en-ru-uk.tzf', b'small'), ('assets/models/silero_vad.onnx', b'invalid'),
            ('assets/models/tinylid.bin', b'invalid'), ('assets/models/other.bin', b'unknown'),
            ('assets/models/other.gguf', b'gguf'), ('assets/licenses/tinyasr-engine.txt', b''),
            ('lib/x86/librecorder_transcribe.so', b'other engine')]:
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.verify({**self.files, path: replacement})

    def test_tinylid_required_only_for_sources_that_pin_it(self):
        without_lid = {key: value for key, value in self.files.items() if key != 'assets/models/tinylid.bin'}
        with self.assertRaisesRegex(ValueError, 'model files'):
            self.verify(without_lid)
        pins = self.root / 'tools/tinyasr/prepare.py'
        pins.write_text(''.join(line for line in pins.read_text().splitlines(True) if not line.startswith('LID_SHA256')))
        self.verify(without_lid)
        with self.assertRaisesRegex(ValueError, 'model files'):
            self.verify(self.files)

    def test_arm64_only_is_valid_for_debug_only(self):
        debug = {k:v for k,v in self.files.items() if not k.startswith('lib/') or k.startswith('lib/arm64-v8a/')}
        self.verify(debug, {'arm64-v8a'})
        with self.assertRaisesRegex(ValueError, 'ABI'):
            self.verify(debug)


class RuntimeNoticesTest(unittest.TestCase):
    """Use retained licenses and synthetic weights. No model downloads are necessary."""
    root = ci.CONTROL_ROOT

    def test_gguf_package_rejects_the_tinyasr_runtime(self):
        with zipfile.ZipFile(io.BytesIO(), 'w') as archive:
            archive.writestr('lib/arm64-v8a/libgolos_tinyasr.so', b'foreign')
            for model in ('gigaam', 'parakeet'):
                with self.subTest(model=model), self.assertRaisesRegex(ValueError, 'TinyASR runtime'):
                    ci.verify_speech_assets(archive, self.root, model, {'arm64-v8a'})

    def test_only_the_selected_model_and_engine_are_listed(self):
        for variant in ('gigaam', 'parakeet', 'tinyasr', 'tinyasr-small', 'tinyasr-medium', 'tinyasr-large'):
            with self.subTest(variant=variant):
                assets = ci.runtime_assets(self.root, variant)
                manifest = json.loads(assets['licenses/manifest.json'])
                model, = manifest['models']
                self.assertEqual(variant.split('-')[0], model['component'])
                self.assertTrue(all('runtime' in c['scopes'] for c in manifest['components']))
                if variant.startswith('tinyasr'):
                    self.assertNotIn('models/NATIVE_LICENSES.txt', assets)
                    self.assertNotIn('native_inline_notices', manifest)
                    self.assertNotIn('gguf', json.dumps(manifest).lower())
                    self.assertTrue(all(n['path'].startswith('assets/licenses/tinyasr-')
                                        for n in manifest['native_and_model_notices']))
                    auxiliary = {m['file'] for m in manifest['auxiliary_models']}
                    self.assertEqual({'silero_vad.onnx', 'tinylid.bin'} if variant == 'tinyasr'
                                     else {'silero_vad.onnx'}, auxiliary)
                else:
                    native = assets['models/NATIVE_LICENSES.txt']
                    self.assertIn(f"Golos {manifest['versionName']} (versionCode {manifest['versionCode']})".encode(), native)
                    notices = manifest['native_and_model_notices']
                    self.assertEqual(2, sum(n['scope'] == 'model' for n in notices))
                    for notice in notices + [manifest['native_inline_notices']]:
                        if notice.get('scope') == 'model':
                            self.assertTrue(notice['path'].startswith(f'app/src/{variant}/assets/models/'))
                        else:
                            self.assertIn((self.root / notice['path']).read_bytes(), native)

    def test_identical_runtime_texts_keep_each_attribution(self):
        assets = ci.runtime_assets(self.root, 'tinyasr')
        text = assets['licenses/THIRD_PARTY_NOTICES.txt']
        self.assertIn((self.root / 'LICENCE').read_bytes(), text)
        self.assertNotIn(b'===== third_party/', text)
        self.assertNotIn(b'===== app/src/', text)
        notices = [n for c in json.loads(assets['licenses/manifest.json'])['components'] for n in c['notices']]
        for digest in {n['sha256'] for n in notices}:
            paths = sorted({n['path'] for n in notices if n['sha256'] == digest})
            headers = '\n'.join(f'===== {path} =====' for path in paths)
            self.assertEqual(1, text.count(headers.encode() + b'\n' + (self.root / paths[0]).read_bytes()))

    def test_packaging_rejects_foreign_missing_and_stale_notices(self):
        assets = ci.runtime_assets(self.root, 'tinyasr')
        assets.update(dict.fromkeys(('models/en-ru-uk.tzf', 'models/silero_vad.onnx', 'models/tinylid.bin',
                                      'licenses/tinyasr-engine.txt', 'licenses/tinyasr-model.txt',
                                      'licenses/tinyasr-silero-vad.txt', 'licenses/tinyasr.txt'), b'fixture'))

        def verify(files, duplicate=None):
            with zipfile.ZipFile(io.BytesIO(), 'w') as archive:
                for name, data in files.items():
                    archive.writestr('assets/' + name, data)
                if duplicate:
                    with self.assertWarns(UserWarning):
                        archive.writestr('assets/' + duplicate, files[duplicate])
                ci.verify_runtime_licenses(archive, self.root, 'tinyasr')

        verify(assets)
        with self.assertRaisesRegex(ValueError, 'Duplicate'):
            verify(assets, duplicate='licenses/manifest.json')
        for extra in ('models/MODEL_NOTICE.txt', 'models/NATIVE_LICENSES.txt', 'models/PARAKEET_MODEL_LICENSE'):
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, 'inventory'):
                verify(assets | {extra: b'foreign'})
        with self.assertRaisesRegex(ValueError, 'mismatch'):
            verify(assets | {'licenses/manifest.json': ci.runtime_assets(self.root, 'parakeet')['licenses/manifest.json']})
        with self.assertRaisesRegex(ValueError, 'inventory'):
            verify({name: data for name, data in assets.items() if name != 'licenses/tinyasr-model.txt'})


class SelectedBuildTest(unittest.TestCase):
    """The controller must not invoke or export an unrequested variant."""
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.enterContext(patch.dict(os.environ, ANDROID_BUILD_VARIANT='parakeet'))
        rows = []
        for flavor in ['gigaam', 'parakeet', 'tinyasr']:
            for mode in ['debug', 'release']:
                name = flavor + mode.title()
                title = name[0].upper() + name[1:]
                rows.append(dict(name=name, buildType=mode, flavors={'speechModel': flavor},
                    applicationId='app.example' + ('.debug' if mode == 'debug' else ''),
                    versionName='1.2.3', versionCode=12, assembleTask=':app:assemble' + title,
                    compileTasks=[':app:compile' + title + 'Kotlin'], lintTask=':app:lint' + title,
                    minifyTask=':app:minify' + title + 'WithR8' if mode == 'release' else None,
                    apkDirectory='app/build/outputs/apk/' + flavor + '/' + mode,
                    artifactStem='example-1.2.3-' + flavor + '-' + mode))
        self.info = {'versionName': '1.2.3', 'variants': rows}
        self.enterContext(patch.object(ci, 'refresh_build_info', return_value=self.info))
        self.gradle = self.enterContext(patch.object(ci, 'gradle'))
        self.collect = self.enterContext(patch.object(ci, 'collect'))
        self.enterContext(patch.object(ci, 'save_reports'))

    def test_single_release_build_only_invokes_selected_tasks(self):
        ci.build_from_info(self.root, 'release')
        calls = [call.args[1] for call in self.gradle.call_args_list]
        self.assertEqual([
            [':app:compileParakeetReleaseKotlin'], [':app:lintParakeetRelease'],
            [':app:minifyParakeetReleaseWithR8'], [':app:assembleParakeetRelease']], calls)
        self.assertEqual('parakeetRelease', self.collect.call_args.kwargs['chosen']['name'])
        self.assertEqual(1, self.collect.call_count)

    def test_all_releases_build_and_collect_each_variant_once(self):
        with patch.dict(os.environ, ANDROID_BUILD_VARIANT='all'):
            ci.build_from_info(self.root, 'release')
        self.assertEqual(['gigaamRelease', 'parakeetRelease', 'tinyasrRelease'],
                         [call.kwargs['chosen']['name'] for call in self.collect.call_args_list])
        self.assertEqual(3, sum('assemble' in call.args[1][0] for call in self.gradle.call_args_list))

    def test_unknown_variant_does_not_start_a_build(self):
        with patch.dict(os.environ, ANDROID_BUILD_VARIANT='typo'), self.assertRaises(ValueError):
            ci.build_from_info(self.root, 'release')
        self.gradle.assert_not_called()
        self.collect.assert_not_called()

    def test_single_debug_copies_only_selected_versioned_apk(self):
        row = next(row for row in self.info['variants'] if row['name'] == 'parakeetDebug')
        apk_dir = self.root / row['apkDirectory']
        apk_dir.mkdir(parents=True)
        (apk_dir / 'app.apk').write_bytes(b'selected debug APK')
        (apk_dir / 'output-metadata.json').write_text(json.dumps(dict(
            applicationId=row['applicationId'], elements=[dict(outputFile='app.apk',
            versionName=row['versionName'], versionCode=row['versionCode'])])))
        artifacts = self.root / 'artifacts'
        with patch.dict(os.environ, READER_ARTIFACTS_DIR=str(artifacts)), patch.object(ci, 'ARTIFACTS_ROOT', artifacts, create=True):
            ci.build_from_info(self.root, 'debug')
        files = [path for path in artifacts.rglob('*.apk')]
        self.assertEqual([artifacts / 'debug/1.2.3-parakeet/example-1.2.3-parakeet-debug.apk'], files)
        self.assertEqual(b'selected debug APK', files[0].read_bytes())
        self.assertEqual([[':app:assembleParakeetDebug']], [call.args[1] for call in self.gradle.call_args_list])
        self.collect.assert_not_called()
