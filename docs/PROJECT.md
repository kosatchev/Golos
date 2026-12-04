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

The records header keeps one persistent top bar and animates only the region to the left of the search toggle horizontally, without resizing it. The search toggle stays before recognition settings. Search hides the browse controls, uses the left side for input and matches record names/descriptions and library folder paths; matching empty folders remain visible when no record filters are active.

Transcript search uses the Room FTS4 external-content index (schema 9), updated in the same transaction as transcript text. Only text changes reindex existing rows; progress-only updates do not. Query generations own result publication. The existing transcript reader highlights and reveals the active match; its arrows navigate across matching recordings. PlaybackController owns an immutable folder queue; AudioPlaybackService advances it at natural completion. Folder queues include direct children only and capture current filters/sort at launch. FragmentSharing submits a source-checked selection to AudioExportService; a resumed UI opens the system chooser. Editor shares render the current draft timeline, including cuts and gain. Delivered temporary files remain available for 24 hours; only this feature’s expired ready directories are retired.

HomeGroupedMenu presents the existing player action IDs and availability flags in seven root entries: import, recognition, skip pauses, flag, sharing, recording and a separated delete action. Sharing and recording open adjacent panels with independent scrolling; selecting a group never dispatches a leaf action. Selection-sharing icons use the same resources in the player and editor. Closing or changing the active recording resets the open group.

PlaybackWaveform enables the shared TimelineWaveform selection fill whenever PlaybackInterval.hasMarkers is true. The editor and player use the same theme primary color at 16% opacity; resetting the markers removes the fill. Waveform geometry and boundary gestures use the existing shared implementation.

A persistent player-menu toggle skips pauses through Media3 while retaining source positions. Empty trailing icon slots are omitted. Editor pause cuts analyze the selected range, protect aligned words and use the existing undoable AudioSegments plan and transcript/bookmark mappings. Auto measures the current draft peak before PCM clipping and suggests constant gain with 1 dB headroom within ±24 dB.
