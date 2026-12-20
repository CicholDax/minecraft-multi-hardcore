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

# The image is made only from these files. Their Git hashes say whether its content changed
# (the image ID itself changes on every build, even when nothing changed).
INPUTS=$(git rev-parse HEAD:mod HEAD:docker HEAD:mods.lock HEAD:config/server-replay.json HEAD:datapack HEAD:compose.yaml \
  | sha256sum | cut -c1-16)
RUNNING_INPUTS=$(sudo docker inspect -f '{{ index .Config.Labels "multi-hardcore.inputs" }}' mc 2>/dev/null || true)
if [ "$INPUTS" = "$RUNNING_INPUTS" ]; then
  echo "The server files did not change ($INPUTS): no rebuild or restart needed."
  # Still apply a changed .env (compose recreates the container only if its settings changed)
  sudo INPUTS="$INPUTS" docker compose up -d --no-build mc
  exit 0
fi
echo "Server files changed (${RUNNING_INPUTS:-none} -> $INPUTS): building"

sudo INPUTS="$INPUTS" docker compose build --quiet mc

ONLINE=$(sudo docker exec mc /opt/mc/rcon.sh list 2>/dev/null | sed -n 's/^There are \([0-9]*\) of.*/\1/p' || true)
if [ "${ONLINE:-0}" -gt 0 ]; then
  echo "$ONLINE player(s) online: warning them 30 seconds before the restart"
  sudo docker exec mc /opt/mc/rcon.sh "say 更新のため、30秒後にサーバーを再起動します。1分ほどで戻ります。" >/dev/null || true
  sleep 30
fi
sudo INPUTS="$INPUTS" docker compose up -d mc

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
