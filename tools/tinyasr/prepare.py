"""Build TinyASR for Golos and the precision prototypes outside app/src."""
import gzip
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
CACHE = ROOT / ".cache/native/tinyasr"
ENGINE = CACHE / "engine"
REVISION = "c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
MODEL_REVISION = "0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239"
SOURCE = f"https://raw.githubusercontent.com/dkaraush/tinyasr/{REVISION}"
WEIGHTS = f"https://huggingface.co/TelegramMessenger/TinyASR/resolve/{MODEL_REVISION}"
ENGINE_HASH = "d6e7aacd848318d9c6f04557aa1930b61efbb5d41169083be0be35c6fd9575f7"
ASSETS = {
    "tinylid.bin.gz": "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
    "en-ru-uk.tzf.gz": "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
    "silero_vad.onnx.gz": "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
}
LICENSE_HASH = "58d1e17ffe5109a7ae296caafcadfdbe6a7d176f0bc4ab01e12a689b0499d8bd"
ENGINE_LICENSE_HASH = "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
CHECKPOINT = {
    "config.json": "cef99850fb16254d358eeab9153c60947e45a57544afb219e67d8637278f5a99",
    "tokens.json": "008f37348ae8075df2ba0ad6a0772d5a924dfe54da2c23948d9e34cc4032093d",
    "model.safetensors": "e5c47d158af0c31fe0dde7471876b967f6b0cadb99964caa9e2e3108dc72f461",
    "eou_head.dequantized.safetensors": "63e143395b2692060ae0193fad9b903b567f83cde8f8a884d0014d7bf0b4a2ea",
}
MEDIUM_SHA256 = "5508c0f4e0330acacfa84e96c6cce280487da8aa0e29b43ffb5400dcd9eeaf4f"
VAD_SHA256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
LID_SHA256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"
SMALL_SHA256 = "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"
LARGE_SHA256 = "13407e028971592e1810d78935a10a70ff3211a45b5f29d7b3412f618108c938"
MODEL_HASHES = {
    "small": SMALL_SHA256,
    "medium": MEDIUM_SHA256,
    "large": LARGE_SHA256,
}


def digest_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(url, dest, expected=None):
    if not dest.is_file():
        dest.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=CACHE) as scratch:
            tmp = Path(scratch) / "download"
            with urllib.request.urlopen(url, timeout=120) as source, tmp.open("wb") as target:
                shutil.copyfileobj(source, target)
            if expected and digest_file(tmp) != expected:
                raise ValueError(f"Bad download checksum for {dest.name}")
            tmp.replace(dest)
    if expected and digest_file(dest) != expected:
        raise ValueError(f"Bad cached checksum for {dest}")
    return dest


def prepare_source():
    # Upstream also hosts every language model. Fetch just the dependency-free C API crate.
    modules = ("compat context fbank ffi file kernels lib lid/ffi lid/gemm lid/mod model "
               "no_std_runtime onnx par pool session text tinypar vad zapformer").split()
    files = ["Cargo.toml", "LICENSE", "include/tinyasr.h", "include/tinylid.h"]
    files.extend(f"src/{name}.rs" for name in modules)
    digest = hashlib.sha256()
    for path in sorted(files):
        data = fetch(f"{SOURCE}/{path}", ENGINE / path)
        digest.update(path.encode() + b"\0" + hashlib.sha256(data.read_bytes()).digest())
    if digest.hexdigest() != ENGINE_HASH:
        raise ValueError(f"Unexpected TinyASR source tree in {ENGINE}")


def unpack(name, destination):
    compressed = fetch(f"{WEIGHTS}/models/{name}?download=true", CACHE / name, ASSETS[name])
    with gzip.open(compressed, "rb") as source, destination.open("wb") as target:
        shutil.copyfileobj(source, target)


def prepare_asr(size, model):
    if size == "small":
        unpack("en-ru-uk.tzf.gz", model)
        description = "Original Telegram INT4 pack (mixed INT4/INT8)."
    else:
        from export_model import export
        checkpoint = CACHE / "sizes"
        for name, checksum in CHECKPOINT.items():
            fetch(f"{WEIGHTS}/checkpoints/float32/en-ru-uk/{name}?download=true",
                  checkpoint / name, checksum)
        export(checkpoint, model, size)
        precision = "per-row INT8" if size == "medium" else "FP32"
        description = (f"Golos TZF3 export ({precision}) from the original FP32 ASR checkpoint. "
                       "The optional end-of-turn head comes from Telegram's dequantized checkpoint.")
    if digest_file(model) != MODEL_HASHES[size]:
        raise ValueError(f"Unexpected {size} TinyASR model checksum")
    return description


def prepare_assets(assets, size):
    models = assets / "models"
    licenses = assets / "licenses"
    models.mkdir(parents=True, exist_ok=True)
    licenses.mkdir(parents=True, exist_ok=True)
    bilingual = size == "bilingual"
    description = prepare_asr("medium" if bilingual else size, models / "en-ru-uk.tzf")
    if bilingual:
        unpack("tinylid.bin.gz", models / "tinylid.bin")
        if digest_file(models / "tinylid.bin") != LID_SHA256:
            raise ValueError("Unexpected TinyLID checksum")
        description += "\nTelegram TinyLID (Apache-2.0), selecting Russian or English."
    unpack("silero_vad.onnx.gz", models / "silero_vad.onnx")
    if digest_file(models / "silero_vad.onnx") != VAD_SHA256:
        raise ValueError("Unexpected Silero VAD checksum")
    model_license = fetch(f"{WEIGHTS}/LICENSE?download=true", CACHE / "HF-LICENSE", LICENSE_HASH)
    engine_license = fetch(f"{SOURCE}/LICENSE", ENGINE / "LICENSE", ENGINE_LICENSE_HASH)
    shutil.copyfile(model_license, licenses / "tinyasr-model.txt")
    shutil.copyfile(engine_license, licenses / "tinyasr-engine.txt")
    shutil.copyfile(ROOT / "third_party/transcribe.cpp/src/third_party/silero_vad/LICENSE",
                    licenses / "tinyasr-silero-vad.txt")
    (licenses / "tinyasr.txt").write_text(
        f"TinyASR runtime (Apache-2.0) https://github.com/dkaraush/tinyasr/tree/{REVISION}\n"
        f"Telegram TinyASR en-ru-uk (Apache-2.0) and Silero VAD (MIT) from\n"
        f"https://huggingface.co/TelegramMessenger/TinyASR/tree/{MODEL_REVISION}\n"
        f"{description}\n",
        encoding="utf-8")


TARGETS = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7-linux-androideabi",
    "x86_64": "x86_64-linux-android",
    "x86": "i686-linux-android",
}


def build_native(output, abi):
    target = TARGETS[abi]
    env = os.environ.copy()
    if abi == "armeabi-v7a":
        # Upstream ARMv7 kernels use NEON inline assembly, as in the Android NDK.
        env["CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS"] = "-Ctarget-feature=+neon"
    subprocess.run(["cargo", "build", "--release", "--offline", "--features", "c-api",
                    "--target", target, "--target-dir", ENGINE / "target"], cwd=ENGINE, env=env, check=True)
    output.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ENGINE / "target" / target / "release/libtinyasr.a", output / "libtinyasr.a")
    shutil.copyfile(ENGINE / "include/tinyasr.h", output / "tinyasr.h")
    shutil.copyfile(ENGINE / "include/tinylid.h", output / "tinylid.h")


if __name__ == "__main__":
    task, output, *args = sys.argv[1:]
    CACHE.mkdir(parents=True, exist_ok=True)
    if task == "native":
        abi, = args
        prepare_source()
        build_native(Path(output), abi)
    elif task == "bilingual" or task in MODEL_HASHES:
        prepare_assets(Path(output), task)
    else:
        raise SystemExit("Expected native, bilingual, small, medium or large")
