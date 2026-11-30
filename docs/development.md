# Development

## Module layout

```
common/          kbackup.common.{model,util,compress,crypto,protocol,client}   plain Java 17
server/          kbackup.server.{service,tcp,web}  + resources/static (Vue 3 UI), schema.sql, Dockerfile
desktop-client/  kbackup.desktop (service, scheduler, local web server) + resources/web, packaging/
android-client/  kbackup.android (+ .logic, .ui)   Android app; testable logic is in .logic
```

`settings.gradle` always includes `common`, `server`, `desktop-client`; `android-client` only when `ANDROID_HOME` /
`ANDROID_SDK_ROOT` is set or `-PincludeAndroid=true`. The root `build.gradle` sets group `kbackup`, version `0.1.0`, Java 17
(`--release 17`) and JUnit Platform for all Java modules. Class overview: [common/README.md](../common/README.md).

## Build

```
./gradlew build                                   # common, server, desktop-client
./gradlew :server:bootJar                         # server/build/libs/server-*.jar
./gradlew :server:bootRun                         # needs MySQL; see server/README.md
./gradlew :desktop-client:run                     # UI at http://127.0.0.1:8766/
./gradlew -PincludeAndroid=true :android-client:assembleDebug
docker compose up -d --build                      # whole stack
```

JDK 17+ (the server Docker build uses JDK 25, runtime image is a 17 JRE). If Gradle says the build is "already locked by this
process", run `./gradlew --stop` and retry. The Android module needs the Android SDK and could not be compiled in the original
authoring environment; AGP 9.0.0 is pinned in `android-client/build.gradle`.

The server UI (`server/src/main/resources/static`) and desktop UI (`desktop-client/src/main/resources/web`) are plain Vue 3
files with a vendored `vue.global.prod.js`; there is no npm step.

## Tests

```
./gradlew :common:test
./gradlew :server:test
./gradlew :desktop-client:test
./gradlew -PincludeAndroid=true :android-client:test
```

- `common`: `ProtocolTest` (framing, messages), `UtilTest` (paths, excludes, dates, comparison, guard), `RunnerTest` (runners
  against `FakeServer`).
- `server`: `ServerIntegrationTest` starts the Spring context (H2 in MySQL mode, temp storage folders, a real TCP server) and
  runs the real client runners against it: standard, conflicts, Date Ordered with EXIF, mirror, cancel, admin kill, path
  traversal and bad login, REST auth and settings, self-backup retention, dry-run behaviour.
  `MySqlSchemaTest` checks `schema.sql` on a real MySQL using Testcontainers (`mysql:8.4`, user/password `root`/`root`);
  it is skipped when Docker is not available.
- `desktop-client`: `DesktopTest` runs the scheduler, run manager and local web API against its own copy of `FakeServer`.
- `android-client`: `LogicTest` covers the pure logic in `kbackup.android.logic`.

### FakeServer

`FakeServer` (in `common/src/test/.../client/` and a copy under `desktop-client/src/test/`) is a minimal in-memory protocol
server on an ephemeral port (about 150 lines). It stores files in maps, records plans, deletions and summaries, and has knobs
for rejected paths, slow transfers, the dry-run flag and the settings it sends. Use it to test client behaviour without Spring or
MySQL; it also serves as a readable reference for the server side of the protocol.

### Dry-run snapshot tests

The server dry-run tests (`ServerIntegrationTest`, orders 11-14) take a snapshot of the target directory before a dry run,
run a backup or restore, and assert the snapshot is identical afterwards, including `.kbackup` (`snapshot(Path)` maps every path to a
SHA-256 and modification time, directories to a marker). They cover Standard, Date Ordered and Mirror, a restore on a dry-run target, refused conflict
resolution, and a corrupted block that must still fail and store nothing. When adding behaviour that writes to a target, add a
guard for dry run and extend these snapshot tests.

## Adding a message

1. Add an id to `MessageType` (control 1-29, worker 30+; never reuse ids).
2. Add a record to `Messages` implementing `Message` with `type()` and `write(WireOut)`.
3. Add the decoding case in `Messages.read` (same field order as `write`).
4. Handle it in the server (`BackupTcpServer`, control or worker loop) and in the client (`ControlConnection`, `WorkerPool`,
   or the runners).
5. Update the flow comment at the top of `Messages`, [docs/protocol.md](protocol.md) and the tests (`ProtocolTest`, `FakeServer`).
6. Any change of an existing message is a wire change: bump `Protocol.VERSION` (peers must announce the same version).

## Adding a backup type

1. Add the value (with a new, unique id) to `BackupType`; `Messages.decodeType` maps ids.
2. Client: handle it in `BackupRunner` / `RestoreRunner` (comparison, matching by path, deletions).
3. Server: handle it in `BackupTcpServer` (final placement, dry-run planning, inventory source paths) and `IndexService`
   (source path of indexed files). Check the places that compare against `BackupType.DATE_ORDERED` / `MIRROR`.
4. UI: add the option and label in the server UI (`index.html`), desktop UI (`index.html`, `typeLabel` in `app.js`,
   `RunManager.typeLabel`) and Android (`JobConfig.TYPES`, `typeLabel`).
5. Add runner tests with `FakeServer`, a server integration test and a dry-run snapshot test.

## Other conventions

- Validate every client path with `PathUtil.validateRelative` and resolve with `PathUtil.resolveInside` on the server.
- Server data access is plain JDBC (`JdbcTemplate`); the schema is `server/src/main/resources/schema.sql`
  (`CREATE TABLE IF NOT EXISTS`, run at every start).
- Settings are key/value rows in the `settings` table, edited via `SettingsService.AppSettings`; adding a setting means
  extending the record, `load`, `update`, the web UI and, if clients need it, `SessionSettings` and the `Settings` message.
