# Server administration

## Deployment

The server needs MySQL and Docker. `docker-compose.yml` in the repo root starts both:

```
docker compose up -d --build
```

| Port | Use |
|---|---|
| 8080 | Web UI and REST API (plain HTTP) |
| 8765 | Backup protocol (plain TCP) |

For HTTPS put a reverse proxy in front of 8080. The backup protocol has no TLS; keep it on a trusted network or tunnel it.
See [security notes](../README.md#security-notes-and-limitations).

### First start

On first start, if the `users` table is empty, the server creates the user `admin` with role `admin`.
The password is `KBACKUP_ADMIN_PASSWORD` when set, otherwise 16 random characters printed in the server log:

```
docker compose logs server | grep password
```

The admin must change the password at first login (the web UI blocks everything else until then).
The TCP backup login is not blocked by the "must change" flag.

### Environment variables

Set these in the shell or an `.env` file next to `docker-compose.yml`.

| Variable | Default | Meaning |
|---|---|---|
| `KBACKUP_DB_PASSWORD` | `kbackup` | Password of the MySQL user `kbackup` (used by MySQL and the server) |
| `KBACKUP_DB_ROOT_PASSWORD` | `change-me-root` | MySQL root password |
| `KBACKUP_ADMIN_PASSWORD` | empty | Initial admin password (only used when the first admin is created) |
| `TZ` | `UTC` | Container time zone (logs). The time zone used for dates is a server setting, see below |

Server-side variables (set in the image, compose, or when running the jar). The compose file only sets the datasource
variables, `KBACKUP_ADMIN_PASSWORD` and `TZ`; the others are image defaults.

| Variable | Default (image) | Meaning |
|---|---|---|
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | compose: MySQL service | JDBC connection |
| `KBACKUP_HTTP_PORT` | `8080` | Web UI port inside the container |
| `KBACKUP_TCP_PORT` | `8765` | Backup protocol port inside the container |
| `KBACKUP_STORAGE_ROOT` | `/storage` | Parent folder of all targets |
| `KBACKUP_SELF_BACKUP_DIR` | `/backup-self` | Self-backup output |
| `KBACKUP_SETTINGS_DIR` | `/config` | Folder copied into each self-backup (settings themselves live in MySQL) |
| `KBACKUP_DOWNLOADS_DIR` | `/downloads` | Files served at `/downloads/<file>` |
| `KBACKUP_LOG_DIR` | `/logs` (image), `./logs` otherwise | Log files |
| `KBACKUP_MYSQLDUMP` | `mysqldump` | Dump command (the image includes the MySQL client) |

If you change the ports in the environment, change the `ports:` mapping in `docker-compose.yml` as well.

### Volumes

| Container path | Compose host path | Content |
|---|---|---|
| `/storage` | `./data/storage` | All targets (one subfolder per target) |
| `/var/lib/mysql` (mysql service) | `./data/mysql` | MySQL data |
| `/backup-self` | `./data/backup-self` | Self-backups |
| `/config` | `./data/config` | Copied into self-backups (the server itself writes nothing here) |
| `/logs` | `./data/logs` | `kbackup.log`, rotated weekly, 26 weeks kept |
| `/downloads` | `./data/downloads` | Optional: APK/desktop builds served at `/downloads/` |

### Storage mapping

A target is a folder below `/storage`. To keep a target on another disk, map it into `/storage` in `docker-compose.yml`:

```yaml
    volumes:
      - ./data/storage:/storage
      - /mnt/photos/alice:/storage/alice-images
```

Then create a target with folder `alice-images`. Target folders must not overlap each other, and `.kbackup` is a reserved
name. All files written to the host are owned by root (the container runs as root).

Date and time of stored files: modification times are applied on disk; creation times are stored in MySQL.
Stored files, `tmp`, `conflicts` and `deleted` all live on the same filesystem inside the target (final placement is a rename),
so do not split a target across mounts.

## Users

Admin > Users: create users (name: letters, digits, `.`, `_`, `@`, `-`; case-insensitive; password at least 4 characters),
change roles, reset passwords (the user must change it at next login), delete users (not while they own targets; the last admin
cannot be demoted or deleted). Devices appear automatically when a client logs in; the device ID is chosen on the client.

## Targets

Admin > Targets > New target: owner, name (unique per user, the name clients select), folder below the storage root,
description, intended type (a hint only; the real type is chosen by each client job).
Creating a target creates the folder and `.kbackup/{tmp,conflicts,deleted}` and starts an index scan.

- Existing data in the folder is indexed into MySQL (size, times, relative path). Re-run via "Re-run index scan".
  Index scans read only and also run for dry-run targets.
- Date Ordered targets with existing data: the first scan records each file's source path as its path minus the leading
  date folders (e.g. `2026/11/05/DCIM/IMG_1.jpg` is recorded as `DCIM/IMG_1.jpg`), so clients see these files as already
  present and do not upload them again. If an upload still lands on an existing file without a source path and size and
  CRC32 are equal, the upload is dropped and counted as skipped, not as a conflict.
- Date Ordered with several devices: each file remembers its device. A client only sees its own files (plus scanned ones).
  If another device's file already has the destination name, the new file is stored as `IMG_0001 (device).JPG`.
- Mirror on a non-empty target: everything that is not on the source is moved to `.kbackup/deleted`. The UI warns when the
  intended type is Mirror.
- A Mirror target belongs to one device: the first live Mirror backup binds it (shown in Targets). Mirror backups and
  restores from another device are refused ("target is mirrored by device X"). Use "Clear" after replacing a PC.
  Dry runs neither bind nor are refused. Standard and Date Ordered targets stay shared.
- Existing databases are upgraded automatically (new columns `targets.bound_device`, `files.device`).
- Removing a target deletes the record and index, not the files.
- A target can be used by one session at a time (backup or restore); other targets run in parallel.

The `.kbackup` folder is created in every target root: `tmp` (uploads in progress), `conflicts` (stored conflicts),
`deleted` (mirror deletions, one batch folder per run named by epoch milliseconds). The name is reserved and excluded from
scans, backup and restore.

## Settings reference

Admin > Settings. Stored in MySQL and applied immediately; clients receive them at login.

| Setting | Default | Notes |
|---|---|---|
| Date grouping (Year, Month, Day) | all on | Date Ordered folder levels, fixed order; at least one |
| Exclude patterns | none | One per line. `regex:<re>` (whole-path match); wildcard without `/` matches a name or any directory segment; with `/` matches the whole relative path; `*` no slash, `**` any, `?` one char; case-sensitive. Excluded files are also removed by Mirror |
| Dry run by default | on | See [Dry run workflow](#dry-run-workflow) |
| Parallelism limit | 4 | 1..32; clients use the lower of this and their own value |
| Inactivity timeout | 15 min | Minimum 10 seconds. Any message on the control connection (clients ping every 30 s, even during long server work) or file block resets it; it only fires when the client is gone. Ends the session and releases the lock |
| `.kbackup/deleted` retention | 30 days | Purged hourly; skipped for dry-run targets and busy targets |
| Mirror guard: percent / min files | 30 / 50 | Deletion step is aborted when deletions exceed both |
| Log level | INFO | ERROR, WARN, INFO, DEBUG |
| Per-file logging | off | Logs every file; for testing |
| Timezone | UTC | Used for date folders and dates; set it (e.g. `Europe/Berlin`) before using Date Ordered |
| Self-backup schedule | NONE | NONE, DAILY, WEEKLY; time (HH:mm) and weekday in the server timezone |

## Dry run workflow

Every target starts in dry run (`Dry run by default` is on). In dry run the server does the whole session but stores and
changes nothing under the target (not even `.kbackup`) and does not update the inventory. File data is still uploaded and
fully verified, then discarded; only the first 4 MB of each file are held in memory (for EXIF). Planned actions
(UPLOAD / OVERWRITE / CONFLICT / DELETE, restore: DOWNLOAD, with the computed destination for Date Ordered) are shown under
My backups / All runs > Planned actions; the first 10,000 are kept, counts cover everything, unchanged files are only counted.
For an image larger than 4 MB without EXIF in its first 4 MB, the plan uses file times and says so (a live run may differ).

Workflow:

1. Create the target, run the client job once. The run shows as `DRY RUN`.
2. Open the run's planned actions and check them (especially Mirror deletions and Date Ordered destinations).
3. Targets > Mode: select "live (confirm)" for that target and confirm. Or switch off "Dry run by default" in Settings
   (confirmation required) to make all targets without an override live.
4. Run again. A running session keeps the mode it started with.

Per target modes: inherit server default, force dry run, live. Conflicts cannot be resolved on dry-run targets.
REST: `PUT /api/admin/targets/{id}/dryrun` with `{"mode":"LIVE","confirmLive":true}`.

## Conflicts

A file is a conflict when the target copy is newer and the size differs, or (Date Ordered) an unmatched new file has the name
of a different file in the destination date folder. The new version is stored in `.kbackup/conflicts` and nothing is
overwritten. Admin > Conflicts lists them with sizes and dates; resolve each with:

- Keep existing: discard the new version.
- Use new: replace the existing file.
- Keep both: store the new version next to the existing one under a name with ` (conflict <id>-<n>)`.

Unresolved conflicts are kept until resolved, replaced by a newer conflict for the same source file, or expired after the
".kbackup/deleted retention" period. Resolution needs the target to be idle and live.

## Sessions

Admin > Sessions lists active sessions (user, device, target, progress) with a Kill button. Killing tells the client, drops all
connections, cleans `tmp`, releases the lock and logs the run as cancelled. Users can see their own sessions but not kill them.

## Self-backup and manual restore

Admin > Self-backup shows the last run and has "Run now". With a schedule set (Settings) it runs at the configured time in the
server timezone. Each run creates `backup-self/backup-<yyyyMMdd-HHmmss>/` containing:

- `dump.sql` (`mysqldump --single-transaction --routines`)
- `settings.properties` (the settings table)
- `config/` (copy of `/config`)

The last 7 are kept. Stored files are not included. If the dump fails, the run is logged as failed (`dump.err` is not kept
on success).

Manual restore:

1. Stop the server: `docker compose stop server`.
2. Load the dump into an empty `kbackup` database, e.g.
   `docker compose exec -T mysql mysql -uroot -p"$KBACKUP_DB_ROOT_PASSWORD" kbackup < data/backup-self/backup-<ts>/dump.sql`
   (drop and recreate the database first if it already contains tables).
3. Copy `config/` back to `data/config` if you use it.
4. Start the server. Target folders are not part of the dump; restore the stored files separately.

## Logs

- Admin > Logs: log entries in MySQL (filter by level, text, user), kept 60 days. Run summaries are kept about 6 months.
- Files: `/logs/kbackup.log` (`data/logs`), weekly rotation, 26 files kept. Container output: `docker compose logs server`.
- Per-file logging is off by default; enable it in Settings for debugging.

## Client downloads

Files placed in the `/downloads` volume are served at `http://<host>:8080/downloads/<file>` (no authentication, no automatic
update check in the clients).

## Troubleshooting

| Symptom | Check |
|---|---|
| Cannot find the admin password | `docker compose logs server \| grep password`. It is only generated when the database has no users; otherwise reset via a different admin or the database |
| Client: "target is in use by another session" | Another backup/restore holds the lock; wait, or kill it in Sessions. Locks are released on timeout |
| Client: "unknown target" | Targets are per user; the target must be owned by the logging-in user |
| Client login fails | User, password and device ID must be valid (device ID required, max 100 chars). Failed logins are delayed by 1 s |
| Nothing is stored | The target is in dry run; see [Dry run workflow](#dry-run-workflow) |
| Date folders use the wrong day | Set the Timezone setting; check the file's EXIF date |
| Target creation fails | Folder must be below `/storage`, must not overlap another target and must be writable |
| Self-backup failed | Check the result on the Self-backup page and the log; the mysqldump command needs to reach MySQL with the datasource credentials |
| Mirror did not delete | The deletion guard aborted it, a folder could not be read (.NET client), or the run had failures: deletions are only executed when the run finishes without failures. See the run message. Override per job on the client |
| Client: "target is mirrored by device X" | Mirror targets belong to one device; clear the binding in Targets if the PC was replaced |
| Server does not start | MySQL must be healthy first (compose waits for the healthcheck); check `docker compose logs server` |
