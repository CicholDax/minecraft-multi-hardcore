#!/bin/sh
# Build the plugin jar (the Linux counterpart of build.bat).
# Usage: build-plugin.sh <dir where paper.jar was run once> <output dir>
# Libraries are found by name, so this needs no update when Paper is upgraded.
# Other plugin jars already in the output dir (DiscordSRV) are put on the classpath too.
set -eu

SERVER_DIR=$1
OUT=$2
L="$SERVER_DIR/libraries"

if [ -z "$(find "$L" -name 'paper-api-*.jar' 2>/dev/null)" ]; then
  echo "[ERROR] paper-api was not found under $L. Run paper.jar once first." >&2
  exit 1
fi

# The set of libraries differs a little between Paper builds: use the ones present
CP=""
for pattern in \
  'paper-api-*.jar' \
  'adventure-api-*.jar' \
  'adventure-key-*.jar' \
  'adventure-text-serializer-commons-*.jar' \
  'adventure-text-serializer-gson-*.jar' \
  'adventure-text-serializer-json-*.jar' \
  'adventure-text-serializer-plain-*.jar' \
  'examination-api-*.jar' \
  'option-*.jar' \
  'bungeecord-chat-*.jar' \
  'jspecify-*.jar' \
  'guava-*.jar'; do
  jar=$(find "$L" -name "$pattern" | sort | tail -n 1)
  if [ -n "$jar" ]; then
    CP="$CP:$jar"
  fi
done
for jar in "$OUT"/*.jar; do
  if [ -e "$jar" ]; then
    CP="$CP:$jar"
  fi
done
CP=${CP#:}

rm -rf "$OUT/classes"
mkdir -p "$OUT/classes"
javac -nowarn --release 25 -encoding UTF-8 -cp "$CP" -d "$OUT/classes" $(find plugin/src -name '*.java')
cp plugin/src/plugin.yml "$OUT/classes/"
jar --create --file "$OUT/MultiHardcoreDeathInfo.jar" -C "$OUT/classes" .
rm -rf "$OUT/classes"
echo "Built $OUT/MultiHardcoreDeathInfo.jar"
