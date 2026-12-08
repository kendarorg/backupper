# KBackup (Family Backup System)

A small, self-hosted, one-way backup system for a family. Devices push files to a server running in Docker.
Restore is always a full restore. There is no versioning, no two-way sync and no resumable upload.

This README describes what is implemented.

## Features

- Server (Spring Boot + MySQL) in Docker: custom TCP backup protocol, REST API and a Vue 3 web UI (no build step).
- Clients: desktop (Linux, Windows, macOS; headless service with a local web UI), a Windows tray client in .NET ([dotnet-client](dotnet-client/README.md)) and Android (11+, API 30).
- Three backup types per job: Standard, Date Ordered, Mirror.
- Dry run by default: a new target only records what it would do (see below).
- Per-user backup targets (folders under `/storage`), roles `user` and `admin`.
- Block-wise transfer with CRC32 checks (per block and per file), zip compression for large control messages (file data is sent raw), parallel uploads, heartbeat in both directions.
- Conflict handling (files stored aside, resolved by an admin in the web UI), target locking, cancel and admin kill.
- Admin settings in the web UI: excludes, date folder levels, parallelism, timeouts, mirror guard, logging, timezone, self-backup.
- Self-backup of server settings and a MySQL dump (last 7 kept).

## Architecture

```mermaid
flowchart LR
    subgraph Devices
        D[Desktop client<br/>local UI 127.0.0.1:8766]
        A[Android client]
    end
    subgraph Docker
        S[Server<br/>TCP 8765 / HTTP 8080]
        M[(MySQL)]
        ST[/storage/...<br/>targets/]
    end
    B[Browser] -- HTTP 8080 --> S
    D -- TCP 8765 --> S
    A -- TCP 8765 --> S
    S --> M
    S --> ST
```

```
common (plain Java)  <--  server (Spring Boot)
        ^
        +-------------  desktop-client (Java service + local web UI)
        +-------------  android-client (Android app)
```

`common` holds the protocol, framing, comparison and path rules and the client run logic (`BackupRunner`,
`RestoreRunner`), so both clients and the server share one implementation.

## Backup types

The type is chosen per job on the client. A target's "intended type" in the web UI is only a hint (it enables the
non-empty-mirror warning).

| Type | Behaviour |
|---|---|
| Standard | Files are copied keeping the source folder structure. |
| Date Ordered | The server places each file in year/month/day folders (levels configurable, default all three, at least one required), e.g. `2026/11/30/Camera/img1.jpg`. The date is the photo's EXIF capture date (read on the server), otherwise creation time (Windows/macOS) or modification time (Linux/Android). The original path is recorded so restore rebuilds the original layout. Existing files in the target are left alone; changing the grouping only affects newly placed files. |
| Mirror | Like Standard, but files on the server that are no longer on the source (or match an exclude) are moved to `.kbackup/deleted` (purged after 30 days by default). This includes pre-existing files in the target. A deletion guard aborts the deletion step (uploads still happen) when the source is empty or when deletions exceed 30% of the target's files and more than 50 files (both configurable); it can be overridden per job or per run. Mirror restore also moves extra local files to the client's local trash (30 days) after a confirmation. |

Change detection for existing files: not on target -> upload; target newer and size differs -> conflict; size differs or
source newer -> overwrite; otherwise skip (times within 2 seconds are equal).

## Dry run (default) and going live

Every target starts in dry run. The whole session runs (login, lock, inventory, comparison, file data is transferred and
verified) but the server stores and changes nothing under the target, and the run is flagged `DRY RUN`. The planned actions
(upload, overwrite, conflict, delete, and restore downloads) are listed in the web UI under My backups / All runs.
A restore in dry run downloads and verifies data but writes nothing locally.

To go live: log in as admin, review a dry-run plan, then either set the target to "live" in Targets (confirmation required)
or switch off "Dry run by default" in Settings. Details: [docs/server-admin.md](docs/server-admin.md#dry-run-workflow).

## Modules

| Module | Description | README |
|---|---|---|
| `common` | Protocol, framing, compression, path and date logic, client runners | [common/README.md](common/README.md) |
| `server` | Spring Boot server: TCP service, REST API, web UI, MySQL | [server/README.md](server/README.md) |
| `dotnet-client` | Windows tray client (.NET, WinForms), same protocol, unit tests | [dotnet-client/README.md](dotnet-client/README.md) |
| `desktop-client` | Headless Java service with local web UI, scheduler, autostart packaging | [desktop-client/README.md](desktop-client/README.md) |
| `android-client` | Android app (WorkManager, foreground service) | [android-client/README.md](android-client/README.md) |

Documentation: [server admin](docs/server-admin.md), [user guide](docs/user-guide.md),
[wire protocol](docs/protocol.md), [development](docs/development.md).

## Quick start

1. Start the server (needs Docker with Compose):
   ```
   docker compose up -d --build
   ```
   Web UI: `http://<host>:8080`. Backup protocol: port `8765`.
2. Find the first admin login. User `admin`; the password is `KBACKUP_ADMIN_PASSWORD` if you set it before the first start,
   otherwise it is generated and printed in the log:
   ```
   docker compose logs server | grep password
   ```
   You must change it at first login. The admin account is only created when the users table is empty.
3. In the web UI: Users > New user (for each family member), then Targets > New target (owner, name, folder below
   `/storage`, e.g. `alice/images`). To store on a real host path, map it in `docker-compose.yml`
   (e.g. `/mnt/photos/alice:/storage/alice-images`) and use `alice-images` as folder.
4. Desktop client: install/run it, open `http://127.0.0.1:8766/`, enter server, user, password and device ID under
   Settings, add a job. See [docs/user-guide.md](docs/user-guide.md).
5. Android: build and sideload the APK, enter the server settings, grant all files access, add a job.
6. The first runs are dry runs. Check the planned actions, then switch the target live.

## Building from source

- Gradle wrapper in the repo root (Gradle 9.1); JDK 17 or newer. The Docker image builds with JDK 25 and runs on a 17 JRE.
  If Gradle reports "already locked by this process", run `./gradlew --stop` and retry.
- `./gradlew build` builds `common`, `server` and `desktop-client`.
- `android-client` is only included when `ANDROID_HOME` / `ANDROID_SDK_ROOT` is set or `-PincludeAndroid=true` is passed
  (it needs the Android SDK and the Android Gradle Plugin from `google()`):
  `./gradlew -PincludeAndroid=true :android-client:assembleDebug`.
- Server jar: `./gradlew :server:bootJar`. Desktop: `./gradlew :desktop-client:run`, `distZip`, `jpackageImage`
  (see [desktop-client/README.md](desktop-client/README.md)).

## Running tests

```
./gradlew :common:test :server:test :desktop-client:test
```

Server tests use H2 in MySQL mode. `MySqlSchemaTest` uses Testcontainers (`mysql:8.4`, user/password `root`/`root`) and is
skipped when Docker is not available. Android unit tests (`:android-client:test`) need the Android SDK.
See [docs/development.md](docs/development.md).

## Security notes and limitations

- Both transports are plain: the web UI/REST is HTTP and the backup protocol is TCP with no encryption (the encryption layer
  is pluggable, default plain). Run on a trusted LAN/VPN, or put a reverse proxy in front of port 8080 for HTTPS. The backup
  port 8765 has no TLS option; tunnel it (VPN/SSH/stunnel) if it crosses an untrusted network.
- The login password is sent in the login message in clear over the backup protocol.
- The desktop client stores the server password in plaintext in `config.json` (file mode 600 on POSIX systems). The Android
  app stores it in app-private preferences, also unencrypted.
- Passwords on the server are bcrypt-hashed. Failed logins incur a 1 second delay; there is no other brute-force protection.
- No versioning (an overwrite replaces the old file), no resume (a failed file is sent again in the next run), no quotas.
- Stored files are not covered by self-backup.
- The server container runs as root; files in targets are owned by root on the host.

## Known gaps

- Client update check is not implemented: the server only serves files placed in `/downloads` at
  `/downloads/<file>`; clients do not check or offer updates.
- The Android client has not been compiled in the development environment (no Android SDK) and has not been tested on a
  device. `android-client/build.gradle` (AGP version) may need adjusting.
- Windows and macOS desktop behaviour (autostart scripts, `jpackage` packaging, creation-time handling) is untested.
- Mirror deletion guard overrides and conflicts only exist as described above; there is no other "doubt" detection.
