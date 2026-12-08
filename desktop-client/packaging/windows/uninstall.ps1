# Removes the KBackup desktop client autostart (scheduled task and Startup folder launcher), no admin needed.
# Usage: powershell -ExecutionPolicy Bypass -File uninstall.ps1 [-Purge]
#   -Purge  also delete the data dir (%APPDATA%\KBackup: config, logs, trash)
# The app files themselves (the launcher you installed from) are not touched.
param([switch]$Purge)
$ErrorActionPreference = 'SilentlyContinue'
if (Get-ScheduledTask -TaskName "KBackup") {
    Stop-ScheduledTask -TaskName "KBackup"
    Unregister-ScheduledTask -TaskName "KBackup" -Confirm:$false
    Write-Host "Removed scheduled task."
}
$startup = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Startup\KBackup.cmd"
if (Test-Path $startup) { Remove-Item $startup -Force; Write-Host "Removed Startup folder launcher." }
if ($Purge) {
    $data = if ($env:KBACKUP_DATA) { $env:KBACKUP_DATA } else { Join-Path $env:APPDATA "KBackup" }
    if (Test-Path $data) { Remove-Item $data -Recurse -Force; Write-Host "Removed data dir $data" }
}
Write-Host "KBackup autostart removed."
