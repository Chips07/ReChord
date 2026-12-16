---
trigger: glob
globs: "app/src/main/java/com/music/bitchord/data/**/*.kt, app/src/main/java/com/music/bitchord/auth/**/*.kt, app/src/main/java/com/music/bitchord/download/**/*.kt, shared/**/*.kt"
---
# Data, Storage & Networking Rules

- **Networking (Ktor 3 & Serialization):** Use the shared Ktor 3 + `kotlinx-serialization-json` stack. Never hardcode private tokens, signing keys, or override user-configured server URLs. Keep `InnerTubeX` and stripped `NewPipeExtractor` dependencies aligned.
- **Local Storage:** Use `EncryptedSharedPreferences` (`security-crypto`) for auth/session secrets and `SharedPreferences` for settings/capability caches (`rechord_dac_capabilities`). Preserve existing user data, indexes, playlists, and listening history across upgrades.
- **Resilience & Privacy:** Retain valid cached data across transient network failures and isolate optional enrichments from primary playback/library flows. Keep **Settings → Diagnostics** opt-in with bounded, redacted logs (no credentials, signed URLs, or local file paths).
- **Memory Bounds & Stream Hygiene:** Never add unbounded singleton `ConcurrentHashMap`/`MutableSet` caches; cap entry counts and clear trimmable caches in `BitChordApplication.trimUiCaches()` (gating live visual-surface and widget fallback clears to background/`onLowMemory` so foreground gestures and widgets never flash blank). Never do uncapped `readBytes()` on whole media files or tag headers — scale in-memory tag/rewrite limits to free heap headroom and fall back safely to app-only edits. Close WebDAV `InputStream`s and SMB file handles on every skip/error path.
- **Split `.cue` Track Safety:** Clipped `.cue` tracks (`clipStartMs != null`) share one physical container file (`localUri`). Key per-track hides and app-only tag overrides by `videoId`, block deleting or directly rewriting the shared container file from an individual split track, and match `.m3u`/manual `.cue` imports against raw unsplit physical songs.
- **Cross-Fork Backups:** Keep `BackupFile` compatible with BitChord and other forks (`SCHEMA_VERSION = 1`, optional defaulted fields, explicit `"app"` JSON key validation to reject `{}`/unrelated JSON, `DEVICE_LOCAL` exclusion for device-specific flags/URIs, and type-mismatch isolation in `AppSettings.importPrefs()`).

> Part of the ReChord docs: see the [Documentation Map](../../AGENTS.md#documentation-map).
