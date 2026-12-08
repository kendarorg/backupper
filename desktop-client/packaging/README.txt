KBackup desktop client - run, package, autostart
================================================
Run from source:   ./gradlew :desktop-client:run      (UI: http://127.0.0.1:8766/ ; -Dkbackup.port / KBACKUP_PORT, KBACKUP_DATA for data dir)
Distribution zip:  ./gradlew :desktop-client:distZip  (needs a JDK 17+ on the target)
Self-contained:    ./gradlew :desktop-client:jpackageImage     (bundles a trimmed JRE; run on the target OS; needs JDK with jpackage,
                   plus WiX on Windows for jpackageInstaller, dpkg-dev/rpm on Linux, Xcode tools on macOS)
                   ./gradlew :desktop-client:jpackageInstaller
Autostart (pass the launcher of the app image or installed app):
  Linux   : linux/install-autostart.sh <launcher>            (systemd --user unit)
  Windows : windows/install-autostart.ps1 -Launcher <exe>    (scheduled task at logon) or windows/install-startup-folder.cmd <exe>
  macOS   : macos/install-autostart.sh <launcher>            (launchd LaunchAgent)
Uninstall autostart: linux/uninstall.sh [--purge] ; windows/uninstall.ps1 [-Purge] (--purge/-Purge also deletes the data dir)
Data dir: Linux ~/.config/kbackup, Windows %APPDATA%\KBackup, macOS ~/Library/Application Support/KBackup (config.json, logs/, trash/).
See also: ../../docs/user-guide.md (using the client), ../README.md (module overview).
