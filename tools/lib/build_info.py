"""Public Gradle inputs and build-info.json; no third-party Python packages."""
import ast
import json
import os
from pathlib import Path
import re


def constants(path):
    values = {}
    for node in ast.parse(path.read_text()).body:
        if isinstance(node, ast.Assign) and isinstance(node.value, ast.Constant):
            for target in node.targets:
                if isinstance(target, ast.Name):
                    values[target.id] = ast.literal_eval(node.value)
    return values


def properties(root):
    path = Path(root) / 'gradle.properties'
    values = {}
    if path.is_file():
        for line in path.read_text().splitlines():
            line = line.strip()
            if line and not line.startswith(('#', '!')) and '=' in line:
                key, value = line.split('=', 1)
                values[key.strip()] = value.strip()
    return values


def bootstrap(root):
    """Read only SDK/identity inputs needed before Gradle/SDK setup."""
    values = properties(root)
    if values.get('app.buildInfoSchema') != '1':
        return None  # Immutable historical sources use their original build contract.
    names = ['slug', 'versionName', 'versionCode', 'applicationId', 'compileSdk', 'compileSdkMinor', 'minSdk', 'targetSdk']
    missing = [name for name in names if not values.get('app.' + name)]
    if missing:
        raise ValueError('Missing public Gradle properties: ' + ', '.join(missing))
    return {name: values['app.' + name] for name in names} | {'native': values.get('app.native') == 'true'}


def build_file(root):
    root = Path(root)
    return root / ('app/build.gradle.kts' if (root / 'app/build.gradle.kts').is_file() else 'app/build.gradle')


def selection(value=None):
    value = value if value is not None else os.environ.get('ANDROID_BUILD_VARIANT', 'all')
    if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]*', value):
        raise ValueError('Variant must be all, a flavor name, or a full Gradle variant name')
    return value


def bundle_name(version, chosen=None):
    chosen = selection(chosen)
    return version if chosen == 'all' else version + '-' + chosen


def load(root):
    root = Path(root)
    expected = bootstrap(root)
    if expected is None:
        raise ValueError('This source snapshot does not provide writeBuildInfo')
    path = root / 'app/build/reports/build-info.json'
    if not path.is_file():
        raise ValueError('Run :app:writeBuildInfo before using Gradle build information')
    data = json.loads(path.read_text())
    for key in ['slug', 'versionName', 'applicationId']:
        if data[key] != expected[key]:
            raise ValueError('Gradle build information disagrees with app.' + key)
    if data['versionCode'] != int(expected['versionCode']):
        raise ValueError('Gradle build information disagrees with app.versionCode')
    if data['schema'] != 1:
        raise ValueError('Unsupported Gradle build information schema')
    for key, source in [('min', 'minSdk'), ('target', 'targetSdk')]:
        if data['sdk'][key] != int(expected[source]):
            raise ValueError('Gradle SDK disagrees with app.' + source)
    if data['sdk']['compile'] != expected['compileSdk'] + '.' + expected['compileSdkMinor']:
        raise ValueError('Gradle compile SDK disagrees with public bootstrap inputs')
    return data


def variants(data, mode, chosen=None):
    chosen = selection(chosen)
    rows = [row for row in data['variants'] if row['buildType'] == mode]
    if chosen == 'all':
        return rows
    matches = [row for row in rows if chosen.lower() in {
        row['name'].lower(), '-'.join(row['flavors'].values()).lower()}]
    if not matches:
        # A full release/debug name also selects the counterpart with the same flavors.
        other = next((row for row in data['variants'] if row['name'].lower() == chosen.lower()), None)
        if other:
            matches = [row for row in rows if row['flavors'] == other['flavors']]
    if len(matches) != 1:
        raise ValueError('Unknown/ambiguous ' + mode + ' variant: ' + chosen + '; available: ' + ', '.join(row['name'] for row in rows))
    return matches


def apply_identity(data, project, certificate):
    return {'project': project, 'version': data['versionName'], 'code': int(data['versionCode']),
            'package': data['applicationId'], 'certificate': certificate}


def archive_working_sources(root, destination, private_path):
    """Package the actual local sources, including authorized uncommitted edits."""
    import subprocess
    import zipfile
    root = Path(root)
    names = subprocess.check_output(['git', '-c', 'safe.directory=' + str(root), '-C', str(root),
        'ls-files', '-z', '--cached', '--others', '--exclude-standard']).split(b'\0')
    with zipfile.ZipFile(destination, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for raw in sorted(set(names)):
            if not raw:
                continue
            name = raw.decode()
            path = root / name
            if path.is_file() and not private_path(name) and not name.startswith(('artifacts/', 'app/build/', 'build/')):
                archive.write(path, name)
    return destination
