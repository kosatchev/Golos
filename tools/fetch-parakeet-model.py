"""Fetch the pinned transcribe.cpp Parakeet Ultra Q8_0 GGUF bundled in the APK."""
from pathlib import Path
import hashlib
import shutil
import urllib.request

MODEL = Path(__file__).resolve().parents[1] / 'app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf'
SIZE = 740363168
SHA256 = '007a59761e9258779f189df396b50d12b83bb5b79e66df4b955c230d2f2a0a59'
REVISION = 'a1539be1b849ea7463b88343e5277b373d0c4ea9'
URL = f'https://huggingface.co/handy-computer/parakeet-ultra-gguf/resolve/{REVISION}/{MODEL.name}?download=true'

def matches(path):
    if not path.is_file() or path.stat().st_size != SIZE:
        return False
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest() == SHA256

if not matches(MODEL):
    MODEL.parent.mkdir(parents=True, exist_ok=True)
    temporary = MODEL.with_suffix('.download')
    try:
        with urllib.request.urlopen(URL, timeout=120) as source, temporary.open('wb') as target:
            shutil.copyfileobj(source, target, 1024 * 1024)
        if not matches(temporary):
            raise RuntimeError('Parakeet Ultra Q8_0 checksum mismatch')
        temporary.replace(MODEL)
    finally:
        temporary.unlink(missing_ok=True)
print('Parakeet Ultra Q8_0 verified:', SHA256)
