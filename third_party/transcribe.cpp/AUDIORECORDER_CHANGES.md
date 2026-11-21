# AudioRecorder embedding

Upstream: https://github.com/handy-computer/transcribe.cpp

Revision: `cfa237c2551a4b2d3a56ff8fe5461e3c67c51772` (0.4.2).
Source archive SHA-256: `0f95abaac418faec34c5aa5c30b318071a84637cc3055385b0a1a30c1b109a52`.

The archive hash identifies the original upstream input, before local changes.
This repository retains the Android runtime, its build dependencies, the small
native CLI examples and the two audio fixtures used by `scripts/native-check`.
Runtime license texts, attribution and ggml patch provenance are included.

Local changes:

- `CMakeLists.txt`: respect the caller's `GGML_LLAMAFILE` option. ARMv7 uses
  the regular ggml CPU kernel because the llamafile kernel requires ARMv8 FP16 intrinsics.
- `src/transcribe-session-core.h`: private run-thread observer fields for committed
  PCM boundaries and cumulative UTF-8 text, plus a flag to defer the uncommitted tail.
- `src/arch/parakeet/model.cpp`: notify after completed long-form pause segments.
  When the private defer flag is set, retain the last 30 seconds and any speech
  segment crossing that boundary. Skipped silence can advance the boundary.
  Ordinary public API calls leave this flag false, preserving upstream behavior.
- `ggml/src/ggml-vulkan/ggml-vulkan.cpp`: route feature queries through the
  existing dynamic dispatcher instead of linking a Vulkan 1.1 symbol absent
  from the Android 26 stub library.
- `ggml/src/ggml-vulkan/vulkan-shaders/vulkan-shaders-gen.cpp`: limit parallel shader
  compiler subprocesses to bound peak memory use.

The Android consumer supplies the correct include directory when embedding
upstream as a CMake subproject. CPU and Vulkan JNI libraries hide their static
dependencies and own independent registries. CPU registration uses a CPU-only
mask, so selecting CPU never enumerates GPU drivers. Vulkan is packaged for ARM64;
the CPU runtime is packaged for every supported app ABI.

No new public C entry points and no changes to model weights or segment decoding.
The recorder adapter uses bounded windows with retained look-ahead, commits only
accepted sample boundaries, and carries the deferred tail into the next window.
