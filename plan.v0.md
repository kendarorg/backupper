# Family Backup System — Pre-Plan

Status: draft, no code. Implementation starts on "proceed".

## 1. Goal and scope

A simple, family-only backup system. Devices push files one way to a self-hosted server running in Docker. Restore is full only. Nothing fancy.

**In scope:** Android, Linux, Windows and Mac clients; Dockerized server with MySQL; web UI for users and admins.

**Out of scope:** versioning/history, partial or point-in-time restore, resumable uploads, quotas, bandwidth throttling beyond parallelism, backing up stored files of the server itself.

## 2. Tech stack

| Area | Choice |
|---|---|
| Language | Plain Java (common library and clients) |
| Build | Gradle for all modules |
| Server | Spring Boot, runs in Docker |
| Database | MySQL (Docker Compose) |
| Web UI | Vue 3, not compiled (no npm/Vite), served as static files by Spring Boot |
| Web API | REST |
| Backup transport | Custom protocol over plain TCP |
| Android | Android 11 (API 30) and later |
| Desktop | Linux, Windows, Mac (client only) |

## 3. Modules

- **common** — protocol messages, framing, versioning, compression (zip first, pluggable), encryption (pluggable, default plain), block checksums, file comparison, date logic, exclude matching, shared models.
- **server** — Spring Boot app: TCP backup service, REST API, web UI hosting, MySQL persistence, storage and temp handling, locking, conflicts, logs, settings.
- **desktop-client** — Linux/Windows/Mac: configuration, scheduler, manual runs, external-drive checks.
- **android-client** — folder browser, scheduler (WorkManager), foreground-service runs, notifications.

## 4. Core concepts

- **User** — exists on the server only (created by an admin). Roles are fixed: `user` and `admin`.
- **Default admin** — created on first access to the server.
- **Device** — identified by user plus a user-chosen device ID, persisted on the client. Pairing is simply connecting and logging in.
- **Backup location (target)** — a per-user folder exposed by the server (e.g. images, docs). May already contain data. Lives under `/storage/xxx` in the container, each mapped to a real host path.
- **Backup job** — on a device: a local source folder paired with one target, plus a backup type and schedule.

## 5. Backup types

### 5.1 Standard
Files copied keeping the source folder structure.

### 5.2 Special (date-grouped)
- Files are placed into date folders on the server: year / month / day, each level optional and configured on the server.
- Source subfolders are kept under the date folders: `Pictures/Camera/img1.jpg` → `2026/11/30/Camera/img1.jpg`.
- Each file is sorted by its own date.
- Existing unordered data in the target is left untouched; only newly backed-up files are sorted.
- The original source path of each file is recorded so restore can rebuild the original layout.
- Same-name file already present in the destination date folder → goes straight to conflicts.

### 5.3 Mirror
- Like standard, but files on the server that no longer exist on the source are deleted.
- Covers renames and moves (otherwise ignored, so they appear as new files in other types).

## 6. Dates

- Server stores both creation and modification times per file, in MySQL and applied to the stored files on disk.
- **Reference date** (used for special grouping):
    - photos → EXIF capture date;
    - other files → creation time where available (Windows/Mac), else last-modified time (Linux, Android).
- All stored dates and date folders use the server's configured timezone.
- On restore, original dates are re-applied on the device.

## 7. Change detection and overwrite rules

For a file with the same name already on the target:

| Situation | Action |
|---|---|
| Not present on target | Upload |
| Size differs or source is newer | Overwrite |
| Same size, target not older | Skip |
| Target newer **and** different size | Conflict |
| Same name in destination date folder (special) | Conflict |

## 8. Conflicts

- Doubtful files are stored in a server-side conflicts area instead of overwriting anything.
- Resolved manually, server side only, through the web UI.
- When a new backup starts on the same target, unresolved conflicts from the previous run are discarded together with their temp files. If still relevant, the new run recreates them.

## 9. Protocol (TCP)

### 9.1 General
- Versioned protocol; version exchanged at connection start.
- Encryption layer is pluggable; default implementation is plain.
- Messages with content over 10 KB are compressed; zip first, other methods pluggable.
- Files sent in blocks of at most 100 KB, each with a checksum.
- Inactivity timeout set in server settings; timeout ends the session and releases the lock.

### 9.2 Session flow
1. Connect, exchange protocol version.
2. Login (user must exist on server) plus device ID.
3. Server sends session settings: exclude patterns, parallelism limit, compression and encryption options.
4. Client selects the target; server acquires the target lock (no concurrent backups on the same target; different targets can run in parallel).
5. Server discards leftover conflicts and temp files for that target.
6. Client requests the server's inventory: file names, dates, sizes, original source paths.
7. Client compares with local files (applying excludes) and sends the list of updates (and, for mirror, the deletions to perform).
8. Client uploads files in parallel, `min(server parallel, client parallel)` at a time, block by block.
9. Server writes each file to the configured temp folder, verifies block checksums, then moves the complete file to its final location and applies dates.
10. Session ends; lock released; run summary logged.

### 9.3 Failures
- No resume: a failed file fails and must be sent again in a later run.
- Partial files are removed from temp on error or timeout.
- Checksum mismatch on a block fails the file.

## 10. Restore

- Full restore only, always started manually.
- Restores the whole target content to the device in the original layout (special backups are un-grouped using recorded source paths).
- Existing local files are overwritten.
- Original dates re-applied.

## 11. Server

### 11.1 Deployment
- Docker Compose: server + MySQL.
- Volumes: targets under `/storage/xxx`, temp folder, MySQL data, logs, settings.

### 11.2 Persistence (MySQL)
- Users, roles, devices.
- Targets and backup jobs.
- File inventory: path, original source path, size, creation and modification times, reference date.
- Sessions, locks, conflicts.
- Run summaries and logs.

### 11.3 Settings (admin, via web UI)
- Date grouping levels for special backups.
- Exclude patterns (wildcards like `*`/`?` or regex).
- Parallelism limit, inactivity timeout, temp folder.
- Logging level and per-file logging toggle.
- Timezone.

### 11.4 Self-backup
- Settings and MySQL dump only; stored files are not backed up by the system.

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
- **Users:** view status of their own backups and run summaries.
- **Admins:** manage users and roles, targets, settings, excludes, logging, conflicts resolution, and view all logs.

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

- Other "doubt" cases for conflicts beyond those listed in section 7.
- Whether EXIF is read on the client or on the server. on server. cheaper
- Whether mirror can be combined with special grouping. NO NEVER
- Whether mirror should delete server files that match exclude patterns. yes
- Multiple devices of the same user backing up to the same target: allowed serialized by the lock
- Checksum algorithm per block (e.g. CRC32 vs SHA-256). CRC32
- Default values: parallelism, inactivity timeout, date grouping levels. 4,15m (killable by admin on webui or the issuing user on client)
- Password storage and session handling for web UI and TCP login. SIMPLEST
- Server-side handling of the default admin if the first access is not by the owner. WHO CARES