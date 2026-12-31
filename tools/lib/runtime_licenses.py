"""Build the notice files for one Golos APK from the retained source inventory."""
import json
from pathlib import Path
import sys

from build_info import constants


def notice_text(path):
    # Text mode would normalize the CRLF sequences in several upstream notices.
    return path.read_bytes().decode('utf-8')


def tinyasr_metadata(root, inventory, variant):
    pins = constants(root / 'tools/tinyasr/prepare.py')
    size = 'medium' if variant == 'tinyasr' else variant.removeprefix('tinyasr-')
    revision = pins['MODEL_REVISION']
    source = f'https://huggingface.co/TelegramMessenger/TinyASR/tree/{revision}'
    model = dict(component='tinyasr', file='en-ru-uk.tzf', scope='model', precision=size,
                 expected_sha256=pins[size.upper() + '_SHA256'], license_id='Apache-2.0',
                 revision=revision, source_url=source)
    auxiliary = [dict(file='silero_vad.onnx', expected_sha256=pins['VAD_SHA256'], license_id='MIT')]
    if variant == 'tinyasr':
        auxiliary.append(dict(file='tinylid.bin', expected_sha256=pins['LID_SHA256'], license_id='Apache-2.0'))
    vad = next(row for row in inventory['native_and_model_notices']
               if row['path'].endswith('/silero_vad/LICENSE'))
    notices = [
        dict(path='assets/licenses/tinyasr-engine.txt', scope='native-source',
             sha256=pins['ENGINE_LICENSE_HASH'], revision=pins['REVISION']),
        dict(path='assets/licenses/tinyasr-model.txt', scope='model', sha256=pins['LICENSE_HASH']),
        dict(path='assets/licenses/tinyasr-silero-vad.txt', scope='model', sha256=vad['sha256']),
    ]
    return dict(models=[model], auxiliary_models=auxiliary, native_and_model_notices=notices)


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
    elif variant in ('tinyasr', 'tinyasr-small', 'tinyasr-medium', 'tinyasr-large'):
        runtime.update(tinyasr_metadata(root, inventory, variant))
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
