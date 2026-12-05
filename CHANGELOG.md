# Changelog

[Русский](CHANGELOG_RU.md)

Dates below identify source snapshots, not publication dates.

## 3.0.0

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
