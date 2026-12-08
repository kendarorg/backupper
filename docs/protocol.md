# Wire protocol

Version 2. Plain TCP (default port 8765), implemented in the `common` module
(`kbackup.common.protocol`: `Protocol`, `Messages`, `MessageChannel`, `FileTransfer`). The reference for message fields is
`Messages.java`; `common/src/test/java/kbackup/common/client/FakeServer.java` is a small reference server.

## Framing

```
frame  = int32 bodyLength  encrypt( byte compressionId, byte messageType, payload )
```

- Big endian. Strings are `int32 length` + UTF-8 bytes (length -1 = null, used for a missing `sourcePath`). Booleans are one byte. `bytes` are `int32 length` + data.
- The payload is compressed when larger than 10 KB and the result is smaller. `compressionId` 0 = none, 1 = zip (zlib stream). FileBlock messages are never compressed.
  The receiver accepts any registered id.
- `encrypt` is the pluggable `Encryption` (default `PlainEncryption`, identity). The server announces the method in `Settings`
  (`plain` today).
- Maximum frame body: 16 MB (also limits decompressed size). Bad lengths are protocol errors.
- File data blocks are at most 100 KB (`Protocol.BLOCK_SIZE`).
- Paths on the wire: UTF-8, relative, `/` separator, NFC-normalized by the client. The server rejects absolute paths, `..`,
  empty segments and `.kbackup`, and checks that the resolved path stays inside the target root (including symlinks).

## Message types

| Id | Message | Fields |
|---|---|---|
| 1 | Hello | version, software |
| 2 | Error | code, message |
| 3 | Login | user, password, deviceId |
| 4 | LoginResult | ok, message |
| 5 | Settings | excludePatterns[], parallelism, compression, encryption, dateYear, dateMonth, dateDay, mirrorGuardPercent, mirrorGuardMinFiles, inactivityTimeoutSec, timezone |
| 6 | ListTargets | - |
| 7 | TargetList | targets[] (name, description) |
| 8 | SelectTarget | targetName, mode (0 backup, 1 restore), backupType (0 standard, 1 date ordered, 2 mirror) |
| 9 | TargetSelected | ok, message, token (16 bytes), dryRun |
| 10 | InventoryRequest | - |
| 11 | InventoryChunk | entries[] (path, sourcePath, size, createdMs, modifiedMs), last |
| 12 | PlanChunk | items[] (path, action, size, createdMs, modifiedMs), deletions[], last, forceDeletions |
| 13 | PlanAck | ok, message |
| 14 | Cancel | - |
| 15 | Cancelled | reason |
| 16 | Finish | RunSummary: outcome, startMs, endMs, uploaded, overwritten, conflicts, skipped, deleted, failed, bytes, message, dryRun |
| 17 | FinishAck | - |
| 18 / 19 | Ping / Pong | - |
| 30 | WorkerHello | token |
| 31 | WorkerReady | ok, message |
| 32 | FileBegin | path, size, blockCount, createdMs, modifiedMs |
| 33 | FileBlock | index, crc32, data |
| 34 | FileEnd | crc32 (whole file) |
| 35 | FileAbort | reason |
| 36 | FileResult | ok, message |
| 37 | DownloadRequest | path |

Enumerations: action UPLOAD 0, OVERWRITE 1, CONFLICT 2, SKIP 3 (never sent in a plan); outcome SUCCESS 0, PARTIAL 1, FAILED 2,
CANCELLED 3. Inventory and plan lists are chunked with `Protocol.CHUNK_ITEMS` (2000) entries; the final chunk has
`last = true` (an empty inventory is one empty chunk).

## Connections

- **Control connection**: Hello exchange, login, settings, target selection and lock, inventory, plan, cancel, finish, pings. The server reads this connection on a dedicated thread: every message resets the session inactivity timer and Ping is answered with Pong immediately, even during a long server-side operation. Clients ping every 30 s and treat the server as dead after about 3 minutes without any message.
- **Plan**: the server collects all PlanChunks, applies the deletion guard once on the last chunk and sends exactly one PlanAck. Mirror deletions are executed when Finish arrives with no failures.
- **Mirror targets** belong to one device (bound on the first live mirror backup; an admin can clear it). **Date Ordered** inventories only contain the session device's files plus files found by the index scan; a name taken by another device's file is stored with a ` (device)` suffix.
  It owns the session, the target lock and the inactivity timeout (`inactivityTimeoutSec` from the settings; any activity on
  any connection resets it). Before login the server allows 60 seconds.
- **Worker connections**: up to `min(server parallelism, client parallelism)`. Each opens with Hello, then
  `WorkerHello(token)`, and transfers one file at a time. The token is random (128 bit), valid only while the control
  connection lives, and bound to user, device and target. Closing the control connection drops all workers and cleans `tmp`.

The client sends `Hello(version)` first; the server answers with its own `Hello` and, on a version mismatch, an
`Error(VERSION)`. The first message after Hello decides the connection type: `Login` (control) or `WorkerHello` (worker).

## Session flows

### Backup

1. Hello exchange.
2. `Login(user, password, deviceId)` -> `LoginResult`, then `Settings` when ok. (The password is sent in clear.)
3. Optional `ListTargets` -> `TargetList` (the user's own targets), used by pairing and target pickers.
4. `SelectTarget(name, BACKUP, type)` -> `TargetSelected(ok, token, dryRun)`. The server acquires the target lock (an error
   message says who holds it) and, in a live session, creates `.kbackup` folders, cleans `tmp`. Unresolved conflicts are kept.
5. `InventoryRequest` -> `InventoryChunk*`.
6. The client compares local files (excludes applied, `.kbackup` rejected) with the inventory and sends `PlanChunk*`
   (files it will upload with their action, and for Mirror the target paths to delete) -> `PlanAck`. First matching
   rule decides the action (times within 2 s count as equal): no target entry -> upload; target newer and size differs
   -> conflict; size differs or source newer -> overwrite; otherwise skip. Deletions are only accepted for Mirror and
   are subject to the deletion guard, which the client applies and the server re-applies unless `forceDeletions` is set;
   a refused plan gets `PlanAck(false)`.
7. The client opens workers and uploads. Per file: `FileBegin`, `FileBlock*`, `FileEnd` -> `FileResult`.
   In a Date Ordered session `FileBegin.path` is the source-relative path; the server chooses the final path.
8. `Finish(summary)` -> `FinishAck`; the server logs the run and releases the lock.

### Restore

1-3 as above. `SelectTarget(name, RESTORE, type)`. `InventoryRequest` -> `InventoryChunk*` (`.kbackup` is never listed).
The client computes local paths (recorded source path, else relative path) and, for Mirror, the local files to delete.
Over workers it sends `DownloadRequest(path)` and receives `FileBegin`, `FileBlock*`, `FileEnd` (or `Error`/`FileAbort` if
the file cannot be sent). The client writes to a temp name, verifies, renames over the existing file and applies dates.
Mirror only: after all downloads succeeded, extra local files go to the local trash (the guard applies in reverse; the user
confirms). No plan is sent. Then `Finish`.

### Cancel and kill

`Cancel` on the control connection -> `Cancelled`; the server aborts the session, cleans `tmp` and releases the lock. An admin
kill or an inactivity timeout sends `Cancelled` unsolicited on the control connection. If the connection is simply gone, the
timeout cleans up.

## Integrity

A file is accepted only if all block indices `0..n-1` arrive in order, each block's CRC32 matches, the total size equals
`FileBegin.size` and the whole-file CRC32 in `FileEnd` matches. On a problem the receiver drains to `FileEnd`/`FileAbort` so
the connection stays usable, and answers `FileResult(ok=false)` (uploads) or fails the file (downloads). Partial files are
removed. There is no resume: the file is sent again in the next run.

## Dry run

`TargetSelected.dryRun` tells the client the server runs this session in dry run; `RunSummary.dryRun` marks the summary
(all counts are "would" counts). The wire traffic is identical to a live run: uploads send every block, and the server verifies
them (failures still give `FileResult(ok=false)`) and discards the data. For restore the server sends real data; the client
verifies and discards it and writes nothing locally (Mirror: it only reports local extras). Clients label such runs `DRY RUN`
and use the statuses `WOULD_UPLOAD`, `WOULD_OVERWRITE`, `WOULD_CONFLICT`, `WOULD_DOWNLOAD`, `WOULD_DELETE`.
