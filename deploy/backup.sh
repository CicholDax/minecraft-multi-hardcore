#!/bin/sh
# Back up the server data (worlds, player lists, mod data such as ender chest carry-over).
# Replays (data/recordings) are not backed up: they are kept for 7 days only and can be large.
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
  --exclude=data/mods --exclude=data/.fabric --exclude=data/server.jar \
  --exclude=data/recordings \
  --warning=no-file-changed \
  data || [ $? -eq 1 ]
mv "$ARCHIVE.part" "$ARCHIVE"
chmod 600 "$ARCHIVE"

resume
trap - EXIT

find "$DEST" -name 'mc-*.tar.zst' -mtime +"$KEEP_DAYS" -delete
# Also cap the total size: drop the oldest archives (always keeping the newest one)
MAX_TOTAL_MB=${MAX_TOTAL_MB:-20480}
while [ "$(du -sm "$DEST" | cut -f1)" -gt "$MAX_TOTAL_MB" ] && [ "$(ls -1 "$DEST"/mc-*.tar.zst | wc -l)" -gt 1 ]; do
  oldest=$(ls -1 "$DEST"/mc-*.tar.zst | head -n 1)
  echo "Backups over ${MAX_TOTAL_MB}MB: removing $oldest"
  rm -f "$oldest"
done
echo "Backed up to $ARCHIVE ($(du -h "$ARCHIVE" | cut -f1))"

# ---- Housekeeping, so nothing keeps growing while the server is left alone ----
# The server keeps every day's log forever: keep 30 days
find "$APP_DIR/data/logs" -name '*.log.gz' -mtime +30 -delete 2>/dev/null || true
find "$APP_DIR/data/crash-reports" -type f -mtime +30 -delete 2>/dev/null || true
# Old images, stopped containers and build cache left by redeploys (older than a week)
docker system prune -f --filter until=168h >/dev/null || true
