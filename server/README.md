# server module

Spring Boot app (Java 17): TCP backup service (port 8765), REST API and static Vue 3 UI (port 8080, vendored Vue, no CDN),
MySQL via JDBC. Package root `kbackup.server` (`service`, `tcp`, `web`); schema in `src/main/resources/schema.sql`.

Operating it (deployment, environment variables, volumes, settings, targets, dry run, conflicts, self-backup, troubleshooting):
[docs/server-admin.md](../docs/server-admin.md). Protocol: [docs/protocol.md](../docs/protocol.md).

## Run
- Docker: `docker compose up -d --build` from the repo root. Web UI on 8080, protocol on 8765. First admin: user `admin`,
  password from `KBACKUP_ADMIN_PASSWORD` or generated and printed in the log (`docker compose logs server | grep password`).
- Local: `./gradlew :server:bootRun` with `SPRING_DATASOURCE_URL/USERNAME/PASSWORD`, `KBACKUP_STORAGE_ROOT`,
  `KBACKUP_SELF_BACKUP_DIR` (and optionally `KBACKUP_SETTINGS_DIR`, `KBACKUP_DOWNLOADS_DIR`, `KBACKUP_LOG_DIR`).
- Tests: `./gradlew :server:test` (H2 in MySQL mode; `MySqlSchemaTest` uses Testcontainers MySQL and is skipped without Docker).

## Every target is DRY RUN by default
The server records what it would do and changes nothing under the target. Going live is an explicit admin action
(Targets > Mode, or turn off "Dry run by default" in Settings). Details: [docs/server-admin.md](../docs/server-admin.md#dry-run-workflow).

## Notes
- Self-backup restore is manual: [docs/server-admin.md](../docs/server-admin.md#self-backup-and-manual-restore).
- Files placed in the `/downloads` volume are served at `/downloads/<file>`. There is no client update check yet.
