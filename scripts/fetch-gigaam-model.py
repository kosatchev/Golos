"""Fetch the pinned GigaAM v3 E2E-RNN-T Q8_0 model shared by dev and release."""
from pathlib import Path
import hashlib
import shutil
import urllib.request

DIRECTORY = Path(__file__).resolve().parents[1] / 'app/src/gigaam/assets/models'
NAME = 'gigaam-v3-e2e-rnnt-Q8_0.gguf'
SIZE = 273724832
SHA256 = '78d63b47723b7f8d78c6113a6ef983b5a86e2a86f6c273e1f5cb6967b1c4467a'
REVISION = '3efd5b39882ceadca5570a8fb9fa1a2c801d6d6d'
BASE = f'https://huggingface.co/handy-computer/gigaam-v3-e2e-rnnt-gguf/resolve/{REVISION}/'


def matches(path):
    if not path.is_file() or path.stat().st_size != SIZE:
        return False
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest() == SHA256


def main():
    DIRECTORY.mkdir(parents=True, exist_ok=True)
    model = DIRECTORY / NAME
    if not matches(model):
        temporary = model.with_suffix('.download')
        try:
            with urllib.request.urlopen(BASE + NAME + '?download=true', timeout=120) as source, temporary.open('wb') as target:
                shutil.copyfileobj(source, target, 1024 * 1024)
            if not matches(temporary):
                raise RuntimeError('GigaAM Q8_0 checksum mismatch')
            temporary.replace(model)
        finally:
            temporary.unlink(missing_ok=True)
    for remote, local in [('LICENSE', 'gigaam-v3-LICENSE.txt'), ('NOTICE', 'gigaam-v3-NOTICE.txt')]:
        destination = DIRECTORY / local
        if not destination.is_file():
            temporary = destination.with_suffix('.download')
            try:
                with urllib.request.urlopen(BASE + remote, timeout=60) as response:
                    temporary.write_bytes(response.read())
                temporary.replace(destination)
            finally:
                temporary.unlink(missing_ok=True)
    print('GigaAM v3 E2E-RNN-T Q8_0 verified:', SHA256)


if __name__ == '__main__':
    main()
