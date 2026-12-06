# Changelog

[Русский](CHANGELOG_RU.md)

Dates below identify source snapshots, not publication dates.

## Unreleased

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
