#!/bin/sh
# Container entrypoint: the Linux counterpart of start.bat.
# - first start: creates server.properties, eula.txt and an RCON password inside /data
# - every start: installs our plugin jars and the datapack
# - when the plugin leaves next-world.requested (/nextworld), deletes the world and starts again
set -eu
cd /data

PROPS=server.properties
MARKER=next-world.requested

# set_prop KEY VALUE: set a key in server.properties, adding it if missing
set_prop() {
  if grep -q "^$1=" "$PROPS"; then
    tmp=$(mktemp)
    awk -v k="$1" -v v="$2" 'BEGIN { FS = OFS = "=" } $1 == k { print k "=" v; next } { print }' "$PROPS" >"$tmp"
    cat "$tmp" >"$PROPS"
    rm -f "$tmp"
  else
    printf '%s=%s\n' "$1" "$2" >>"$PROPS"
  fi
}

if [ "$EULA" != "true" ]; then
  echo "[ERROR] Set EULA=true to accept the Minecraft EULA (https://aka.ms/MinecraftEULA)." >&2
  exit 1
fi
echo "eula=true" >eula.txt

if [ ! -s "$PROPS" ]; then
  echo "Creating server.properties from the default"
  cp /opt/mc/server.properties.default "$PROPS"
fi

# RCON is only reachable inside the container (the port is never published);
# backups use it to pause saving.
if [ ! -s .rcon-password ]; then
  (umask 077 && head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' >.rcon-password)
fi
# Settings the container setup depends on: these always win over manual edits
set_prop server-port 25565
set_prop enable-rcon true
set_prop rcon.port 25575
set_prop rcon.password "$(cat .rcon-password)"
set_prop broadcast-rcon-to-ops false
set_prop enable-query false
set_prop management-server-enabled false
chmod 600 "$PROPS"

# Our own plugin jars are part of the image: refresh them on every start
mkdir -p plugins
rm -f plugins/DiscordSRV-Build-*.jar   # drop an older version left by a previous image
cp -f /opt/mc/plugins/*.jar plugins/

LEVEL=$(sed -n 's/^level-name=//p' "$PROPS" | tr -d '\r')
LEVEL=${LEVEL:-world}

JAVA_PID=""
STOPPING=false
on_term() {
  STOPPING=true
  if [ -n "$JAVA_PID" ]; then
    # Paper saves the worlds and the plugins save their data on SIGTERM
    kill -TERM "$JAVA_PID" 2>/dev/null || true
  fi
}
trap on_term TERM INT

while :; do
  if [ -e "$MARKER" ]; then
    echo "Deleting the ended world: $LEVEL"
    rm -rf "./$LEVEL" "./${LEVEL}_nether" "./${LEVEL}_the_end"
    rm -f "$MARKER"
  fi

  # Install the datapack so the rule also applies to a freshly created world
  mkdir -p "$LEVEL/datapacks"
  rsync -a --delete /opt/mc/datapack/multi_hardcore/ "$LEVEL/datapacks/multi_hardcore/"

  java -Xms"$MEMORY" -Xmx"$MEMORY" \
    -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 \
    -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch \
    -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M \
    -XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 \
    -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 \
    -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:+PerfDisableSharedMem \
    -XX:MaxTenuringThreshold=1 \
    -Dusing.aikars.flags=https://mcflags.emc.gs -Daikars.new.flags=true \
    ${JAVA_EXTRA_OPTS:-} \
    -jar /opt/mc/paper.jar --nogui &
  JAVA_PID=$!

  set +e
  wait "$JAVA_PID"
  STATUS=$?
  # wait returns early when a signal arrives: keep waiting for Java to finish saving
  while kill -0 "$JAVA_PID" 2>/dev/null; do
    wait "$JAVA_PID"
    STATUS=$?
  done
  set -e
  JAVA_PID=""

  if [ "$STOPPING" = false ] && [ -e "$MARKER" ]; then
    echo "Next world requested: restarting"
    continue
  fi
  echo "Server exited with status $STATUS"
  exit "$STATUS"
done
