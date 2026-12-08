#!/bin/sh
# Removes the KBackup desktop client autostart (systemd --user unit).
# Usage: uninstall.sh [--purge]
#   --purge  also delete the data dir (~/.config/kbackup: config, logs, trash)
# The app files themselves (the launcher you installed from) are not touched.
set -e
UNIT="$HOME/.config/systemd/user/kbackup.service"
if command -v systemctl >/dev/null 2>&1; then
  systemctl --user disable --now kbackup.service 2>/dev/null || true
fi
rm -f "$UNIT"
if command -v systemctl >/dev/null 2>&1; then
  systemctl --user daemon-reload 2>/dev/null || true
fi
if [ "$1" = "--purge" ]; then
  DATA="${KBACKUP_DATA:-$HOME/.config/kbackup}"
  rm -rf "$DATA"
  echo "Removed data dir $DATA"
fi
echo "KBackup autostart removed."
