#!/usr/bin/env python3
"""Verify versioned source notices without downloading models or building APKs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent / 'lib'))
import build_info as bi
from runtime_licenses import runtime_assets


def runtime_notices(root):
    if (root / 'tools/lib/runtime_licenses.py').is_file():
        for variant in ('gigaam', 'parakeet', 'tinyasr', 'tinyasr-small', 'tinyasr-medium', 'tinyasr-large'):
            assets = runtime_assets(root, variant)
            runtime = json.loads(assets['licenses/manifest.json'])
            if [m['component'] for m in runtime['models']] != [variant.split('-')[0]]:
                raise ValueError(f'Unexpected model in {variant} notice inventory')
            yield runtime, assets['licenses/THIRD_PARTY_NOTICES.txt'].decode()
    else:
        # Older sources retain a static runtime inventory.
        assets = root / 'app/src/main/assets/licenses'
        yield json.loads((assets / 'manifest.json').read_bytes()), (assets / 'THIRD_PARTY_NOTICES.txt').read_text()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument('--resolved', type=Path, help='Optional Gradle license-inventory JSON to compare resolved Maven coordinates/scopes')
    args = parser.parse_args()
    root = args.repo.resolve()
    manifest = json.loads((root / 'licenses/manifest.json').read_text())
    public = bi.bootstrap(root)
    if public is not None:
        version, code = public['versionName'], int(public['versionCode'])
    else:
        app = (root / 'app/build.gradle.kts').read_text()
        version_match = re.search(r'versionName\s*=\s*"([^"]+)"', app)
        code_match = re.search(r'versionCode\s*=\s*(\d+)', app)
        if version_match is None or code_match is None:
            raise ValueError('Cannot determine application version from source')
        version, code = version_match[1], int(code_match[1])
    if (manifest['versionName'], manifest['versionCode']) != (version, code):
        raise ValueError('Application version and license inventory disagree')
    checked = set()

    def check(row):
        relative = row['path']
        path = (root / relative).resolve()
        if not path.is_relative_to(root) or not path.is_file():
            raise ValueError(f'License input missing or outside repository: {relative}')
        actual = hashlib.sha256(path.read_bytes()).hexdigest()
        if actual != row['sha256']:
            raise ValueError(f'License input changed: {relative}')
        checked.add(relative)

    if manifest.get('application_license'):
        check(manifest['application_license'])
    for row in manifest['license_texts'].values():
        check(row)
    components = manifest['components']
    identifiers = [row['component'] for row in components]
    if len(identifiers) != len(set(identifiers)):
        raise ValueError('Duplicate Maven coordinates in license inventory')
    for component in components:
        if not component['license_ids']:
            raise ValueError(f'Unidentified license: {component["component"]}')
        for identifier in component['license_ids']:
            if identifier.startswith('LicenseRef-'):
                if not component['notices']:
                    raise ValueError(f'Custom license text missing: {component["component"]}')
            elif identifier not in manifest['license_texts']:
                raise ValueError(f'License text missing: {identifier}')
        for row in component['notices']:
            check(row)
    for row in manifest['native_and_model_notices']:
        check(row)
    for path, row in manifest.get('native_provenance', {}).items():
        check(dict(row, path=path))
    inline = manifest.get('native_inline_notices')
    if inline:
        check(inline)
        for header in inline['headers']:
            for source in header['source_files']:
                check(source)
    expected = [row for row in components if 'runtime' in row['scopes']]
    for runtime, text in runtime_notices(root):
        if (runtime['versionName'], runtime['versionCode']) != (version, code):
            raise ValueError('Bundled runtime notice version disagrees with application')
        if runtime['components'] != expected:
            raise ValueError('Bundled runtime license inventory is stale')
        if f'Golos {version} (versionCode {code})' not in text:
            raise ValueError('Bundled notice header is stale')
    if args.resolved:
        resolved = json.loads(args.resolved.read_text())
        if resolved['unresolved']:
            raise ValueError('Resolved Maven graph contains unresolved dependencies')
        expected = {row['component']: sorted(row['scopes']) for row in components}
        actual = {key: sorted(row['scopes']) for key, row in resolved['components'].items()}
        if expected != actual:
            raise ValueError('Resolved Maven graph and license inventory disagree; refresh release notices')
    print(f'Golos {version}/{code}: {len(components)} Maven components; {len(checked)} retained license/source inputs verified')


if __name__ == '__main__':
    main()
