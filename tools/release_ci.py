#!/usr/bin/env python3
"""Build provenance, isolated signing inputs and verified GitHub release artifacts."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import urllib.parse
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent / "lib"))
import build_info as bi
from runtime_licenses import runtime_assets

PROJECT = 'golos'
CONTROL_ROOT = Path(__file__).resolve().parents[1]
ROOT = Path(os.environ.get('GOLOS_SOURCE_DIRECTORY', os.environ.get('CI_SOURCE_DIRECTORY', str(CONTROL_ROOT)))).resolve()
ARTIFACTS_ROOT = Path(os.environ.get('GOLOS_ARTIFACTS_DIR', str(CONTROL_ROOT / 'artifacts'))).resolve()
CATALOG_PATH = 'tools/release-history.json'
INIT_PATH = 'tools/release-signing.init.gradle'
REPOSITORIES_PATH = 'tools/gradle/repositories.init.gradle'
LINT_PATH = 'tools/gradle/lint-policy.init.gradle'
TEST_PATH = 'tools/tests'
ABIS = {'arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'}
EXPECTED_CERT = 'cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a'


def run(args, **kwargs):
    return subprocess.run([str(a) for a in args], check=True, **kwargs)


def git(root, *args):
    return subprocess.check_output(['git', '-c', 'safe.directory=' + str(root), '-C', str(root), *args], text=True, stderr=subprocess.PIPE).strip()


def source_tool(root, name):
    """New controllers also build immutable sources from before the tools/ migration."""
    for directory in ('tools', 'scripts'):
        candidate = root / directory / name
        if candidate.is_file():
            return candidate
    return root / 'tools' / name


def identity(root=ROOT):
    public = bi.bootstrap(root)
    if public is not None:
        return bi.apply_identity(public, '404reader' if PROJECT == 'reader404' else 'Golos', EXPECTED_CERT)
    build = (root / 'app/build.gradle.kts').read_text()
    version = re.search(r'versionName\s*=\s*"([^"]+)"', build)[1]
    code = int(re.search(r'versionCode\s*=\s*(\d+)', build)[1])
    return {'project': 'Golos', 'version': version, 'code': code,
            'package': 'com.dimowner.audiorecorder', 'certificate': EXPECTED_CERT}


def validate_tag(tag, root=ROOT, allow_new=False):
    info = identity(root)
    if not re.fullmatch(r'v\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', tag or '') or tag != 'v' + info['version']:
        raise ValueError('Release tag must be v' + info['version'])
    commit = git(root, 'rev-parse', 'HEAD')
    new_tag = False
    try:
        target = git(root, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}')
    except subprocess.CalledProcessError:
        if not allow_new:
            raise ValueError('Release tag does not exist') from None
        new_tag = True
    else:
        if target != commit:
            raise ValueError('Checkout must match the existing release tag')
    return dict(info, tag=tag, source_commit=commit, new_tag=new_tag)


def secret_names():
    return ['GOLOS_RELEASE_KEYSTORE_BASE64', 'GOLOS_RELEASE_STORE_PASSWORD',
            'GOLOS_RELEASE_KEY_ALIAS', 'GOLOS_RELEASE_KEY_PASSWORD']


def preflight(env=None, root=ROOT):
    env = os.environ if env is None else env
    missing = [name for name in secret_names() if not env.get(name)]
    if not env.get('GOLOS_RELEASE_CERT_SHA256'):
        missing.append('GOLOS_RELEASE_CERT_SHA256')
    elif env['GOLOS_RELEASE_CERT_SHA256'].strip().lower() != identity(root)['certificate']:
        raise ValueError('GOLOS_RELEASE_CERT_SHA256 differs from the Golos release certificate')
    if missing:
        raise ValueError('Configure Actions secrets/variables: ' + ', '.join(missing))


def cleanup(directory, env=None):
    env = os.environ if env is None else env
    path = Path(directory).resolve()
    temporary = Path(env['RUNNER_TEMP']).resolve()
    if path.parent != temporary or not path.name.startswith(PROJECT + '-signing-'):
        raise ValueError('Refusing to remove an unowned signing directory')
    shutil.rmtree(path, ignore_errors=True)


def prepare_signing(env=None, root=ROOT):
    env = os.environ if env is None else env
    preflight(env, root)
    directory = Path(tempfile.mkdtemp(prefix=PROJECT + '-signing-', dir=env['RUNNER_TEMP']))
    directory.chmod(0o700)
    key = directory / 'release.p12'
    cert = directory / 'certificate.der'
    try:
        data = base64.b64decode(''.join(env[secret_names()[0]].split()), validate=True)
        if not data:
            raise ValueError('Empty release keystore')
        with key.open('xb') as output:
            key.chmod(0o600)
            output.write(data)
        result = subprocess.run([str(Path(env['JAVA_HOME']) / 'bin/keytool'), '-exportcert',
                                 '-storetype', 'PKCS12', '-keystore', str(key),
                                 '-storepass:env', secret_names()[1], '-alias', env[secret_names()[2]],
                                 '-file', str(cert)], env=dict(env), capture_output=True, check=False)
        if result.returncode or not cert.is_file():
            raise ValueError('Cannot export release certificate; check keystore/password/alias secrets')
        if hashlib.sha256(cert.read_bytes()).hexdigest() != identity(root)['certificate']:
            raise ValueError('Release keystore certificate mismatch')
        return directory, key
    except BaseException:
        cleanup(directory, env)
        raise


def checksum(path):
    with Path(path).open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def check_elf(stream):
    header = stream.read(64)
    if header[:4] != b'\x7fELF':
        raise ValueError('Invalid native library')
    if header[4] != 2:
        return
    if header[5] != 1:
        raise ValueError('Unexpected ELF byte order')
    offset = struct.unpack_from('<Q', header, 32)[0]
    size, count = struct.unpack_from('<HH', header, 54)
    stream.seek(offset)
    for _ in range(count):
        record = stream.read(size)
        if struct.unpack_from('<I', record)[0] == 1 and struct.unpack_from('<Q', record, 48)[0] < 16384:
            raise ValueError('64-bit native library does not support 16 KiB pages')


def verify_tinyasr(archive, root, abis):
    """Verify the regular INT8 flavor against the selected sources, including historical checkouts."""
    pins = bi.constants(source_tool(root, 'tinyasr/prepare.py'))
    assets = {
        'assets/models/en-ru-uk.tzf': pins['MEDIUM_SHA256'],
        'assets/models/silero_vad.onnx': pins['VAD_SHA256'],
        'assets/licenses/tinyasr-model.txt': pins['LICENSE_HASH'],
        'assets/licenses/tinyasr-engine.txt': pins['ENGINE_LICENSE_HASH'],
        'assets/licenses/tinyasr-silero-vad.txt': checksum(root / 'third_party/transcribe.cpp/src/third_party/silero_vad/LICENSE'),
    }
    if 'LID_SHA256' in pins:
        assets['assets/models/tinylid.bin'] = pins['LID_SHA256']
    files = archive.namelist()
    models = [n for n in files if n.startswith('assets/models/') and n.endswith(('.tzf', '.onnx', '.gguf', '.bin'))]
    if sorted(models) != sorted(n for n in assets if n.startswith('assets/models/')):
        raise ValueError('Unexpected TinyASR model files')
    for path, digest in assets.items():
        if files.count(path) != 1:
            raise ValueError('Missing or duplicated TinyASR asset: ' + path)
        with archive.open(path) as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                raise ValueError('TinyASR asset checksum mismatch: ' + path)
    if b'per-row INT8' not in archive.read('assets/licenses/tinyasr.txt'):
        raise ValueError('Missing TinyASR Medium export attribution')
    libraries = [n for n in files if n.startswith('lib/') and n.endswith('/libgolos_tinyasr.so')]
    if sorted(libraries) != sorted(f'lib/{abi}/libgolos_tinyasr.so' for abi in abis):
        raise ValueError('Unexpected TinyASR ABI set')
    if any(n.startswith('lib/') and '/librecorder_transcribe' in n for n in files):
        raise ValueError('GGUF runtime in TinyASR APK')


def verify_speech_assets(archive, root, model, abis):
    if model == 'tinyasr':
        verify_tinyasr(archive, root, abis)
    elif model:
        libraries = [name for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')]
        if any(name.endswith('/libgolos_tinyasr.so') for name in libraries):
            raise ValueError('TinyASR runtime in GGUF APK')
        values = bi.constants(source_tool(root, 'fetch-' + model + '-model.py'))
        filename = values['NAME'] if model == 'gigaam' else 'parakeet-ultra-Q8_0.gguf'
        models = [name for name in archive.namelist() if name.startswith('assets/models/')
                  and name.endswith(('.gguf', '.tzf', '.onnx'))]
        if models != ['assets/models/' + filename]:
            raise ValueError('APK contains the wrong speech model')
        model_info = archive.getinfo(models[0])
        with archive.open(models[0]) as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        if model_info.file_size != values['SIZE'] or digest != values['SHA256']:
            raise ValueError('Packaged speech model checksum mismatch')
        for abi in abis:
            if 'lib/' + abi + '/librecorder_transcribe.so' not in libraries:
                raise ValueError('Speech engine missing for ' + abi)
        if 'lib/arm64-v8a/librecorder_transcribe_vulkan.so' not in libraries:
            raise ValueError('ARM64 Vulkan runtime is missing')
    verify_source_assets(archive, root, model)


def verify_apk(apk, model=None, root=ROOT, sdk=None):
    info = identity(root)
    sdk = Path(sdk or os.environ['ANDROID_HOME']) / 'build-tools/36.0.0'
    badging = subprocess.check_output([str(sdk / 'aapt2'), 'dump', 'badging', str(apk)], text=True)
    for expected in [f"name='{info['package']}'", f"versionName='{info['version']}'",
                     f"versionCode='{info['code']}'", "minSdkVersion:'26'"]:
        if expected not in badging:
            raise ValueError('APK identity mismatch: ' + expected)
    if 'application-debuggable' in badging:
        raise ValueError('Debug APK cannot be released')
    signature = subprocess.check_output([str(sdk / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk)], text=True)
    certificates = re.findall(r'Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]+)', signature)
    if [value.lower() for value in certificates] != [info['certificate']]:
        raise ValueError('APK release certificate mismatch')
    run([sdk / 'zipalign', '-c', '-P', '16', '4', apk], capture_output=True)
    with zipfile.ZipFile(apk) as archive:
        libraries = [name for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')]
        if libraries and {name.split('/')[1] for name in libraries} != ABIS:
            raise ValueError('Release APK must contain all four ABIs')
        for name in libraries:
            with archive.open(name) as stream:
                check_elf(stream)
        verify_speech_assets(archive, root, model, ABIS)

    return signature


def release_directory(root=ROOT):
    return ARTIFACTS_ROOT / bi.bundle_name(identity(root)['version'])


def save_reports(root=ROOT, scope='checks'):
    destination = ARTIFACTS_ROOT / 'reports' / bi.bundle_name(identity(root)['version']) / scope
    for name in ('reports', 'test-results'):
        source = root / 'app/build' / name
        if source.is_dir():
            shutil.copytree(source, destination / name, dirs_exist_ok=True)
    return destination


def build_tools(root=ROOT):
    result = historical_build_tools(root)
    if bi.bootstrap(root) is not None:
        data = bi.load(root)
        sdk = data['sdk']
        result['declared'].update(gradle=data['tools']['gradle'], agp=data['tools']['agp'],
            kotlin=data['tools']['kotlin'], compile_sdk=sdk['compile'], min_sdk=sdk['min'],
            target_sdk=sdk['target'], ndk=sdk['ndk'], cmake=sdk['cmake'], jvm_target=sdk['jvmTarget'])
    return result


def historical_build_tools(root=ROOT):
    """Record declared build inputs separately from the tools actually running CI."""
    build = (root / 'app/build.gradle.kts').read_text()
    wrapper = (root / 'gradle/wrapper/gradle-wrapper.properties').read_text()
    catalog = (root / 'gradle/libs.versions.toml').read_text()
    def declared(pattern, text):
        match = re.search(pattern, text)
        return match[1] if match else None
    java = subprocess.run([str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-version'],
                          capture_output=True, text=True, check=True)
    sdk = Path(os.environ['ANDROID_HOME'])
    def revision(path):
        if not path.is_file():
            return None
        return declared(r'(?m)^Pkg.Revision\s*=\s*(.+)$', path.read_text())
    return {
        'declared': {
            'gradle': declared(r'gradle-([0-9.]+)-', wrapper),
            'gradle_distribution_sha256': declared(r'(?m)^distributionSha256Sum=(.+)$', wrapper),
            'agp': declared(r'androidGradlePlugin\s*=\s*"([^"]+)"', catalog),
            'kotlin': declared(r'(?m)^kotlin\s*=\s*"([^"]+)"', catalog),
            'compile_sdk': profile(root)['sdk'],
            'min_sdk': declared(r'minSdk\s*=\s*(\d+)', build),
            'target_sdk': declared(r'targetSdk\s*=\s*(\d+)', build),
            'ndk': declared(r'ndkVersion\s*=\s*"([^"]+)"', build),
            'cmake': declared(r'version\s*=\s*"(3\.[0-9.]+)"', build),
            'jvm_target': declared(r'targetCompatibility\s*=\s*JavaVersion.VERSION_(\d+)', build),
        },
        'runtime': {
            'java': declared(r'(?m)^(?:openjdk|java) version "([0-9A-Za-z._+-]+)"', java.stderr + java.stdout),
            'python': platform.python_version(),
            'android_build_tools': revision(sdk / 'build-tools/36.0.0/source.properties'),
            'ndk': revision(sdk / 'ndk/28.2.13676358/source.properties'),
            'cmake': revision(sdk / 'cmake/3.22.1/source.properties'),
        },
    }


def model_flavors(root=ROOT):
    return bool(re.search(r'create\s*\(\s*"gigaam"\s*\)', (root / 'app/build.gradle.kts').read_text()))


def variant(root, model=None, build_type='release'):
    """Describe AGP's ordinary task/output names for this selected source tree."""
    if model_flavors(root):
        if model not in profile(root)['models']:
            raise ValueError('Select one of the declared model flavors')
        name = model + build_type.capitalize()
        directory = model + '/' + build_type
    else:
        # Historical tags used config flavors and a per-invocation model property.
        name = ('releaseConfig' if build_type == 'release' else 'debugConfig') + build_type.capitalize()
        directory = ('releaseConfig' if build_type == 'release' else 'debugConfig') + '/' + build_type
    return {'name': name, 'task': name[0].upper() + name[1:],
            'apk_directory': root / 'app/build/outputs/apk' / directory,
            'mapping': root / 'app/build/outputs/mapping' / name / 'mapping.txt'}


def artifact_stem(root, model=None):
    version = identity(root)['version']
    if model and model_flavors(root):
        return 'golos-' + version + '-' + model + '-universal'
    return 'golos-' + model + '-release-universal' if model else 'Golos-' + version


def collect(model=None, root=ROOT, chosen=None):
    info = identity(root)
    if chosen:
        model = chosen['flavors'].get('speechModel')
    selected = {'apk_directory': root / chosen['apkDirectory'], 'mapping': root / chosen['mappingFile']} if chosen else variant(root, model)
    base = selected['apk_directory']
    metadata = json.loads((base / 'output-metadata.json').read_text())
    if metadata['applicationId'] != info['package'] or len(metadata['elements']) != 1:
        raise ValueError('Unexpected APK outputs')
    entry = metadata['elements'][0]
    if (entry['versionName'], entry['versionCode']) != (info['version'], info['code']):
        raise ValueError('APK output metadata version mismatch')
    apk = (base / entry['outputFile']).resolve()
    if not apk.is_relative_to(base.resolve()):
        raise ValueError('APK path escapes build output')
    signature = verify_apk(apk, model, root)
    output = release_directory(root)
    output.mkdir(parents=True, exist_ok=True)
    stem = chosen['artifactStem'] if chosen else artifact_stem(root, model)
    destination = output / (stem + '.apk')
    if destination.exists():
        raise ValueError('Release artifact already exists: ' + destination.name)
    shutil.copy2(apk, destination)
    (output / (stem + '-signature.txt')).write_text(signature)
    shutil.copy2(selected['mapping'], output / (stem + '-mapping.txt'))
    with zipfile.ZipFile(apk) as archive:
        abis = sorted({name.split('/')[1] for name in archive.namelist()
                       if name.startswith('lib/') and name.endswith('.so')})
    receipt = dict(info, source_commit=git(root, 'rev-parse', 'HEAD'), controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'), model=model, variant=chosen['name'] if chosen else None,
                   apk=destination.name, sha256=checksum(destination), abis=abis, signature_verified=True)
    (output / (stem + '-build.json')).write_text(json.dumps(receipt, indent=2) + '\n')
    print('Verified release:', destination.name)


def private_source_path(name):
    path = Path(name)
    return ((path.parts and path.parts[0] in {'artifacts', 'local'}) or any(part in {'.git', '.signing', 'signing', '.toolchains', '.agents', '.codex', '.claude', '.cursor', '.gemini', '.opencode', '.aws', '.cache', '.gradle', '.kotlin', '__pycache__'} for part in path.parts)
            or path.name in {'AGENTS.md', 'CLAUDE.md', 'CODEX.md', 'GEMINI.md', 'SKILL.md', 'local.properties', 'release.properties', 'signing.properties', 'keystore.properties'}
            or path.suffix in {'.p12', '.pfx', '.jks', '.keystore'}
            or path.name == '.env' or (path.name.startswith('.env.') and path.name != '.env.example'))


def finish(root=ROOT):
    output = release_directory(root)
    info = identity(root)
    expected = ([row['artifactStem'] + '.apk' for row in requested_release_variants(root)] if bi.bootstrap(root) else
                ([artifact_stem(root, model) + '.apk' for model in profile(root)['models']] if profile(root)['models'] else ['Golos-' + info['version'] + '.apk']))
    if sorted(p.name for p in output.glob('*.apk')) != sorted(expected):
        raise ValueError('Release is missing required APKs')
    baseline = lint_baseline(root)
    if baseline:
        shutil.copy2(baseline, output / ('Golos-' + info['version'] + '-lint-baseline.xml'))
    # Retain the historical alpha artifact contract. Model releases keep QA reports
    # in the separate release-checks Actions artifact, outside the installable set.
    if not profile(root)['models']:
        for report in sorted((root / 'app/build/reports').glob('lint-results-*.xml')):
            shutil.copy2(report, output / ('Golos-' + info['version'] + '-' + report.name))
    dirty = bool(git(root, 'status', '--porcelain'))
    if dirty:
        bi.archive_working_sources(root, output / (info['project'] + '-' + info['version'] + '-sources.zip'), private_source_path)
    else:
        package_sources(output, root)
    for source in output.glob('*-sources.zip'):
        with zipfile.ZipFile(source) as archive:
            if any(private_source_path(name) for name in archive.namelist()):
                raise ValueError('Private/local files in source archive')
    rows = [json.loads(p.read_text()) for p in sorted(output.glob('*-build.json'))]
    if len(rows) != len(expected) or any(r['source_commit'] != git(root, 'rev-parse', 'HEAD') for r in rows):
        raise ValueError('Release provenance does not match checkout')
    internal_receipts = set(output.glob('*-build.json')) if profile(root)['models'] else set()
    files = [{'name': p.name, 'bytes': p.stat().st_size, 'sha256': checksum(p)}
             for p in sorted(output.iterdir()) if p.is_file() and p not in internal_receipts
             and p.name not in {'build.json', 'SHA256SUMS'}]
    (output / 'build.json').write_text(json.dumps(dict(info, schema=2, source_kind='working-tree' if dirty else 'commit', tag='v' + info['version'],
        source_commit=git(root, 'rev-parse', 'HEAD'), controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'),
        tools=build_tools(root), artifacts=rows, files=files, variant_selection=bi.selection()), indent=2) + '\n')
    for receipt in internal_receipts:
        receipt.unlink()
    files = sorted(p for p in output.iterdir() if p.is_file() and p.name != 'SHA256SUMS')
    (output / 'SHA256SUMS').write_text(''.join(checksum(p) + '  ' + p.name + '\n' for p in files))
    print('Ready release bundle:', output)


def verify_published_release(tag, names, output, repo):
    encoded = urllib.parse.quote(tag, safe='')
    release = json.loads(subprocess.check_output(
        ['gh', 'api', 'repos/' + repo + '/releases/tags/' + encoded], text=True))
    if (release['draft'] or release['tag_name'] != tag or
            release['prerelease'] != ('-' in tag[1:])):
        raise ValueError('Published release identity/status mismatch')
    assets = {asset['name']: asset for asset in release['assets']}
    if set(assets) != names or len(assets) != len(release['assets']):
        raise ValueError('Published release asset set mismatch')
    for name, asset in assets.items():
        expected = checksum(output / name)
        if asset.get('digest'):
            if asset['digest'] != 'sha256:' + expected:
                raise ValueError('Published release checksum mismatch: ' + name)
        else:
            # Older GitHub assets may have no server-side digest.
            with tempfile.TemporaryDirectory(prefix='golos-release-verify-', dir=output.parent) as temporary:
                run(['gh', 'release', 'download', tag, '--repo', repo,
                     '--pattern', name, '--dir', temporary])
                if checksum(Path(temporary) / name) != expected:
                    raise ValueError('Downloaded published asset checksum mismatch: ' + name)
    return release['html_url']


def publish(tag, root=ROOT, allow_new=False):
    if json.loads((release_directory(root) / 'build.json').read_text()).get('source_kind', 'commit') != 'commit':
        raise ValueError('Working-tree bundles cannot be published as tagged releases')
    info = validate_tag(tag, root, allow_new=allow_new)
    output = release_directory(root)
    receipt = json.loads((output / 'build.json').read_text())
    if receipt.get('controller_commit') != git(CONTROL_ROOT, 'rev-parse', 'HEAD'):
        raise ValueError('Downloaded controller provenance mismatch')
    if any(receipt[key] != info[key] for key in ['project', 'version', 'code', 'package', 'certificate', 'source_commit']):
        raise ValueError('Downloaded release provenance mismatch')
    sums = (output / 'SHA256SUMS').read_text().splitlines()
    names = set()
    for line in sums:
        digest, name = line.split('  ', 1)
        if Path(name).name != name or name in names or checksum(output / name) != digest:
            raise ValueError('Downloaded release checksum mismatch')
        names.add(name)
    if names != {p.name for p in output.iterdir() if p.is_file() and p.name != 'SHA256SUMS'}:
        raise ValueError('Unexpected release assets')
    repo = os.environ['GH_REPO']
    endpoint = 'repos/' + repo + '/git/ref/tags/' + urllib.parse.quote(tag, safe='')
    response = subprocess.run(['gh', 'api', endpoint], capture_output=True, text=True)
    if response.returncode:
        if not allow_new or 'HTTP 404' not in response.stderr:
            raise ValueError('Remote release tag is unavailable')
        reference = json.loads(subprocess.check_output(
            ['gh', 'api', '--method', 'POST', 'repos/' + repo + '/git/refs',
             '-f', 'ref=refs/tags/' + tag, '-f', 'sha=' + info['source_commit']], text=True))['object']
    else:
        reference = json.loads(response.stdout)['object']
    for _ in range(5):
        if reference['type'] == 'commit':
            break
        if reference['type'] != 'tag':
            raise ValueError('Unexpected remote tag target')
        reference = json.loads(subprocess.check_output(['gh', 'api', 'repos/' + repo + '/git/tags/' + reference['sha']], text=True))['object']
    if reference.get('type') != 'commit' or reference.get('sha') != info['source_commit']:
        raise ValueError('Remote tag changed after build')
    marker = '<!-- ci-release-source:' + info['source_commit'] + ' -->'
    body = release_notes(info['version']) + '\n\n' + marker
    if receipt.get('variant_selection', 'all') != 'all':
        body += '\n\nBuilt variant / Собранный вариант: `' + receipt['variant_selection'] + '`.'
    existing = subprocess.run(['gh', 'release', 'view', tag, '--json', 'isDraft,body'], capture_output=True, text=True)
    if existing.returncode == 0:
        release = json.loads(existing.stdout)
        if not release['isDraft'] or marker not in release['body']:
            raise ValueError('Refusing to replace a published or unrelated release')
    else:
        if 'not found' not in existing.stderr.lower() and 'HTTP 404' not in existing.stderr:
            raise ValueError('Cannot query existing GitHub release')
        command = ['gh', 'release', 'create', tag, '--verify-tag', '--draft', '--title', info['project'] + ' ' + info['version'],
                   '--notes-file', str(output / 'release-notes.md')]
        if '-' in info['version']:
            command.append('--prerelease')
        (output / 'release-notes.md').write_text(body + '\n')
        try:
            run(command)
        finally:
            (output / 'release-notes.md').unlink()
    run(['gh', 'release', 'upload', tag, *[str(p) for p in sorted(output.iterdir()) if p.is_file()], '--clobber'])
    run(['gh', 'release', 'edit', tag, '--draft=false'])
    url = verify_published_release(tag, names | {'SHA256SUMS'}, output, repo)
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as summary:
            summary.write('release_url=' + url + '\n')
    print('Published and verified:', url)
    return url


def write_summary(phase, root=ROOT, env=None):
    """Use only allowlisted public metadata; never dump the build environment."""
    env = os.environ if env is None else env
    if not env.get('GITHUB_STEP_SUMMARY'):
        return
    repo = env.get('GITHUB_REPOSITORY', '')
    server = env.get('GITHUB_SERVER_URL', 'https://github.com')
    def commit_link(sha):
        if re.fullmatch(r'[0-9a-f]{40}', sha or '') and re.fullmatch(r'[\w.-]+/[\w.-]+', repo):
            return '[' + sha + '](' + server + '/' + repo + '/commit/' + sha + ')'
        return 'not selected'
    version = env.get('RELEASE_VERSION', '')
    report = ARTIFACTS_ROOT / bi.bundle_name(version, env.get('ANDROID_BUILD_VARIANT', 'all')) / 'build.json' if re.fullmatch(r'\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', version) else None
    receipt = json.loads(report.read_text()) if report is not None and report.is_file() else {}
    lines = ['## ' + ('CI' if phase == 'ci' else 'Release ' + phase), '',
             '- Repository: `' + repo + '`',
             '- Tag: `' + env.get('RELEASE_TAG', '') + '`',
             '- Version: `' + env.get('RELEASE_VERSION', receipt.get('version', 'not selected')) + '`',
             '- versionCode: `' + str(env.get('RELEASE_CODE', receipt.get('code', 'not selected'))) + '`',
             '- Source: ' + commit_link(env.get('RELEASE_SOURCE_COMMIT', receipt.get('source_commit', ''))),
             '- Controller: ' + commit_link(env.get('RELEASE_CONTROLLER_COMMIT', receipt.get('controller_commit', ''))),
             '- Trigger: `' + env.get('GITHUB_EVENT_NAME', '') + '`; attempt `' + env.get('GITHUB_RUN_ATTEMPT', '') + '`',
             '- Job outcome before summary: `' + env.get('SUMMARY_JOB', 'unknown') + '`', '']
    if phase != 'ci':
        requested = env.get('RELEASE_PUBLISH', '')
        lines += ['- Publication requested: `' + (requested if requested in {'true', 'false'} else 'not specified') + '`', '']
    lines += ['- Variant selection: `' + bi.selection(env.get('ANDROID_BUILD_VARIANT', 'all')) + '`', '']
    statuses = [('Source selection', 'SUMMARY_SOURCE'), ('Signing configuration', 'SUMMARY_PREFLIGHT'),
                ('Unit tests / lint / licenses', 'SUMMARY_CHECKS'),
                ('Signing key verification', 'SUMMARY_SIGNING'), ('Build / APK verification', 'SUMMARY_BUILD'),
                ('Private key cleanup', 'SUMMARY_CLEANUP'),
                ('Source archive / SHA256SUMS', 'SUMMARY_PACKAGE'), ('Artifact upload', 'SUMMARY_UPLOAD')]
    if phase == 'publish':
        statuses = [('Release build job', 'SUMMARY_BUILD'), ('Publication / remote checksum verification', 'SUMMARY_PUBLISH')]
    elif phase == 'ci':
        statuses = [('Unit tests / lint / licenses', 'SUMMARY_CHECKS'), ('Debug APK assembly', 'SUMMARY_DEBUG')]
    lines += ['| Stage | Outcome |', '| --- | --- |']
    lines += ['| ' + label + ' | ' + env.get(key, 'skipped') + ' |' for label, key in statuses]
    if phase != 'ci' and receipt.get('artifacts'):
        lines += ['', '### Verified APKs', '', '| APK | Model | ABIs | SHA-256 |', '| --- | --- | --- | --- |']
        for artifact in receipt['artifacts']:
            lines += ['| `' + artifact['apk'] + '` | ' + str(artifact.get('model') or 'none') + ' | ' +
                      ', '.join(artifact.get('abis', [])) + ' | `' + artifact['sha256'] + '` |']
        lines += ['', '- APK signatures: verified against certificate `' + receipt['certificate'] + '`.',
                  '- `SHA256SUMS`: included in the verified build artifact.']
    if phase == 'publish' and env.get('SUMMARY_PUBLISH') == 'success' and env.get('RELEASE_URL'):
        lines += ['', '[Published release](' + env['RELEASE_URL'] + ') — remote assets and checksums verified.']
    elif phase != 'ci':
        lines += ['', 'Publication has not been confirmed by this job.']
    if phase == 'ci':
        lines += ['', '- Debug variants follow the explicit selection; ABI checks use the project profile.',
                  'No release key is available to this workflow. Release assembly and publication use the separate Release workflow.']
    lines += ['', 'Device tests are not part of this workflow. APK inspection does not prove GPU operation or runtime on every ABI.', '']
    with open(env['GITHUB_STEP_SUMMARY'], 'a') as destination:
        destination.write('\n'.join(lines))


def profile(root=ROOT):
    """Read the build contract from the selected snapshot, never from its label."""
    public = bi.bootstrap(root)
    if public is not None:
        models = []
        if (root / 'app/build/reports/build-info.json').is_file():
            models = sorted({v['flavors']['speechModel'] for v in bi.load(root)['variants'] if 'speechModel' in v['flavors']})
        return dict(sdk=public['compileSdk'] + '.' + public['compileSdkMinor'], models=models, native=public['native'])
    build = (root / ('app/build.gradle' if PROJECT == 'reader404' else 'app/build.gradle.kts')).read_text()
    if PROJECT == 'reader404':
        api = re.search(r'compileSdk\s+(\d+)', build)
        if api is None:
            api = re.search(r'release\((\d+)\)', build)
        minor = re.search(r'minorApiLevel\s*=\s*(\d+)', build)
    else:
        api = re.search(r'compileSdk\s*=\s*(\d+)', build)
        minor = re.search(r'compileSdkMinor\s*=\s*(\d+)', build)
    if api is None:
        raise ValueError('Cannot determine compile SDK from source')
    sdk = api[1] + ('.' + minor[1] if minor and minor[1] != '0' else '')
    models = ['gigaam', 'parakeet'] if PROJECT == 'golos' and ('val selectedSpeechModel' in build or model_flavors(root)) else []
    return {'sdk': sdk, 'models': models}


def resolve_source(tag, controller=CONTROL_ROOT, allow_new=False):
    if not tag.startswith('v'):
        tag = 'v' + tag
    if not re.fullmatch(r'v\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', tag):
        raise ValueError('Invalid release tag')
    version = tag[1:]
    try:
        commit = git(controller, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}')
        new_tag = False
    except subprocess.CalledProcessError:
        if not allow_new:
            raise ValueError('Release tag does not exist') from None
        new_tag = True
        catalog = json.loads((controller / CATALOG_PATH).read_text())
        entry = catalog['releases'].get(version)
        if entry is not None and entry.get('commit'):
            commit = git(controller, 'rev-parse', '--verify', entry['commit'] + '^{commit}')
            if commit != entry['commit']:
                raise ValueError('Historical source must be pinned to a full commit')
        elif identity(controller)['version'] == version:
            # The current release cannot contain its own commit SHA in its tree.
            commit = git(controller, 'rev-parse', 'HEAD')
        else:
            raise ValueError('No source snapshot for release ' + version)
    return {'tag': tag, 'source_commit': commit, 'new_tag': new_tag,
            'controller_commit': git(controller, 'rev-parse', 'HEAD')}


def checkout_source(commit, destination=ROOT, controller=CONTROL_ROOT):
    if not re.fullmatch(r'[0-9a-f]{40}', commit or ''):
        raise ValueError('Expected full source commit')
    if destination.resolve() == controller.resolve() or destination.exists():
        raise ValueError('Source checkout must use a fresh separate directory')
    # Detached worktree keeps the controller available even if the old tree has no CI scripts.
    run(['git', '-C', controller, 'worktree', 'add', '--detach', destination, commit], capture_output=True)


def prepare_source(tag, root=ROOT, controller=CONTROL_ROOT, allow_new=False):
    info = resolve_source(tag, controller, allow_new)
    checkout_source(info['source_commit'], root, controller)
    actual = validate_tag(info['tag'], root, allow_new=allow_new)
    # Existing tags are authoritative, including the already published Golos alpha.1.
    if actual['new_tag'] != info['new_tag']:
        raise ValueError('Release tag changed while resolving source')
    catalog = json.loads((controller / CATALOG_PATH).read_text())['releases']
    entry = catalog.get(actual['version'])
    if entry is not None and actual['code'] != entry['code']:
        raise ValueError('Source versionCode differs from release catalog')
    details = profile(root)
    result = dict(actual, controller_commit=info['controller_commit'], sdk=details['sdk'], bundle_name=bi.bundle_name(actual['version']))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            for key, value in result.items():
                output.write(key + '=' + (str(value).lower() if isinstance(value, bool) else str(value)) + '\n')
    print('Selected', actual['project'], actual['version'], 'source', actual['source_commit'], 'SDK', details['sdk'])
    return result


def lint_baseline(root):
    build = (root / 'app/build.gradle.kts').read_text()
    if 'baseline = file("lint-baseline.xml")' not in build:
        return None
    path = root / 'app/lint-baseline.xml'
    if not path.is_file() or path.is_symlink():
        raise ValueError('Versioned lint baseline is missing')
    expected = git(root, 'rev-parse', 'HEAD:app/lint-baseline.xml')
    if git(root, 'hash-object', str(path)) != expected:
        raise ValueError('Lint baseline differs from the selected source')
    return path

def source_cache(root):
    """Keep generated controller data outside immutable historical checkouts."""
    key = hashlib.sha256(str(Path(root).resolve()).encode()).hexdigest()[:16]
    return CONTROL_ROOT / '.cache/build/sources' / key


def gradle(root, tasks, signed=False, model=None, extra=()):
    if bi.bootstrap(root) is None and bi.selection() != 'all':
        raise ValueError('Historical tags use --variant all; individual selection requires writeBuildInfo')
    env = dict(os.environ)
    env['CI_SIGNED_BUILD'] = 'true' if signed else 'false'
    cache = source_cache(root)
    temporary = cache / 'tmp'
    test_temporary = CONTROL_ROOT / '.cache/tests' / cache.name / 'robolectric-tmp'
    temporary.mkdir(parents=True, exist_ok=True)
    env['TMPDIR'] = str(temporary)
    env.setdefault('CMAKE_BUILD_PARALLEL_LEVEL', '1')
    if signed and not env.get('GOLOS_RELEASE_PROPERTIES'):
        local_settings = CONTROL_ROOT / '.signing/release.properties'
        if local_settings.is_file():
            env['GOLOS_RELEASE_PROPERTIES'] = str(local_settings.resolve())
    lint_baseline(root)
    args = [root / 'gradlew', '--no-daemon', '--max-workers=1',
            '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Djava.io.tmpdir=' + str(temporary),
            '-Dgolos.test.tmpdir=' + str(test_temporary),
            '-Pkotlin.compiler.execution.strategy=in-process',
            '--init-script', CONTROL_ROOT / REPOSITORIES_PATH,
            '--init-script', CONTROL_ROOT / LINT_PATH,
            '--init-script', CONTROL_ROOT / INIT_PATH]
    if env.get('GOLOS_GRADLE_OFFLINE') == '1':
        args.append('--offline')
    if env.get('GOLOS_GRADLE_INIT_SCRIPT'):
        args.extend(['--init-script', env['GOLOS_GRADLE_INIT_SCRIPT']])
    if model and not model_flavors(root):
        args.append('-PspeechModel=' + model)
    args.extend(extra)
    run([*args, *tasks], cwd=root, env=env)


def refresh_build_info(root):
    if bi.bootstrap(root) is None:
        if bi.selection() != 'all':
            raise ValueError('Single-variant controller builds require the writeBuildInfo source contract; historical tags use all')
        return None
    gradle(root, [':app:writeBuildInfo'])
    return bi.load(root)


def requested_release_variants(root):
    return bi.variants(bi.load(root), 'release')


def build_from_info(root, mode):
    info = refresh_build_info(root)
    for chosen in bi.variants(info, mode):
        if mode == 'release':
            if chosen['compileTasks']:
                gradle(root, chosen['compileTasks'], signed=True)
            gradle(root, [chosen['lintTask']], signed=True)
            if chosen['minifyTask']:
                gradle(root, [chosen['minifyTask']], signed=True)
        gradle(root, [chosen['assembleTask']], signed=mode == 'release')
        if mode == 'release':
            collect(root=root, chosen=chosen)
            save_reports(root, chosen['flavors'].get('speechModel', chosen['name']))
        else:
            directory = root / chosen['apkDirectory']
            metadata = json.loads((directory / 'output-metadata.json').read_text())
            if metadata['applicationId'] != chosen['applicationId'] or len(metadata['elements']) != 1:
                raise ValueError('Debug identity differs from Gradle metadata')
            item = metadata['elements'][0]
            if (item['versionName'], item['versionCode']) != (chosen['versionName'], chosen['versionCode']):
                raise ValueError('Debug APK version differs from Gradle metadata')
            apk = (directory / item['outputFile']).resolve()
            if not apk.is_relative_to(directory.resolve()):
                raise ValueError('Debug APK path escapes build output')
            model = chosen['flavors'].get('speechModel')
            if model == 'tinyasr' or (model and (root / 'tools/lib/runtime_licenses.py').is_file()):
                with zipfile.ZipFile(apk) as archive:
                    verify_speech_assets(archive, root, model, {'arm64-v8a'})
            destination = (artifacts_root(root) if PROJECT == 'reader404' else ARTIFACTS_ROOT) / ('qa' if chosen['applicationId'].endswith('.qa') else 'debug') / bi.bundle_name(info['versionName'])
            destination.mkdir(parents=True, exist_ok=True)
            shutil.copy2(apk, destination / (chosen['artifactStem'] + '.apk'))
            print('Ready debug APK:', destination / (chosen['artifactStem'] + '.apk'))


def checks(root=ROOT):
    # Test the controller independently of the selected app's age.
    refresh_build_info(root)
    run(['python3', '-m', 'unittest', 'discover', '-s', CONTROL_ROOT / TEST_PATH,
         ], cwd=CONTROL_ROOT)
    if PROJECT == 'reader404':
        gradle(root, [':app:testDebugUnitTest'])
        gradle(root, [':app:lintDebug'])
    else:
        bounded = CONTROL_ROOT / 'gradle/bounded-tests.gradle'
        extra = ['--init-script', bounded] if bounded.is_file() else []
        if bi.bootstrap(root) is not None:
            for row in bi.variants(bi.load(root), 'debug'):
                if row['unitTestTask']:
                    gradle(root, [row['unitTestTask']], extra=extra)
                gradle(root, [row['lintTask']])
        else:
            model = 'gigaam' if profile(root)['models'] else None
            debug_task = variant(root, model, 'debug')['task']
            gradle(root, [':app:test' + debug_task + 'UnitTest'], model=model, extra=extra)
            gradle(root, [':app:lint' + debug_task], model=model)
        verifier = source_tool(root, 'verify-licenses.py')
        if verifier.is_file():
            run(['python3', verifier], cwd=root)
            inventory = root / 'gradle/license-inventory.gradle'
            if inventory.is_file():
                resolved = source_cache(root) / 'licenses/inventory.json'
                gradle(root, ['golosLicenseInventory'], extra=['--init-script', inventory, '-Dgolos.inventory.output=' + str(resolved)])
                run(['python3', verifier, '--resolved', resolved], cwd=root)


def build(root=ROOT):
    if bi.bootstrap(root) is not None:
        return build_from_info(root, 'release')
    if PROJECT == 'reader404':
        gradle(root, [':app:lintRelease'], signed=True)
        gradle(root, [':app:assembleRelease'], signed=True)
        collect(root=root)
    else:
        for model in profile(root)['models'] or [None]:
            task = variant(root, model)['task']
            gradle(root, [':app:compile' + task + 'Kotlin', ':app:compile' + task + 'JavaWithJavac'], signed=True, model=model)
            gradle(root, [':app:lint' + task], signed=True, model=model)
            gradle(root, [':app:minify' + task + 'WithR8'], signed=True, model=model)
            gradle(root, [':app:assemble' + task], signed=True, model=model)
            collect(model, root=root)
            save_reports(root, model or 'release')


def debug(root=ROOT, model='gigaam'):
    if bi.bootstrap(root) is not None:
        return build_from_info(root, 'debug')
    selected = model if profile(root)['models'] else None
    debug_variant = variant(root, selected, 'debug')
    gradle(root, [':app:assemble' + debug_variant['task']], model=selected)
    base = debug_variant['apk_directory']
    metadata = json.loads((base / 'output-metadata.json').read_text())
    info = identity(root)
    if metadata['applicationId'] != info['package'] + '.debug' or len(metadata['elements']) != 1:
        raise ValueError('Unexpected debug APK identity')
    entry = metadata['elements'][0]
    if (entry['versionName'], entry['versionCode']) != (info['version'], info['code']):
        raise ValueError('Debug APK version differs from source')
    apk = (base / entry['outputFile']).resolve()
    if not apk.is_relative_to(base.resolve()):
        raise ValueError('Debug APK path escapes build output')
    if selected:
        with zipfile.ZipFile(apk) as archive:
            abis = {name.split('/')[1] for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')}
            if abis != {'arm64-v8a'}:
                raise ValueError('Debug APK must contain ARM64 only')
    destination = ARTIFACTS_ROOT / 'debug' / info['version']
    destination.mkdir(parents=True, exist_ok=True)
    output = destination / ('golos-' + (selected + '-' if selected else '') + 'debug-' + ('arm64' if selected else 'universal') + '.apk')
    shutil.copy2(apk, output)
    print('Ready debug APK:', output)
    return output


def describe(root=ROOT):
    result = dict(identity(root), **profile(root), source_commit=git(root, 'rev-parse', 'HEAD'),
                  controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'),
                  artifacts_directory=str(release_directory(root)),
                  debug_directory=str(ARTIFACTS_ROOT / 'debug' / bi.bundle_name(identity(root)['version'])),
                  reports_directory=str(ARTIFACTS_ROOT / 'reports' / bi.bundle_name(identity(root)['version'])))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            for name, value in result.items():
                if not isinstance(value, list):
                    output.write(name + '=' + str(value) + '\n')
    print(json.dumps(result, indent=2))
    return result


def verify_runtime_licenses(archive, root, model):
    generated = runtime_assets(root, model)
    expected = {'assets/' + name for name in generated}
    inventory = json.loads(generated['licenses/manifest.json'])
    for item in inventory['models'] + inventory.get('auxiliary_models', []):
        expected.add('assets/models/' + item['file'])
    for notice in inventory['native_and_model_notices']:
        path = notice['path']
        if path.startswith('assets/'):
            expected.add(path)
        elif notice['scope'] == 'model':
            expected.add('assets/' + path.split('/assets/', 1)[1])
    if model.startswith('tinyasr'):
        expected.add('assets/licenses/tinyasr.txt')
    packaged = [name for name in archive.namelist() if name.startswith(('assets/licenses/', 'assets/models/'))]
    if len(set(packaged)) != len(packaged):
        raise ValueError(f'Duplicate model or license asset in {model} APK')
    if set(packaged) != expected:
        raise ValueError(f'Unexpected model or license inventory for {model}: {sorted(set(packaged) ^ expected)}')
    for name, data in generated.items():
        if archive.read('assets/' + name) != data:
            raise ValueError('Packaged license data mismatch: ' + name)


def verify_source_assets(archive, root, model=None):
    # Older tags package their checked-in notices verbatim.
    generated = model and (root / 'tools/lib/runtime_licenses.py').is_file()
    if generated:
        verify_runtime_licenses(archive, root, model)
    sources = [root / 'app/src/main/assets']
    if model:
        sources.append(root / 'app/src' / model / 'assets')
    for source in sources:
        if not source.exists():
            continue
        for asset in source.rglob('*'):
            if generated and asset.suffix == '.gguf':
                continue  # Already streamed and checked against the pinned model digest.
            if asset.is_file():
                name = 'assets/' + asset.relative_to(source).as_posix()
                with archive.open(name) as packaged:
                    if hashlib.file_digest(packaged, 'sha256').hexdigest() != checksum(asset):
                        raise ValueError('Packaged source asset mismatch: ' + name)


def package_sources(output, root=ROOT):
    archive = output / (identity(root)['project'] + '-' + identity(root)['version'] + '-sources.zip')
    run(['git', '-C', root, 'archive', '--format=zip', '--output', archive, 'HEAD'])
    with zipfile.ZipFile(archive) as source:
        if any(private_source_path(name) for name in source.namelist()):
            archive.unlink()
            raise ValueError('Private/local files tracked in source snapshot')
    return archive


def release_notes(version, controller=CONTROL_ROOT):
    name = ('docs/RELEASE_' + version + '_RU.md' if PROJECT == 'reader404'
            else 'docs/releases/' + version + '.md')
    path = controller / name
    if not path.is_file():
        raise ValueError('Release documentation missing: ' + name)
    return path.read_text().strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=['prepare', 'checkout', 'checks', 'build', 'release', 'debug', 'describe', 'validate', 'preflight', 'prepare-signing', 'cleanup', 'collect', 'finish', 'publish', 'summary'])
    parser.add_argument('--phase', choices=['build', 'publish', 'ci'], default='build')
    parser.add_argument('--variant', default=os.environ.get('ANDROID_BUILD_VARIANT', 'all'), help='all, a flavor, or a full Gradle variant name')
    parser.add_argument('--tag')
    parser.add_argument('--commit')
    parser.add_argument('--directory')
    parser.add_argument('--allow-new-tag', action='store_true')
    args = parser.parse_args()
    os.environ['ANDROID_BUILD_VARIANT'] = bi.selection(args.variant)
    if args.command == 'prepare':
        prepare_source(args.tag, allow_new=args.allow_new_tag)
    elif args.command == 'checkout':
        checkout_source(args.commit)
    elif args.command == 'checks':
        try:
            checks()
        finally:
            save_reports()
    elif args.command == 'build':
        build()
    elif args.command == 'release':
        if release_directory().exists():
            raise ValueError('Release output already exists; preserve it before starting another build.')
        build()
        finish()
    elif args.command == 'debug':
        debug()
    elif args.command == 'describe':
        describe()
    elif args.command == 'validate':
        info = validate_tag(args.tag, allow_new=args.allow_new_tag)
        if os.environ.get('GITHUB_OUTPUT'):
            with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                output.write('tag=' + info['tag'] + '\nversion=' + info['version'] + '\nsource_commit=' + info['source_commit'] + '\nnew_tag=' + str(info['new_tag']).lower() + '\n')
        print('Release:', info['project'], info['version'], info['source_commit'])
    elif args.command == 'preflight':
        preflight()
    elif args.command == 'prepare-signing':
        directory, key = prepare_signing()
        try:
            with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                output.write('directory=' + str(directory) + '\nstore_file=' + str(key) + '\n')
        except BaseException:
            cleanup(directory)
            raise
    elif args.command == 'cleanup':
        if args.directory:
            cleanup(args.directory)
    elif args.command == 'collect':
        if bi.bootstrap(ROOT):
            refresh_build_info(ROOT)
            for row in requested_release_variants(ROOT):
                collect(root=ROOT, chosen=row)
        else:
            collect(None if bi.selection() == 'all' else bi.selection())
    elif args.command == 'finish':
        finish()
    elif args.command == 'publish':
        publish(args.tag, allow_new=args.allow_new_tag)
    elif args.command == 'summary':
        write_summary(args.phase)


if __name__ == '__main__':
    main()
