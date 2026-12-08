# KBackup .NET desktop client (Windows)

Tray app that replaces the Java desktop client and its local web UI. Same protocol (version 2, TCP 8765); needs the server fixes of this release (heartbeat, uncompressed file blocks).

- `src/KBackup.Core` protocol, engine (scan, plan, upload, restore, deletion guard), config, scheduler, run manager. No UI, runs anywhere.
- `src/KBackup.App` WinForms tray app (net8.0-windows).
- `tests/KBackup.Tests` unit tests, including byte-for-byte checks against frames written by the Java code (`java-frames.txt`).

Build and test: `dotnet test KBackup.sln`

Single self-contained exe: `dotnet publish src/KBackup.App -c Release -r win-x64 -o publish`

Config (`kbackup.json`) and log (`kbackup.log`) live next to the exe. Autostart: Settings, "Start with Windows" (shortcut in the Startup folder).

Retry: connection failures and "target in use" are retried after 15 minutes. A mirror run skips all deletions when a folder could not be read. Locked files are skipped and logged. Not included: encryption, outbound compression, parallel workers, installer, VSS, local web UI.
