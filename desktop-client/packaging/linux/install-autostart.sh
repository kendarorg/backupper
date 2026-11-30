#!/bin/sh
# Usage: install-autostart.sh /path/to/KBackup/bin/KBackup   (jpackage app image launcher, or build/install/desktop-client/bin/desktop-client)
set -e
LAUNCHER="${1:?path to launcher required}"
DIR="$HOME/.config/systemd/user"
mkdir -p "$DIR"
sed "s|@LAUNCHER@|$LAUNCHER|" "$(dirname "$0")/kbackup.service" > "$DIR/kbackup.service"
systemctl --user daemon-reload
systemctl --user enable --now kbackup.service
# keep running without an open login session (optional): loginctl enable-linger "$USER"
echo "Installed. UI: http://127.0.0.1:8765/   Logs: journalctl --user -u kbackup"
