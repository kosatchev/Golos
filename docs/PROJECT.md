[Русский](PROJECT_RU.md)

# Repository layout

| Path | Purpose |
| --- | --- |
| `app/src/main/java/`, `res/` | App and resources; primary implementation in the `v2/` package |
| `app/src/main/cpp/` | JNI and native-runtime configuration |
| `app/src/gigaam/`, `app/src/parakeet/` | Assets for the build-selected model |
| `app/src/test/`, `app/src/androidTest/` | Unit and device tests |
| `gradle/` | Wrapper, version catalog and auxiliary Gradle scripts |
| `tools/` | Model fetchers, licenses and release controller |
| `tools/tests/` | Build and publication tool tests |
| `config/` | Public empty configuration templates |
| `artifacts/<version>/` | Ready APKs, mappings, sources, metadata and checksums (ignored) |
| `artifacts/reports/<version>/` | Separate verification reports (ignored) |
| `local/plans/`, `local/notes/`, `local/audits/` | Durable working plans, notes and audit journals (ignored; excluded from source archives) |
| `.cache/<purpose>/` | Regenerable caches, raw verification evidence, logs and scratch checkouts (ignored) |
| `third_party/` | Pinned third-party sources and attribution |
| `licenses/` | Versioned license inventory and retained notices |
| `docs/releases/` | Bilingual version notes |
| `.github/workflows/` | GitHub Actions |

`settings.gradle.kts` defines modules, the root `build.gradle.kts` shared plugins,
and `app/build.gradle.kts` app variants and Android assembly. Source packages
and application IDs are retained for compatibility.

`local/`, `local.properties`, `.signing/`, `.cache/`, `.gradle/`, `.cxx/` and `build/`
contain local settings, optional tools and outputs excluded from Git. Persistent
keys and passwords belong outside the repository; configuration inputs are in
[Building](BUILDING.md). Keep engine sources and models in their configured
source sets: the build selects assets and includes JNI through these paths.

Shared tools are selected through the environment; persistent secrets stay outside the repository. Keep durable working documents under `local/`, with generated verification reports in `artifacts/reports/`. Both source packagers exclude `local/`.

Immutable older tag workflows use the compatibility entry `scripts/release_ci.py`. It delegates all logic to `tools/` and aliases the legacy output path to the same `artifacts/<version>/`; there is no separate build implementation or APK copy.

Public app/version/SDK inputs live in `gradle.properties`; plugin and dependency
pins stay in `gradle/libs.versions.toml`. The inline `writeBuildInfo` and APK
export tasks belong to `app/build.gradle.kts`; their generated JSON is under
`app/build/reports/`. Local tools and GitHub consume the same variant definitions.

## Changes under development

- Keep timed word boundaries and highlighting correct when intervals overlap.
- Search folders, recording names and transcript words or phrases; navigate highlighted results with arrows and a counter.
- Optionally start recording from the launcher, with the usual permission and system-audio consent. The option is off by default.
- Play folders in the filtered and sorted order, switch tracks from notification controls and keep only the current file in the full player. Renaming preserves playback position and selection.
- Share selected audio as M4A/AAC or its timed transcript text from the player and editor.
- Use matching menus, shaded A–B selections and adjacent submenus. Open the library and editor from the bottom bar, and Settings from either screen menu.
- Skip pauses during playback without changing the original audio.
- Cut pauses within an editor selection or the whole recording, with word protection, preview and undo; saving updates transcript and bookmark times.
- Calculate automatic constant gain in the editor Level dialog.
- Recognize a selected audio fragment again while preserving the surrounding transcript; validate timing, punctuation and conflicting changes before saving.
- Keep a custom recording-name format while switching built-in choices; the constructor saves it with an accurate file extension preview.
- Open the Golos GitHub project and maintainer feedback address from Settings, with feedback if no browser is available.
