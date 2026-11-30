#!/bin/sh
# Usage: install-autostart.sh /Applications/KBackup.app/Contents/MacOS/KBackup
set -e
LAUNCHER="${1:?path to launcher required}"
DEST="$HOME/Library/LaunchAgents/com.kbackup.desktop.plist"
mkdir -p "$HOME/Library/LaunchAgents"
sed "s|@LAUNCHER@|$LAUNCHER|" "$(dirname "$0")/com.kbackup.desktop.plist" > "$DEST"
launchctl unload "$DEST" 2>/dev/null || true
launchctl load "$DEST"
echo "Installed. UI: http://127.0.0.1:8765/"
