#!/usr/bin/env bash
# Run from the repository root after preparing both GGUF models and the TinyASR APK.
# Only push public fixtures and binaries to an owned directory on the selected device.
set -euo pipefail
if [[ $# != 1 || -z "$1" ]]; then
    echo "Usage: bash tools/tinyasr/benchmark.sh ADB_SERIAL" >&2
    exit 2
fi
serial=$1
adb_device() { adb -s "$serial" "$@"; }

base="$PWD/.cache/native/tinyasr"
ndk="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
gigaam=gigaam-v3-e2e-rnnt-Q8_0.gguf
parakeet=parakeet-ultra-Q8_0.gguf
[[ -f "app/src/gigaam/assets/models/$gigaam" && -f "app/src/parakeet/assets/models/$parakeet" ]]
[[ "$(adb_device shell getprop ro.product.cpu.abi | tr -d '\r')" == arm64-v8a ]]
output=$(mktemp -d "$base/run-XXXXXX")
echo "Results in $output"
mkdir -p "$base/corpus"
corpus=https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/ru_ru
for path in test.tsv audio/test.tar.gz; do
    dest="$base/corpus/$(basename "$path")"
    if [[ ! -f "$dest" ]]; then
        curl --fail --location --retry 2 -o "$output/download" "$corpus/$path?download=true"
        mv "$output/download" "$dest"
    fi
done
python3 tools/tinyasr/compare.py "$output/fixtures" --corpus "$base/corpus"

cmake -S third_party/transcribe.cpp -B "$base/gguf-arm" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
    -DTRANSCRIBE_BUILD_EXAMPLES=ON -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF \
    -DTRANSCRIBE_BUILD_SHARED=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DGGML_OPENMP=OFF \
    -DGGML_NATIVE=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_VULKAN=OFF \
    -DTRANSCRIBE_METAL=OFF -DBUILD_SHARED_LIBS=OFF -DGGML_BACKEND_DL=OFF \
    -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DCMAKE_RUNTIME_OUTPUT_DIRECTORY="$base/gguf-arm/bin" \
    -DCMAKE_BUILD_TYPE=Release
cmake --build "$base/gguf-arm" --target transcribe-cli --parallel 2
cp "$base/gguf-arm/bin/transcribe-cli" "$output/"
"$ndk/aarch64-linux-android26-clang" -O2 -Wall -Wextra -Werror -I"$base/engine/include" \
    tools/tinyasr/batch.c "$base/engine/target/aarch64-linux-android/release/libtinyasr.a" \
    -ldl -lm -llog -Wl,-z,max-page-size=16384 -o "$output/tiny-batch"
"$ndk/llvm-strip" --strip-unneeded "$output/tiny-batch" "$output/transcribe-cli"
gzip -dc "$base/en-ru-uk.tzf.gz" > "$output/en-ru-uk.tzf"
gzip -dc "$base/silero_vad.onnx.gz" > "$output/silero_vad.onnx"

remote=$(adb_device shell mktemp -d /data/local/tmp/golos-tiny-XXXXXX | tr -d '\r')
[[ $remote =~ ^/data/local/tmp/golos-tiny-[a-zA-Z0-9]{6}$ ]]
echo "Device workspace $remote"
cleanup() {
    adb_device shell "cd $remote && rm -f tiny-batch transcribe-cli paths.txt en-ru-uk.tzf silero_vad.onnx \
        $gigaam $parakeet [0-9][0-9][0-9].wav && cd .. && rmdir $remote"
}
trap cleanup EXIT
adb_device push -Z "$output/tiny-batch" "$output/transcribe-cli" "$output/en-ru-uk.tzf" \
    "$output/silero_vad.onnx" "$output/fixtures/paths.txt" "$output/fixtures/"*.wav "$remote/"
adb_device shell "cd $remote && chmod 700 tiny-batch transcribe-cli"

measure_model() {
    local name=$1 command=$2
    adb_device shell "cd $remote && /system/bin/time -v $command" > "$output/$name.jsonl" 2> "$output/$name.log"
    python3 tools/tinyasr/compare.py "$output/fixtures" --results "$output/$name.jsonl"
}
measure_model tinyasr-pad "./tiny-batch en-ru-uk.tzf silero_vad.onnx paths.txt --pad"
for flavor in gigaam parakeet; do
    if [[ $flavor == gigaam ]]; then name=$gigaam; else name=$parakeet; fi
    adb_device push -Z "app/src/$flavor/assets/models/$name" "$remote/"
    adb_device shell "cd $remote && sha256sum $name" >> "$output/hashes.txt"
    measure_model "$flavor" "./transcribe-cli --backend cpu --threads 4 --timestamps token --batch paths.txt --batch-jsonl -m $name"
    if [[ $flavor == gigaam ]]; then sleep 12; fi
done
