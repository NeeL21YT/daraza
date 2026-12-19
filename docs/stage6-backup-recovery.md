# Daraza Stage 6 — Backup, Restore & Recovery

## Implemented in this increment

Daraza now has a manual local backup and restore flow in Settings. Android's Storage Access Framework selects the destination/source, so the app does not request broad filesystem access.

Backups are encrypted with AES-256-GCM. A passphrase of at least eight characters is required; there is no silent unencrypted fallback. The passphrase is processed with PBKDF2-HMAC-SHA256 and a fresh random 16-byte salt. Every backup also receives a fresh random 12-byte GCM nonce. This passphrase design keeps a backup restorable after reinstall without storing a recovery secret in the app database.

The encrypted payload contains a small versioned header and a ZIP payload with:

- `metadata.properties`: format version, Room database version, creation timestamp, and app version.
- `database.sqlite`: a checkpointed SQLite snapshot of the complete Room database.

Credentials/API keys are stored outside Room and are not copied. Cache files, temporary files, and device-specific files are excluded. Temporary files are deleted in `finally` blocks.

## Restore safety

Restore first decrypts and stages the file in the app cache, checks the format and database versions, runs SQLite `PRAGMA integrity_check`, and confirms the expected Room `user_version`. An invalid, corrupted, incompatible, or incorrectly decrypted backup returns an error before touching the active database.

After explicit confirmation in Settings, Room is closed, the validated staged database is atomically moved into the active database path, stale WAL/SHM sidecars are removed, and Room is reopened. This preserves IDs, relationships, timestamps, financial history, and database triggers exactly. It avoids row-by-row deletion and insertion, which would violate Daraza's append-only transaction and immutable repayment protections. No financial calculation or business rule is changed.

A restore replaces active local data and cannot be undone from inside the app. Users are warned before decryption. A backup stored only on the same device does not protect against device loss.

## Deliberate limitations / next work

The first safe increment intentionally implements manual backup and restore only. Automatic scheduled backups are not yet enabled: a WorkManager worker needs a configured destination/retention policy and a separate protected key lifecycle so it never stores a user passphrase in plaintext or silently falls back to unencrypted output. Device synchronization remains disabled/experimental because Daraza does not yet have safe change tracking, pairing, conflict records, or an established end-to-end encrypted transport. Financial conflicts must never be silently overwritten.

The next increment should add WorkManager plus a Keystore-protected automatic-backup key, configurable frequency and retention, last-known-good protection, backup history/storage reporting, and deterministic worker tests. If synchronization is pursued later, it should use an established authenticated-encryption protocol and explicit conflict records rather than a custom crypto or merge protocol.

## Validation status

- `:app:compileDebugKotlin` succeeds with Android Studio's bundled JDK.
- Full unit/instrumentation coverage for corrupted files, interrupted writes, storage exhaustion, restore rollback, large datasets, and backup relationship preservation remains to be added before Stage 6 is considered complete.
