# Changelog

[Русский](CHANGELOG_RU.md)

Dates below identify source snapshots, not publication dates.

## Unreleased

- Editor action to recognize the selected fragment again while preserving audio, the surrounding transcript, timestamps and bookmarks. Boundary words are included in full; the foreground queue publishes the replacement only after checking audio identity and transcript revision. Room schema 10 adds independent fragment jobs and preserves existing data.
- Player menu rows only reserve trailing icon space when a checkmark is visible, preventing unnecessary wrapping.

- Player menu: a persistent Skip pauses toggle shared by full and mini-player, without changing the source audio. Editor menu: Cut pauses in the A/B selection, or the whole recording when no markers are set, with analysis, preview and undo. Timed words are protected; saving remaps transcripts and bookmarks through the existing edit pipeline. Auto in the Level dialog measures the current draft range and suggests constant gain with 1 dB peak headroom (within the slider’s ±24 dB range).

- Player A–B selections use the same translucent waveform fill as the editor; resetting the markers clears the fill.
- Grouped player menu with adjacent Sharing/Recording panels and matching selection-sharing icons in the editor.
- Library transcript search with inline highlighting, previous/next navigation and a match counter.
- Folder playback queues that respect the current filters and sort order; the mini-player shows the queue position.
- Player/editor actions to share selected M4A/AAC audio or aligned text, disabled without a selection.
- Room schema 9 adds a transactionally maintained transcript search index and preserves existing data.

## 3.0.0-rc.1 — 2026-12-01

- Inline folder and recording search beside sorting, with a highlighted search toggle and recognition settings kept visible. The input slides in from the left while the action buttons stay in place.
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
