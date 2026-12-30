"""Build the notice files for one Golos APK from the retained source inventory."""
import json
from pathlib import Path
import sys


def notice_text(path):
    # Text mode would normalize the CRLF sequences in several upstream notices.
    return path.read_bytes().decode('utf-8')


def runtime_assets(root, variant):
    inventory = json.loads((root / 'licenses/manifest.json').read_bytes())
    runtime = {k: inventory[k] for k in ('versionName', 'versionCode', 'application_license')}
    components = [c for c in inventory['components'] if 'runtime' in c['scopes']]
    runtime['components'] = components
    version = f"{inventory['application']} {runtime['versionName']} (versionCode {runtime['versionCode']})"
    app = runtime['application_license']
    common = [version, f"Copyright {app['upstream_copyright']}; upstream application attribution retained.",
              'Third-party runtime licenses and notices', '', '===== Application LICENCE =====',
              notice_text(root / app['path']), '']
    # Preserve every attribution path, grouping only byte-identical texts.
    paths = {}
    for component in components:
        common.append(f"{component['component']}: {', '.join(component['license_ids'])}")
        for notice in component['notices']:
            paths[notice['path']] = notice['sha256']
        for identifier in component['license_ids']:
            if identifier in inventory['license_texts']:
                license_text = inventory['license_texts'][identifier]
                paths[license_text['path']] = license_text['sha256']
    texts = {}
    for path, digest in sorted(paths.items()):
        texts.setdefault(digest, []).append(path)
    for group in texts.values():
        common.extend(['', *[f'===== {path} =====' for path in group],
                       notice_text(root / group[0])])

    assets = {'licenses/THIRD_PARTY_NOTICES.txt': '\n'.join(common).encode()}
    if variant in ('gigaam', 'parakeet'):
        model, = [m for m in inventory['models'] if m['component'] == variant]
        native = [n for n in inventory['native_and_model_notices'] if n['scope'] == 'native-source']
        notices = [n for n in inventory['native_and_model_notices']
                   if n['path'].startswith(f'app/src/{variant}/assets/models/')]
        if not notices:
            raise ValueError(f'Missing model notices for {variant}')
        inline = inventory['native_inline_notices']
        runtime.update(models=[model], native_and_model_notices=native + notices, native_inline_notices=inline)
        lines = [version, 'Native dependency licenses and notices']
        for row in native + [inline]:
            path = row['path']
            lines.extend(['', f'===== {path} =====', notice_text(root / path)])
        assets['models/NATIVE_LICENSES.txt'] = '\n'.join(lines).encode()
    else:
        raise ValueError(f'Unknown speech variant: {variant}')
    assets['licenses/manifest.json'] = (json.dumps(runtime, indent=2, ensure_ascii=False) + '\n').encode()
    return assets


if __name__ == '__main__':
    variant, output = sys.argv[1:]
    for name, data in runtime_assets(Path(__file__).resolve().parents[2], variant).items():
        target = Path(output) / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
