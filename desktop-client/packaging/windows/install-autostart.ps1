# Registers a per-user scheduled task that starts KBackup at logon (no admin needed).
# Usage: powershell -ExecutionPolicy Bypass -File install-autostart.ps1 -Launcher "C:\Path\KBackup\KBackup.exe"
param([Parameter(Mandatory=$true)][string]$Launcher)
$action  = New-ScheduledTaskAction -Execute $Launcher
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$set     = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName "KBackup" -Action $action -Trigger $trigger -Settings $set -Force | Out-Null
Start-ScheduledTask -TaskName "KBackup"
Write-Host "Installed. UI: http://127.0.0.1:8766/"
