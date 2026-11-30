# common module

Shared library: protocol, framing, comparison/path/date rules and the client run logic. See the [root README](../README.md) and [docs/development.md](../docs/development.md).

Plain Java 17, no Spring/Android dependencies. Package root `kbackup.common`. Build/test: `./gradlew :common:test`
(Gradle wrapper 9.1.0 in repo root; JDK 17+ required; bytecode is `--release 17`).

## Packages and key classes

| Package | Classes |
|---|---|
| `model` | `BackupType` (STANDARD/DATE_ORDERED/MIRROR), `SessionMode` (BACKUP/RESTORE), `Action` (UPLOAD/OVERWRITE/CONFLICT/SKIP), `Outcome`, `Target`, `FileEntry` (server inventory entry; `restorePath()`), `LocalFile`, `UpdateItem`, `DateGrouping`, `SessionSettings`, `RunSummary` |
| `util` | `PathUtil` (NFC, `validateRelative`, `containsReserved`, `resolveInside(root, rel)` incl. symlink-escape check), `WindowsNames`, `ExcludeMatcher`, `FileComparator` (change detection), `DatePaths` (reference date, zero-padded date folders/destination), `DeletionGuard`, `Checksums` |
| `compress` | `Compressor` (pluggable, id byte), `ZipCompressor`, `Compressors` registry |
| `crypto` | `Encryption` (pluggable, applied to every frame body), `PlainEncryption` (default) |
| `protocol` | `Protocol` (VERSION=1, BLOCK_SIZE=100KB, threshold 10KB), `Messages` (all message records, flow documented in its javadoc), `MessageChannel` (framing, compression, encryption; use on both sides), `FileTransfer` (block send/receive with per-block + whole-file CRC32), `WireIn/WireOut`, exceptions |
| `client` | `ClientConfig`, `ControlConnection`, `WorkerPool`, `BackupRunner`, `RestoreRunner`, `BackupJob`, `RestoreJob`, `BackupSource`, `RestoreTarget`, `RunCallbacks`, `CancelToken`, `Progress`, `LogLevel` |

## Wire format and dry run
Framing, message list, session flows, integrity checks and dry-run semantics are documented in
[docs/protocol.md](../docs/protocol.md); `Messages` javadoc has the compact flow. Constants are in `Protocol`
(`VERSION=1`, `BLOCK_SIZE`, `COMPRESSION_THRESHOLD`, `MAX_FRAME`, `CHUNK_ITEMS`, `TOKEN_LENGTH`).

Dry run does not change the wire traffic. `TargetSelected.dryRun` and `RunSummary.dryRun` are required booleans;
`ControlConnection.dryRun()` exposes the flag, `RunSummary.toLine()` labels it. `RestoreRunner` receives and verifies data through
`FileTransfer.receive` into a null stream and writes nothing locally (no `openTemp`/`commit`; mirror only reports extras).
Dry-run file events use `WOULD_UPLOAD`, `WOULD_OVERWRITE`, `WOULD_CONFLICT`, `WOULD_DOWNLOAD`, `WOULD_DELETE` (see `RunCallbacks`).

## Server usage (for the server module)
Use `MessageChannel.of(socket)` per connection (set `setEncryption`/`setCompressor` from settings), `channel.receive()`
in a loop, reply with `Messages.*` records. For file data use `FileTransfer.receive(ch, fileBegin, outputStream, ...)`
(verifies indices, sizes and CRCs, drains on error so the channel stays in sync; delete temp file if `!result.ok()`),
and `FileTransfer.send(...)` for downloads. Validate every client path with `PathUtil.validateRelative` and resolve
with `PathUtil.resolveInside`. Use `DatePaths` for Date Ordered backup destinations (`referenceDate` -> `destination`),
`FileComparator` is client-side but available for server-side recheck. The server must: issue a 16-byte random token
(`Protocol.TOKEN_LENGTH`) in `TargetSelected`, accept `WorkerHello` with it, apply the `PlanChunk` actions
(`UPLOAD/OVERWRITE/CONFLICT` for files the client will then upload; `deletions` = target paths to move to `.kbackup/deleted`),
and for Date Ordered backups decide the final path itself (client only sends source-relative path in `FileBegin.path`).
The server's `InventoryChunk` should use chunks of `Protocol.CHUNK_ITEMS` entries, last chunk `last=true`
(an empty inventory is one empty chunk with last=true).
`common/src/test/java/kbackup/common/client/FakeServer.java` is a ~150-line reference implementation.

## Client usage (desktop / android)
```java
ClientConfig cfg = new ClientConfig().server(host, port).credentials(user, pw, deviceId).parallelism(4);
CancelToken cancel = new CancelToken();           // cancel.cancel() from the UI thread
RunSummary s = BackupRunner.run(cfg, new BackupJob("images", BackupType.MIRROR /*, forceDeletions*/), mySource, callbacks, cancel);
RunSummary r = RestoreRunner.run(cfg, new RestoreJob("images", BackupType.STANDARD), myRestoreTarget, callbacks, cancel);
List<Target> ts; try (ControlConnection c = ControlConnection.open(cfg)) { ts = c.listTargets(); }  // pairing / target picker
```
Runs are blocking and never throw for run failures (outcome FAILED/PARTIAL/CANCELLED + message in `RunSummary`; also
sent to the server). Clients implement:
* `BackupSource.list(warn)` - all regular files recursively, relative '/' paths, skip symlinks (call `warn`), throw `IOException`
  if unreadable/missing (external drive); `open(path)`. Created time = modified where no creation time exists.
* `RestoreTarget` - `isCaseSensitive()`, `needsWindowsNames()`, `listExisting()`, `openTemp/commit(path, created, modified)/discardTemp`,
  `moveToTrash`. Called concurrently for different paths. `commit` renames the temp over the final file and sets dates.
* `RunCallbacks` (all optional): `log`, `progress` (per block, throttle it), `fileEvent`, `confirm` (mirror-restore deletion guard override).
Runners handle: excludes (server settings), `.kbackup` rejection, NFC normalization, invalid-path skipping, comparison
(change detection rules), mirror deletion list + guard, parallel upload/download (`min(client, server)` workers), keepalive pings, cancel
(sends `Cancel`, closes workers), restore path computation (source path else relative), Windows sanitising + log/`RENAMED` events,
case-collision reporting (`COLLISION` events, counted in `RunSummary.conflicts`), mirror local deletion to trash only after all
downloads succeeded. The caller is responsible for asking the user to confirm a mirror restore before calling, for the
external-drive check, scheduling, and for the local trash purge (30 days) and local logs.

## Conventions / notes
* Exclude patterns (`ExcludeMatcher`): `regex:<re>` (whole-path match); wildcard without `/` matches the name or any directory segment;
  with `/` matches the whole relative path (parent dir match excludes children); `*` no slash, `**` any, `?` one char. Case-sensitive.
* Date Ordered backups: client matches inventory by `FileEntry.sourcePath`, pre-existing files (null sourcePath) never match.
  The "name already exists in destination date folder -> conflict" rule can only be decided server-side.
* Time compare uses modification time only, 2000 ms tolerance (`FileComparator`).
