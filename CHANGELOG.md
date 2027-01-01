# Changelog

[Русский](CHANGELOG_RU.md)

Dates below identify source snapshots, not publication dates.

## 3.1.0

- Add TinyASR Medium as a third regular Golos build alongside GigaAM and Parakeet. The `tinyasr` flavor recognises Russian and English offline on CPU with INT8 weights and Silero VAD. TinyLID selects one language per recording by default. You can also choose the language manually. Debug targets ARM64 and release includes all four Android ABIs.
- Each APK now includes the notices for its own recognition model and runtime.
- Update Compose UI, Foundation and Runtime to 1.13.1 and refresh AndroidX and Guava dependencies. The minimum Android version remains 8.0 (API 26).
- Add three optional ARM64 debug builds for offline Russian recognition with Telegram TinyASR. Small (INT4), Medium (INT8) and Large (FP32) install side by side. Small can update the original prototype.
- Prepare an unsigned Parakeet F-Droid edition with a distinct application ID, a pinned build recipe and complete English/Russian listings. Ordinary GitHub release IDs and signing remain unchanged.

## 3.0.0

- Preserve playback position, A–B/repeat and zoom when the current recording is renamed; keep explicit system Play commands from cancelling a pending queue transition. Restrict selection-scoped transcript search by exact word times, including overlapping intervals.
- Report an unavailable browser when opening the project link; show the selected M4A, WAV or 3GP extension in the name constructor preview.

- Optionally start recording when launching from the app icon, off by default; system-audio capture retains its Android consent flow.
- Keep the mini-player clock centred, expose queue skips and file counts in system media controls, and keep only the current file when opening the full player.
- Use chevrons and bottom-aligned submenus; move flags/deletion under Recording, settings to the menu, and library/editor buttons to the bottom bar. Match player menu colours, shape, elevation and opening/closing motion to the standard Material 3 editor menu.
- Keep a custom recording-name format at the top of the format list; built-in choices preserve it, and the constructor’s Save icon replaces and selects it. Settings opens from both player and editor menus; only page links show chevrons, while external links use an external-opening icon.
- Open the project GitHub page from Rate app and address feedback to the Golos maintainer.
- Search folders, recording names/descriptions and transcript words or phrases from the library header. Transcript matches use inline highlighting, previous/next navigation and a counter.
- Play the recordings in a folder in the current filtered/sorted order; the mini-player shows the queue position.
- Share an A–B audio fragment as M4A/AAC or its aligned text from the player and editor. Actions are disabled without a suitable selection.
- Skip pauses during playback without changing the recording. The setting is shared by the full and mini-player.
- Cut quiet pauses in the editor selection, or the whole recording without A/B markers. Preview and undo are available; aligned words are protected and saving updates transcript times and bookmarks.
- Use Auto in the Level dialog to calculate constant gain for the current range with peak headroom. This does not dynamically equalize quiet and loud speech.
- Recognize a selected fragment again from the editor menu. Boundary words are included in full; surrounding text, audio and bookmarks are preserved. A ready timed transcript is required.
- Use grouped player menus, matching selection-sharing icons and the same shaded A–B range in the player and editor.
- Correct player-menu wrapping and preserve ready transcripts during cancellable fragment recognition.
- Refresh timed text and bookmark captions when recognition changes word times only.

- Fix fresh database creation by creating transcript content before FTS synchronization triggers; existing Room 10 databases remain compatible.
- Match transcript substrings, phrases and е/ё consistently in the library, reader and folder playback queue; apply pagination after matching. Link highlighted hits to their actual timestamps and read text and tokens from one database snapshot.
- Adapt player-menu sizing to the current window and complete new action translations in all existing interface languages.

- Protect complete words with overlapping token timestamps during pause cuts and fragment recognition; keep token text aligned with the document and retain playback highlighting while an earlier word is still active.
- Resolve queued recordings by stable ID after renames or edits, skip unavailable files and reject late starts after transport or queue changes.
- Merge fragment-recognition boundary punctuation without duplicates; reject conflicting text replacements before saving. Ignore cancelled-share failures while preserving chooser error feedback.

Room 10 preserves existing data; schema-9 and older builds cannot reopen the upgraded database.

[Release notes](docs/releases/3.0.0.md)

## 3.0.0-rc.1 — 2026-12-01

- Refined recording, library, bookmark and transcription controls.
- More reliable recording sessions, audio exports and library recovery.
- Fixes for transcript persistence, editor drafts and stale query results.

[Release notes](docs/releases/3.0.0-rc.1.md)

## 3.0.0-beta.2 — 2026-11-30

- Recording and library service lifecycle improvements.
- Recoverable file transfers and edits, with safer batch operations.
- Updated pinned Android build tools and private release signing.
- Removed legacy V1 screens, SQLite storage and manual injection.

[Release notes](docs/releases/3.0.0-beta.2.md)

## 3.0.0-beta.1 — 2026-11-26

- Audio editor with trim, split and preview.
- Offline transcription with GigaAM or Parakeet selected at build time.
- Timed transcripts with synchronized playback and text search.

[Release notes](docs/releases/3.0.0-beta.1.md)

## 3.0.0-alpha.3 — 2026-11-17

- Bounded waveform sampling and safer service bindings.
- Audio editing primitives, selection helpers and file recovery utilities.

[Release notes](docs/releases/3.0.0-alpha.3.md)

## 3.0.0-alpha.2 — 2026-10-24

- Folder-based recording library with Room storage.
- Verified file transfers and persistent query settings.

[Release notes](docs/releases/3.0.0-alpha.2.md)

## 3.0.0-alpha.1 — 2026-10-10

- Golos branding and a Compose recording and playback interface.
- Standard Android debug signing for development builds.

[Release notes](docs/releases/3.0.0-alpha.1.md)
