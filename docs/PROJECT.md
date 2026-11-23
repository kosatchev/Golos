[Русский](PROJECT_RU.md)

# Repository layout

| Path | Purpose |
| --- | --- |
| `app/src/main/java/`, `res/` | App and resources; primary implementation in the `v2/` package |
| `app/src/main/cpp/` | JNI and native-runtime configuration |
| `app/src/gigaam/`, `app/src/parakeet/` | Assets for the build-selected model |
| `app/src/test/`, `app/src/androidTest/` | Unit and device tests |
| `gradle/` | Wrapper, version catalog and auxiliary Gradle scripts |
| `scripts/` | Model fetchers, licenses and release controller |
| `third_party/` | Pinned third-party sources and attribution |
| `licenses/` | Versioned license inventory and retained notices |
| `docs/releases/` | Bilingual version notes |
| `.github/workflows/` | GitHub Actions |

`settings.gradle.kts` defines modules, the root `build.gradle.kts` shared plugins,
and `app/build.gradle.kts` app variants and Android assembly. Source packages
and application IDs are retained for compatibility.

`local.properties`, `.signing/`, `.toolchains/`, `.gradle/`, `.cxx/` and `build/`
contain local settings, optional tools and outputs excluded from Git. Persistent
keys and passwords belong outside the repository; configuration inputs are in
[Building](BUILDING.md). Keep engine sources and models in their configured
source sets: the build selects assets and includes JNI through these paths.
