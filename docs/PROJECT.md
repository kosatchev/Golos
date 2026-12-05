[Русский](PROJECT_RU.md)

# Repository layout

Golos **3.0.0** uses Room schema **10**. The library search index was introduced in schema 9; schema 10 adds independent fragment-recognition jobs and alignment revisions while preserving existing records and documents.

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
| `fastlane/metadata/android/` | Store titles and descriptions in English and Russian |
| `.github/workflows/` | GitHub Actions |

The public [roadmap](../README.md#roadmap) summarizes possible future features; release notes describe features already available in each version.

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

Player menu: a persistent Skip pauses toggle shared by full and mini-player, without changing the source audio. Editor menu: Cut pauses in the A/B selection, or the whole recording when no markers are set, with analysis, preview and undo. Timed words are protected; saving remaps transcripts and bookmarks through the existing edit pipeline. Auto in the Level dialog measures the current draft range and suggests constant gain with 1 dB peak headroom (within the slider’s ±24 dB range).

Pause detection streams PCM16 from the current draft, requires all channels below −40 dBFS for at least 1 second, and retains 250 ms. Cut intervals use working-timeline coordinates, are limited to the current selection and exclude aligned word ranges with a 30 ms margin. Existing AudioSegments, edit journals, source identity checks and packet/PCM output mappings retain ownership of saving, restoration and transcript/search-index updates. Playback uses the Media3 silence processor with original source positions. Editor preview does not inherit the playback toggle. Analysis jobs are cancellable and session caches are serialized.

The editor menu can recognize a selected fragment again. It requires a ready timed transcript; boundary words are included in full. Audio, surrounding text and its token times, and bookmarks are preserved. A durable Room schema-10 job uses the existing sequential foreground worker, decodes only each requested source interval with 500 ms context at either edge, discards context words and publishes the replacement after source-hash and transcript-revision checks. Selection in an unsaved timeline maps back through source voices. Cancellation or a stale source leaves the old document intact. A separate alignment revision refreshes the text track and bookmark captions even when only token times change. Job completion and canonical text/tokens commit in one Room transaction through the existing document publisher, retaining deferred SAF retry. Player menu rows use a null trailing-icon slot unless the checkmark is shown, leaving text its full width.
