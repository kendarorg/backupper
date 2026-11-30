@echo off
rem Fallback if scheduled tasks are not allowed: puts a launcher in the user's Startup folder.
rem Usage: install-startup-folder.cmd "C:\Path\KBackup\KBackup.exe"
if "%~1"=="" (echo launcher path required & exit /b 1)
> "%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\KBackup.cmd" echo @start "" /min "%~1"
echo Installed in Startup folder. UI: http://127.0.0.1:8765/
