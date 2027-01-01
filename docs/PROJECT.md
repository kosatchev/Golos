[Русский](PROJECT_RU.md)

# Repository layout

Golos **3.1.0** uses Room schema **10**. The library search index was introduced in schema 9; schema 10 adds independent fragment-recognition jobs and alignment revisions while preserving existing records and documents.

| Path | Purpose |
| --- | --- |
| `app/src/main/java/`, `res/` | App and resources; primary implementation in the `v2/` package |
| `app/src/main/cpp/` | JNI and native-runtime configuration |
| `app/src/gguf/java/`, `app/src/androidTestGguf/` | GigaAM and Parakeet engine, CPU and Vulkan JNI bindings, Hilt module and native smoke test |
| `app/src/tinyasr/`, `app/src/androidTestTinyasr/` | CPU engine, CMake/JNI bridge, Hilt binding, TinyLID and English/Russian tests for TinyASR Medium. The isolated prototypes use Russian only |
| `app/src/tinyasrPrototype/` | Launcher label override for the separate debug prototypes |
| `tools/tinyasr/` | Pinned runtime and INT4 pack, INT8 and FP32 export from Telegram’s checkpoint, CPU comparison and WER scoring |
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

The regular TinyASR queue stores the selected language in the existing
`Transcript.language` field. An automatic job saves the detected language
alongside the timing checkpoint. A resumed job keeps that language, while a
new recording can reuse the loaded model and choose its own language.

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

Transcript search streams qualified record IDs and text, using the same Unicode, punctuation and е/ё normalization as the reader before pagination. It supports substrings and phrases; library results and folder queues share this matcher. Search metadata omits waveforms, and matching IDs are loaded in bounded batches. The schema-9 FTS4 table and transactional triggers remain for database compatibility; word-prefix MATCH queries do not restrict substring results. Fresh database creation installs the transcript content table before its FTS triggers. Query generations own result publication. Match timestamps are mapped by normalized character position while retaining displayed-word grouping; text and tokens are captured in a single read transaction before indexing. The existing transcript reader highlights and reveals the active match; its arrows navigate across matching recordings. PlaybackController owns an immutable folder queue; AudioPlaybackService advances it at natural completion. Folder queues include direct children only and capture current filters/sort at launch. Before each transition, LibraryRepository resolves the stable ID under its mutation lock on an IO dispatcher and checks readability without loading waveforms. The controller commits refreshed metadata only for the current queue/start request; transport commands and queue replacement revoke pending starts. Unavailable entries are skipped without reordering the captured IDs. FragmentSharing submits a source-checked selection to AudioExportService; a resumed UI opens the system chooser. Editor shares render the current draft timeline, including cuts and gain. Preparation and chooser delivery retain separate request ownership; cancellation revokes the request and stale callbacks cannot overwrite a newer operation. Delivered temporary files remain available for 24 hours; only this feature’s expired ready directories are retired.

HomeGroupedMenu groups import, recognition, pause skipping, sharing, recording actions and settings. Recording contains Open with, Rename, Edit description, Information, Flag and Delete, in that order without an internal divider. Adjacent submenus use chevrons, 24 dp icons and bottom alignment; each panel scrolls independently. The bottom bar opens the library on the left and the editor on the right. Settings remains available without an active file and during recording. The mini-player clock is centred independently of the queue counter. The grouped player menu uses Material 3 DropdownMenuPopup and MenuDefaults for the same motion, container colour, shape and elevation as the editor’s DropdownMenu; child panels use the same fast spatial/effects motion scheme without changing layout height.

Settings rows declare page or external destinations explicitly; dialogs and value choices have no trailing navigation icon. Editor Settings pushes the existing settings route using the resumed-entry guard, keeping its draft in the back stack. The name-format list always starts with the custom slot; an empty slot opens the constructor. Built-in selections leave custom tokens unchanged. The constructor Save icon replaces and selects the custom slot even for tokens matching a preset. Project links report unavailable or blocked browser handlers without throwing into the UI. The name constructor preview derives its extension from the selected RecordingFormat without storing it in the naming tokens.

Playback source relocation keeps the current cursor, clipping, repeat, speed and playing/paused intent while reopening the renamed URI. Home refreshes preserve the range and zoom for the same record ID and duration when no edited-source reset is requested. PlaybackController publishes the renamed source path/name for service metadata; pending queue lookups retain their owned snapshot. Explicit MediaSession Play leaves a pending transition running, while Pause/Stop still revoke it. Selection-scoped transcript search uses prefix counts of excluded words so phrases cannot cross a word outside A–B even when timestamp intervals are nested.

PlaybackWaveform enables the shared TimelineWaveform selection fill whenever PlaybackInterval.hasMarkers is true. The editor and player use the same theme primary color at 16% opacity; resetting the markers removes the fill. Waveform geometry and boundary gestures use the existing shared implementation.

Player menu: a persistent Skip pauses toggle shared by full and mini-player, without changing the source audio. Editor menu: Cut pauses in the A/B selection, or the whole recording when no markers are set, with analysis, preview and undo. Timed words are protected; saving remaps transcripts and bookmarks through the existing edit pipeline. Auto in the Level dialog measures the current draft range and suggests constant gain with 1 dB peak headroom (within the slider’s ±24 dB range).

Pause detection streams PCM16 from the current draft, requires all channels below −40 dBFS for at least 1 second, and retains 250 ms. Cut intervals use working-timeline coordinates, are limited to the current selection and exclude aligned word ranges with a 30 ms margin. Word bounds include the maximum end of every subword token, including overlapping times. Fragment replacement consumes matching boundary signs supplied by recognition while preserving surrounding whitespace and paired delimiters. All text spans are planned on the original document; overlapping spans or an unusable result are rejected before canonical publication. Playback highlighting and viewport following reuse an interval index that finds a still-active earlier word after a shorter overlap ends. Existing AudioSegments, edit journals, source identity checks and packet/PCM output mappings retain ownership of saving, restoration and transcript/search-index updates. Playback uses the Media3 silence processor with original source positions. Editor preview does not inherit the playback toggle. Analysis jobs are cancellable and session caches are serialized.

The editor menu can recognize a selected fragment again. It requires a ready timed transcript; boundary words are included in full. Audio, surrounding text and its token times, and bookmarks are preserved. A durable Room schema-10 job uses the existing sequential foreground worker, decodes only each requested source interval with 500 ms context at either edge, discards context words and publishes the replacement after source-hash and transcript-revision checks. Selection in an unsaved timeline maps back through source voices. Cancellation or a stale source leaves the old document intact. A separate alignment revision refreshes the text track and bookmark captions even when only token times change. Job completion and canonical text/tokens commit in one Room transaction through the existing document publisher, retaining deferred SAF retry. Player menu rows use a null trailing-icon slot unless the checkmark is shown, leaving text its full width.

AppLaunchViewModel stores one-shot navigation and recording requests in SavedStateHandle. Launcher navigation preserves existing destinations and editor drafts in the back stack. Only a normal launcher intent can request automatic recording, after setup and when no recording owns the service; the preference defaults to false. Home consumes the request when resumed and uses the existing microphone/MediaProjection permission flow with the captured source. Share and playback-notification intents select their own flows. Queue notifications open the library; other playback notifications open the player. Entering the full player detaches the queue while retaining the audible file, position, speed and interval; pending queue results are revoked, while an initial start for the selected file remains valid.

AudioPlaybackService owns a MediaSessionCompat and publishes title, duration, queue index/count, position, speed and transport state. Queue notifications expose previous/play-pause/next in compact form and stop in the expanded controls. System and in-app commands use the same PlaybackController ownership checks and library resolution. The session and foreground notification are retired with playback. Rate app opens the project GitHub page; feedback retains the system mail chooser with the Golos maintainer address.

## F-Droid inputs

`tools/fdroid/metadata/io.github.kosatchev.golos.yml` selects Parakeet and a
separate installation identity. `fastlane/metadata/android/{en-US,ru-RU}/`
contains the listing, version changelog, exported Golos icon and unchanged
approved screenshots from `docs/images/`. Public model/license provenance
remains in `licenses/manifest.json` and the APK assets.
