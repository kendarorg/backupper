# User guide

Your administrator creates your user and your backup targets. A target is a folder on the server (for example `images`).
A backup job on your device pairs a local folder with one target.

## Web UI

Open `http://<server>:8080` and log in. A new user must change the password at first login; use the new password in the
clients afterwards.

My backups shows, for each of your targets: file count, open conflicts, mode (`DRY RUN` or `LIVE`), whether a session is
running, and the last run. Below are your active sessions (view only) and your run summaries. A run flagged `DRY RUN` has a
"Planned actions" view listing what would have happened. You can change your password at the bottom of the page.
Users cannot create targets or resolve conflicts; ask an administrator.

If a target is in dry run, nothing is stored yet. Ask the administrator to switch it live once the plan looks right.

## Backup types

Pick a type per job:

- **Standard**: copies files keeping the folder structure.
- **Date Ordered**: the server files them into date folders (year/month/day by default) by photo date (EXIF) or file date.
  Restore puts them back where they came from. Several phones can use one target: same file names do not collide.
- **Mirror**: as Standard, and files that are no longer on your device are moved to the server's deleted folder (kept 30 days
  by default). Use it only with targets meant to hold exactly what is on the device. A safety guard stops deletions if your
  folder is empty or a large share of the files is missing. Deletions happen only after the whole run succeeded. A Mirror target belongs to the first device that backs up to it.

Overwrites replace the old version on the server; there is no version history. If the server copy is newer and differs in size,
the new file is stored aside as a conflict for an administrator to resolve.

## Desktop client

Install by running the packaged app, or from source with `./gradlew :desktop-client:run`
(see [desktop-client/README.md](../desktop-client/README.md) for packaging and autostart). Open the local UI at
`http://127.0.0.1:8766/` (only reachable from the same computer; change the port with `-Dkbackup.port` or `KBACKUP_PORT`).
If the same machine runs the server, the two ports collide: set another desktop port.

1. Settings: server address, port (8765 by default, the server's backup port), user, password and a device ID (pre-filled from the host name; keep it
   stable and unique). "Parallel transfers" (1-16, default 4). Save and "Test connection".
2. Jobs > New job: name, source folder (Browse), server target ("Load from server"), type, schedule, enabled.
   Schedule: manual only, every N minutes, daily at a time, or weekly on chosen days. Runs missed while the computer was off
   are started at the next check.
3. "Run now" starts a backup. Mirror jobs also have "Force run" (overrides the deletion guard once) and a job option to always
   override it. "Cancel" stops a running job.
4. Activity shows runs; dry runs are marked `DRY RUN` and counts are what would happen. Logs shows the local log (weekly files in
   the data directory, 26 weeks kept).

If the source folder is on an external drive that is not present, the run is skipped and the error is logged locally and on the
server. Symlinks are skipped. Files and folders named `.kbackup` are not allowed in a source folder (the job is rejected).

### Restore

"Restore" on a job downloads the whole target into the job's source folder, overwriting existing files and restoring modification
times (and creation times where the OS supports it). It never deletes in Standard or Date Ordered. A Mirror restore also moves
local files that are not on the server to the local trash (`trash/` in the data directory, purged after 30 days) and always asks
for confirmation. On Windows, forbidden characters in names are replaced by `_` and logged; case-only name collisions are reported
and not overwritten. A restore holds the target lock like a backup.

### Data directory

Linux `~/.config/kbackup` (or `$XDG_CONFIG_HOME/kbackup`), Windows `%APPDATA%\KBackup`, macOS
`~/Library/Application Support/KBackup`; override with `-Dkbackup.data` or `KBACKUP_DATA`. It holds `config.json` (including the
password in plaintext), `logs/` and `trash/`.

## Android

Requires Android 11 or later. The app is sideloaded (no store); build it as described in
[android-client/README.md](../android-client/README.md) or install an APK your administrator provides.
Note: the Android client has not been tested on a device yet.

1. Server settings: host, port, user, password, device ID (generated from the phone model; editable). "Save and test login"
   reports how many targets are available.
2. Grant "all files access" when the app asks ("Allow access to manage all files"). Without it the app cannot read or restore
   folders. Allow notifications as well.
3. Add backup job: name, local folder (Choose folder: a browser showing folders and the ten most recent files), server target,
   type, schedule and conditions.
   Schedules: every hour, 6 hours, 12 hours, daily or weekly. Options: only on Wi-Fi (unmetered network), only while charging,
   enabled.
4. "Run now" starts immediately; a foreground service shows a progress notification with a cancel action. "Restore" asks for
   confirmation (Mirror warns that extra local files are moved to a trash folder).

Scheduling uses WorkManager. The app also checks for overdue jobs when opened, when charging starts and when Wi-Fi connects, and
runs the job if its conditions are met. If a job stays overdue longer than half its interval (at least one hour) because the
conditions were not met, you get a "missed backup" notification. Failed backups also notify. Dry runs are labelled as such.

### Battery guidance

Android and especially vendor skins stop background work. In the app tap "Allow background running" (battery-optimization
exemption) and "Vendor tips" for steps specific to Samsung, Xiaomi/Redmi/POCO, Huawei/Honor, Oppo/Realme/OnePlus, Vivo/iQOO,
Asus, Nokia/HMD, Sony and Motorola/Lenovo; other devices get generic steps. In general: set the app's battery usage to
"Unrestricted", enable autostart where the vendor has such a setting, and lock the app in the recent-apps screen. See also
https://dontkillmyapp.com.
