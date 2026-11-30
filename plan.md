# Family Backup System — Plan

Status: reviewed draft, no code. Implementation starts on "proceed".

## 1. Goal and scope

A simple, family-only backup system. Devices push files one way to a self-hosted server running in Docker. Restore is full only. Nothing fancy.

**In scope:** Android, Linux, Windows and Mac clients; Dockerized server with MySQL; web UI for users and admins.

**Out of scope:** versioning/history, partial or point-in-time restore, resumable uploads, quotas, bandwidth throttling beyond parallelism, two-way sync, backing up stored files of the server itself.

## 2. Tech stack

| Area | Choice |
|---|---|
| Language | Plain Java (common library and clients) |
| Build | Gradle for all modules |
| Server | Spring Boot, runs in Docker |
| Database | MySQL (Docker Compose) |
| Web UI | Vue 3, not compiled (no npm/Vite), served as static files by Spring Boot |
| Web API | REST over plain HTTP (anyone wanting HTTPS adds a reverse proxy) |
| Backup transport | Custom protocol over plain TCP; encryption layer pluggable, default plain |
| Android | Android 11 (API 30) and later |
| Desktop | Linux, Windows, Mac (client only) |

## 3. Modules

- **common** — protocol messages, framing, versioning, compression (zip first, pluggable), encryption (pluggable, default plain), block checksums, file comparison, date logic, exclude matching, path normalization/validation, shared models.
- **server** — Spring Boot app: TCP backup service, REST API, web UI hosting, MySQL persistence, storage handling, locking, conflicts, logs, settings, self-backup.
- **desktop-client** — Linux/Windows/Mac headless Java service with a local web UI (127.0.0.1 only): configuration, scheduler, manual runs, restore, cancel, logs, external-drive checks. Autostart per OS (systemd user unit, Windows Startup/scheduled task, launchd). Packaged per OS with `jpackage` (bundled trimmed JRE).
- **android-client** — folder browser, scheduler (WorkManager), foreground-service runs, notifications.

## 4. Core concepts

- **User** — exists on the server only (created by an admin). Roles are fixed: `user` and `admin`.
- **Default admin** — created on first access; password from an environment variable if set, otherwise generated and printed in the server log; must be changed after first login. First access by a non-owner is not handled.
- **Device** — identified by user plus a user-chosen device ID, persisted on the client. Pairing is simply connecting and logging in.
- **Backup location (target)** — a per-user folder exposed by the server (e.g. images, docs). May already contain data. Lives under `/storage/xxx` in the container, each mapped to a real host path.
- **Backup job** — on a device: a local source folder paired with one target, plus a backup type and schedule.
- **`.kbackup` folder** — created by the server at the root of each target: `.kbackup/tmp` (temp uploads), `.kbackup/conflicts` (conflict storage), `.kbackup/deleted` (mirror deletions). The name `.kbackup` is reserved: it is excluded from scans, inventory, backup and restore; a client finding it in a source folder rejects the job with an error; the server rejects any client path containing it.
- **Index scan** — when a target is created or first used, the server indexes existing files into MySQL (size, times, relative path; for standard/mirror the relative path doubles as source path). Re-runnable from the admin UI.

## 5. Backup types

### 5.1 Standard
Files copied keeping the source folder structure.

### 5.2 Date Ordered
- Files are placed into date folders on the server: year / month / day, each level optional and configured on the server. Default: all three levels. Order is fixed; at least one level must stay enabled. Month and day are zero-padded (`2026/11/05`).
- Source subfolders are kept under the date folders: `Pictures/Camera/img1.jpg` → `2026/11/30/Camera/img1.jpg`.
- Each file is sorted by its own reference date, computed on the server after upload (EXIF read server-side).
- Existing unordered data in the target is left untouched; only newly backed-up files are sorted. Pre-existing files have no recorded source path and never match; restore returns them at their current relative path.
- The original source path of each file is recorded so restore can rebuild the original layout.
- Matching is by **original source path**, not by destination: a matched file follows the rules of §7 (if an overwrite changes the reference date the server moves it to the new date folder). An unmatched file is new; if a different file already has that name in the destination date folder, it goes to conflicts.
- Changing the grouping setting only affects newly placed or re-placed files.

### 5.3 Mirror
- Like standard, but files on the server that no longer exist on the source (or match an exclude pattern) are moved to `.kbackup/deleted`. This includes pre-existing target data not on the source; the admin UI warns when a mirror job points at a non-empty target.
- Covers renames and moves (otherwise ignored, so they appear as new files in other types).
- Never combined with Date Ordered grouping.
- Deletion guard: the deletion step is aborted (uploads still proceed) and an error logged if the source is empty/unreadable, or deletions exceed 30% of the target's files and more than 50 files. Overridable per job or by a one-off forced run.
- Multiple devices on one mirror target: mirror deletes anything not on the source, regardless of which device wrote it. Two-way sync is out of scope.
- `.kbackup/deleted` is purged after N days (default 30, admin configurable).

## 6. Dates

- Server stores both creation and modification times per file, in MySQL, and applies them to stored files on disk where the OS allows (modification time on Linux disk).
- Where the source has no real creation time (Linux, Android), creation time is stored as the modification time.
- **Reference date** (used for Date Ordered grouping):
    - photos → EXIF capture date (read on the server);
    - other files → creation time where available (Windows/Mac), else last-modified time (Linux, Android).
- All stored dates and date folders use the server's configured timezone.
- On restore, the modification time is set everywhere; creation time also where the OS supports it (Windows, Mac).

## 7. Change detection and overwrite rules

For a file matched on the target (by relative path, or by source path for Date Ordered). Rules are evaluated in order, first match wins. Times within 2 seconds are considered equal (FAT/exFAT rounding).

| # | Situation | Action |
|---|---|---|
| 1 | Not present on target | Upload |
| 2 | Target newer **and** size differs | Conflict |
| 3 | Size differs, or source newer | Overwrite |
| 4 | Otherwise (same size, target not older) | Skip |
| – | Unmatched file whose name exists in the destination date folder (Date Ordered) | Conflict |

## 8. Conflicts

- Doubtful files are stored in `.kbackup/conflicts` instead of overwriting anything.
- Resolved manually, server side only, through the web UI.
- Unresolved conflicts persist until resolved, replaced by a newer conflict for the same source file, or expired (same retention as `.kbackup/deleted`).
- Restore to a case-insensitive OS: a file whose name collides by case with another goes to a local conflicts report and is not overwritten (see §10).

## 9. Protocol (TCP)

### 9.1 General
- Versioned protocol; version exchanged at connection start.
- Encryption layer is pluggable; default implementation is plain.
- Messages with content over 10 KB are compressed; zip first, other methods pluggable.
- Files sent in blocks of at most 100 KB, each with an index and a CRC32. The file's first message declares total size and block count; the last carries a whole-file CRC32. A file is accepted only if all block indices are present, size matches and the whole-file CRC32 matches.
- Inactivity timeout set in server settings (default 15 min); activity on any connection resets it; timeout ends the session and releases the lock.
- Paths on the wire: UTF-8, relative, `/` separator, NFC-normalized by the client. The server rejects absolute paths, `..`, empty segments and `.kbackup`, and verifies the resolved path stays inside the target root (symlink escape).

### 9.2 Connections
- **Control connection:** version, login, settings, target selection and lock, inventory, file list, cancel, summary. Owns the session, lock and timeout.
- **Worker connections:** up to `min(server parallel, client parallel)` (default parallelism 4). Each opens with the session token from the control connection and transfers one file at a time, block by block. The token is random 128-bit, valid only while the control connection lives, bound to user, device and target. Closing the control connection drops all workers and cleans `tmp`.

### 9.3 Backup session flow
1. Connect, exchange protocol version.
2. Login (user must exist on server; password sent in the login message) plus device ID.
3. Server sends session settings: exclude patterns, parallelism limit, compression and encryption options.
4. Client selects the target; server acquires the target lock (no concurrent backups or restores on the same target; different targets run in parallel).
5. Server discards leftover temp files for that target (conflicts are kept).
6. Client requests the server's inventory: file names, dates, sizes, original source paths.
7. Client compares with local files (applying excludes) and sends the list of updates (and, for mirror, the deletions to perform, subject to the guard).
8. Client opens worker connections and uploads files in parallel.
9. Server writes each file to `.kbackup/tmp`, verifies blocks and whole-file checks, computes the final location (reading EXIF for Date Ordered), moves it with a same-filesystem rename and applies dates.
10. Session ends; lock released; run summary logged.

### 9.4 Restore session flow
1. Steps 1–4 as above (restore takes the target lock).
2. Server sends the full inventory (relative path, source path, size, times). `.kbackup` is never sent.
3. Client computes local paths (Date Ordered: recorded source path, else relative path). For mirror targets it also computes local files to delete (excludes applied).
4. Client downloads in parallel over worker connections; writes to a local temp name, verifies, renames over the existing file, applies dates.
5. Mirror only: after all downloads succeed (no failed file), local files not in the inventory are moved to a trash folder in the client's data directory (purged after 30 days). The deletion guard of §5.3 applies in reverse (empty server inventory, or over 30% and 50 files), overridable by explicit confirmation.
6. Session ends, lock released, summary logged on client and server.

### 9.5 Cancel and kill
- Admin: web UI "active sessions" list (user, device, target, start, progress) with a kill button. Users may view their own sessions but not kill them.
- User: "cancel" on the client sends a cancel message on the control connection. If the connection is gone, the inactivity timeout cleans up.
- Both abort the session, clean `tmp`, release the lock and log the run as "cancelled" with the files done so far.

### 9.6 Failures
- No resume: a failed file fails and must be sent again in a later run.
- Partial files are removed from temp on error or timeout.
- Checksum or integrity mismatch fails the file.

## 10. Restore

- Full restore only, always started manually; mirror-target restore always asks for confirmation first.
- Restores the whole target content to the device in the original layout (Date Ordered backups un-grouped using recorded source paths).
- Existing local files are overwritten. Standard/Date Ordered restore never deletes; mirror restore also removes extra local files (§9.4).
- Original dates re-applied (§6).
- Windows restore replaces forbidden characters (`<>:"|?*`) and trailing dots/spaces with `_` and logs each rename. Case collisions on case-insensitive OSes are reported, not overwritten.
- Symlinks on the source are skipped by backup and logged.

## 11. Server

### 11.1 Deployment
- Docker Compose: server + MySQL (MySQL client installed in the server image for dumps).
- Volumes: targets under `/storage/xxx`, MySQL data, logs, settings, `backup-self`.

### 11.2 Persistence (MySQL)
- Users (bcrypt-hashed passwords), roles, devices.
- Targets and backup jobs.
- File inventory: path, original source path, size, creation and modification times, reference date.
- Sessions, locks, conflicts.
- Run summaries and logs.

### 11.3 Settings (admin, via web UI)
- Date grouping levels for Date Ordered backups.
- Exclude patterns (wildcards like `*`/`?` or regex).
- Parallelism limit (default 4), inactivity timeout (default 15 min).
- `.kbackup/deleted` retention (default 30 days).
- Mirror deletion guard thresholds.
- Logging level and per-file logging toggle.
- Timezone.
- Self-backup schedule.

### 11.4 Self-backup
- Settings files and a `mysqldump` copied to the `backup-self/` host-mapped volume; last 7 kept.
- No schedule by default; admin can schedule (daily/weekly, time in server timezone) and always has a "run now" button. The UI shows last run time and result.
- Restore is manual and documented. Stored files are not backed up by the system.

### 11.5 Security
- Passwords hashed with bcrypt. Web UI uses a standard Spring session cookie over HTTP; HTTPS is the admin's job via reverse proxy. TCP encryption is pluggable (default plain).
- Failed logins incur a short fixed delay; no other brute-force protection.

## 12. Clients

### 12.1 Common behavior
- User logs in; user and device ID persisted locally.
- Backup jobs: choose local source folder and server target.
- Scheduled runs and manual runs; restore is manual only.
- Errors logged locally and on the server.

### 12.2 Desktop (Linux, Windows, Mac)
- Source can be on an external drive; before each run the client checks the drive is present, otherwise skips the run and logs the error on client and server.
- Failures are logged (no notifications).

### 12.3 Android
- Custom folder browser showing folders and a preview of the ten most recent files.
- Requires "all files access" permission (sideloaded app).
- Scheduling via WorkManager with optional conditions: on Wi-Fi, charging.
- Actual run in a foreground service with a progress notification.
- Setup asks for battery-optimization exemption; shows vendor-specific guidance (Samsung, Xiaomi, Huawei, etc.) where possible.
- Missed-run check on app open, charging start, or Wi-Fi connect; runs if conditions allow, notifies if missed too long.
- Notifications for failed or missed backups.

## 13. Web UI

- Vue 3, no build step, served by Spring Boot; talks to REST API.
- **Users:** view status of their own backups, run summaries and active sessions.
- **Admins:** manage users and roles, targets (incl. index scan, non-empty mirror warning), settings, excludes, logging, conflicts resolution, active sessions with kill, self-backup, and view all logs.

## 14. Logging and notifications

- Run summary (start, end, outcome, counts) kept 6 months.
- Standard logs rotate weekly.
- Per-file logging off by default; admin can enable it from the UI for testing and debugging.
- Logs viewable in the web UI.
- Android shows notifications; other clients only log.

## 15. Client updates (if easy)

- Server hosts the latest APK and desktop builds.
- Clients check the version at connect and offer the update; Android asks the user to confirm the install.

## 16. Open points

- None blocking. Additional "doubt" cases for conflicts beyond §7 are out of scope for v1.
