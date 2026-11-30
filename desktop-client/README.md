# desktop-client module

Headless Java service for Linux, Windows and macOS (package `kbackup.desktop`): scheduler, manual runs, restore, cancel,
logs and external-drive checks, with a local web UI bound to `127.0.0.1` only (default port 8766; `-Dkbackup.port` or
`KBACKUP_PORT`). It uses the run logic of the `common` module. Windows and macOS are untested.

How to use it: [docs/user-guide.md](../docs/user-guide.md#desktop-client).

## Run and package
- From source: `./gradlew :desktop-client:run` (UI at http://127.0.0.1:8766/).
- Distribution zip: `./gradlew :desktop-client:distZip` (needs JDK 17+ on the target).
- Self-contained image with bundled trimmed JRE: `./gradlew :desktop-client:jpackageImage`; native installer
  `jpackageInstaller` (run on the target OS; needs a JDK with `jpackage`, WiX on Windows, dpkg-dev/rpm on Linux, Xcode tools
  on macOS). Output in `build/jpackage/`.
- Autostart and data directory: [packaging/README.txt](packaging/README.txt) (systemd user unit, Windows scheduled task or Startup
  folder, launchd agent).
- Tests: `./gradlew :desktop-client:test`.

## Notes
- Data directory (config, logs, trash): Linux `~/.config/kbackup`, Windows `%APPDATA%\KBackup`,
  macOS `~/Library/Application Support/KBackup`; `-Dkbackup.data` / `KBACKUP_DATA` overrides. `config.json` holds the server
  password in plaintext (mode 600 where POSIX permissions exist).
- The local UI rejects foreign Host headers and requires an `X-KBackup` header on non-GET requests.
- The default UI port equals the server's TCP port; change it when both run on one machine.
