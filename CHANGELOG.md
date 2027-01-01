# Sruti Music — Changelog

All notable changes and releases for **Sruti Music** (`https://sruti-music.onrender.com/`).

---

## v1.3.6 — Automatic Offline Download Storage Cleanup
- **Physical File Deletion on Song/Playlist Removal**: Fixed `SrutiDownloadManager.deleteDownloadedTrack` to look up and delete the physical audio file from `Android/data/com.sruti.music/files/downloads/` (both via Room DB and `download_` filename hashes).
- **Orphaned Download Cleanup**: Removing a song from a playlist, deleting a playlist, or deleting from the Downloads folder now automatically deletes unused offline audio files so they never leave hidden storage bloat on the phone.
- **Clean Uninstall**: Because downloads reside in app-private external storage (`getExternalFilesDir`) with `allowBackup="false"`, uninstalling Sruti automatically removes all downloaded files.

## v1.3.5 — Non-Blocking Cloud Backup & Timeout Protection
- **Fixed Infinite "Backing up to Cloud..." Hang**: Replaced unbounded `.await()` and blocking `backupMutex.withLock` in `FirestoreSyncManager` with `tryLock` and `withTimeoutOrNull` (12s–15s) so backups never hang indefinitely and immediately surface clear Auth/Firestore errors if a write fails or times out.

## v1.3.4 — Playlist Play/Pause & Shuffle Toggle, Vibe Auto-Play & Large-Playlist Backup Fix
- **Playlist Shuffle Toggle**: Tapping Shuffle in a playlist now toggles `PlaybackStateManager.toggleShuffle()` and lights up with an active accent glow and border when enabled.
- **Playlist Play/Pause Button**: The main circular Play button in `PlaylistDetailScreen` now switches to a Pause (`⏸`) icon when that playlist is actively playing and toggles play/pause without restarting from track 1.
- **Vibe Continuation Engine (`VibeRecommendationEngine`)**: Picking a song or reaching the end of a queue automatically queues similar, playable tracks matching the song's artist and vibe/mood; Smart Shuffle also now pulls real vibe recommendations instead of placeholders.
- **Resilient Firestore Backup**: Capped embedded songs per Firestore playlist document to prevent exceeding Firestore's 1 MiB document limit on large Spotify playlists, and prevented one failed playlist from blocking all other playlists and favorites.

## v1.3.3 — Spotify Import Cloud Sync & Honest Backup Diagnostics
- **Spotify Import Firestore Backup**: Importing or auto-syncing a Spotify playlist now triggers `FirestoreSyncManager` immediately.
- **Real Cloud Backup Status & Diagnostics**: `FirestoreSyncManager.backupAllWithResult` now surfaces exact playlist/favorite backup counts or real Firebase auth/permission errors in the Profile dialog instead of swallowing exceptions.

## v1.3.2 — Persistent Release Signing & Complete Cloud Backup
- **Persistent Release Keystore**: Configured a dedicated release signing key (`keystore/sruti-release.jks`) so all future APK updates install cleanly in-place without package conflict errors across devices and build machines.
- **Complete Firestore Backup Hooks**: Added automatic cloud sync triggers for all in-app actions — liking/unliking tracks, batch-liking, renaming playlists, importing M3U/device music playlists, and deleting playlists.

## v1.3.1 — Website Updates & Changelogs Redirect
- **Updates, APKs & Changelogs Card**: Added a dedicated card in **Settings > Appearance & Themes** that opens `https://sruti-music.onrender.com/` so users can download new APK builds and read release notes.
- **Dynamic App Version Display**: Updated the Settings footer to dynamically display the installed app version alongside a clickable link to `sruti-music.onrender.com`.

## v1.3.0 — YouTube Music Search, Cloud Sync & Permanent Covers
- **YouTube Music Search Source**: Added `YouTubeMusicSource` (with Invidious & Piped API fallbacks) to `MusicSourceRegistry` so songs, remixes, covers, and OSTs found on YouTube appear in search and stream directly.
- **In-App Playlist Firestore Cloud Sync**: Hooked `FirestoreSyncManager` into custom playlist creation, song additions, removals, and deletions, plus fixed anonymous/authenticated user ID resolution for automatic cloud backups.
- **Permanent Local Cover Storage**: Added `ImageStorageHelper` to copy selected playlist cover photos and profile avatars into internal app storage (`files/covers/`), preventing Android from revoking temporary gallery URIs after restarts.

## v1.2.2 — Adaptive Launcher Icon Redesign
- Redesigned the app launcher icon with a high-contrast obsidian-neon adaptive icon and safe-zone scaling across all DPI densities (`mdpi` through `xxxhdpi`).

## v1.2.1 — Automatic Spotify Playlist Sync & Continuous Matching
- Added `SpotifySyncManager` for automatic 10-minute background syncing of imported Spotify playlists, new song detection, and continuous batched auto-matching.

## v1.2.0 — Security & Privacy Hardening
- Removed developer string literals and PII from the codebase, hardened `FileProvider`, disabled `adb backup`, and secured logcat output.

## v1.1.0 — Multi-Select Actions, Pagination & Smart Shuffle
- Added multi-select playlist actions, batch downloads, Spotify 100+ track pagination (up to 10k tracks), smart shuffle reversibility, and `FileProvider` audio sharing.
- Improved playlist detail layout, sorting options, and unified dynamic song thumbnail theming across all screens.

## v1.0.0 — Initial Release
- Glossy dark glassmorphism UI with Media3 ExoPlayer background playback, lock-screen controls, local device audio scanning, JioSaavn & Jamendo online search, Spotify playlist import, and Firebase Google Authentication.
