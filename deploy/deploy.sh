#!/bin/sh
# Deploy the latest main on the server: pull, build the image, and restart only if it changed.
# Run on the server:  sh /opt/multi-hardcore/deploy/deploy.sh
# The repository at /opt/multi-hardcore is a clone of main; data/ and .env are not tracked
# by Git and are never touched here.
set -eu

APP_DIR=${APP_DIR:-/opt/multi-hardcore}
BRANCH=${BRANCH:-main}
cd "$APP_DIR"

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "[ERROR] $APP_DIR has local changes to tracked files. Commit them in the repository instead:" >&2
  git status --short --untracked-files=no >&2
  exit 1
fi
git fetch --quiet origin "$BRANCH"
git checkout --quiet "$BRANCH"
git merge --quiet --ff-only "origin/$BRANCH"
echo "Deploying $(git log -1 --format='%h %s')"

# Host-side files (backup timer and script) follow the repository too
sudo install -m 644 deploy/mc-backup.service /etc/systemd/system/mc-backup.service
sudo install -m 644 deploy/mc-backup.timer /etc/systemd/system/mc-backup.timer
sudo systemctl daemon-reload

sudo docker compose build --quiet mc

NEW_IMAGE=$(sudo docker image inspect -f '{{.Id}}' multi-hardcore:latest)
RUNNING_IMAGE=$(sudo docker inspect -f '{{.Image}}' mc 2>/dev/null || true)
if [ "$NEW_IMAGE" = "$RUNNING_IMAGE" ]; then
  echo "The server image did not change: no restart needed."
  exit 0
fi

ONLINE=$(sudo docker exec mc /opt/mc/rcon.sh list 2>/dev/null | sed -n 's/^There are \([0-9]*\) of.*/\1/p' || true)
if [ "${ONLINE:-0}" -gt 0 ]; then
  echo "$ONLINE player(s) online: warning them 30 seconds before the restart"
  sudo docker exec mc /opt/mc/rcon.sh "say 更新のため、30秒後にサーバーを再起動します。1分ほどで戻ります。" >/dev/null || true
  sleep 30
fi
sudo docker compose up -d mc

i=0
while [ "$(sudo docker inspect -f '{{.State.Health.Status}}' mc)" != healthy ]; do
  i=$((i + 1))
  if [ "$i" -gt 36 ]; then
    echo "[ERROR] The server did not become healthy within 6 minutes. Check: sudo docker compose logs mc" >&2
    exit 1
  fi
  sleep 10
done
echo "Server is up with the new image."
