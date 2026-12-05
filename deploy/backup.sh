#!/bin/sh
# Back up the server data (worlds, player lists, plugin data such as ender chest carry-over).
# Run by mc-backup.timer. Pauses saving through RCON while the archive is written.
# Usage: backup.sh [app dir, default /opt/multi-hardcore] [backup dir, default /var/backups/multi-hardcore]
set -eu

APP_DIR=${1:-/opt/multi-hardcore}
DEST=${2:-/var/backups/multi-hardcore}
KEEP_DAYS=${KEEP_DAYS:-7}
CONTAINER=mc

mkdir -p "$DEST"
chmod 700 "$DEST"

rcon() {
  docker exec "$CONTAINER" /opt/mc/rcon.sh "$@"
}

RUNNING=false
if [ "$(docker inspect -f '{{.State.Health.Status}}' "$CONTAINER" 2>/dev/null || true)" = healthy ]; then
  RUNNING=true
fi

resume() {
  if [ "$RUNNING" = true ]; then
    rcon save-on >/dev/null || echo "[WARN] save-on failed" >&2
  fi
}

if [ "$RUNNING" = true ]; then
  rcon save-off >/dev/null
  trap resume EXIT
  rcon save-all flush >/dev/null
  sleep 5
fi

ARCHIVE="$DEST/mc-$(date +%Y%m%d-%H%M).tar.zst"
tar --zstd -cf "$ARCHIVE.part" -C "$APP_DIR" \
  --exclude=data/libraries --exclude=data/versions --exclude=data/cache \
  --exclude=data/logs --exclude=data/.rcon-password --exclude='data/plugins/*.jar' \
  --exclude='data/plugins/spark' --exclude='data/plugins/bStats' \
  --warning=no-file-changed \
  data || [ $? -eq 1 ]
mv "$ARCHIVE.part" "$ARCHIVE"
chmod 600 "$ARCHIVE"

resume
trap - EXIT

find "$DEST" -name 'mc-*.tar.zst' -mtime +"$KEEP_DAYS" -delete
echo "Backed up to $ARCHIVE ($(du -h "$ARCHIVE" | cut -f1))"
