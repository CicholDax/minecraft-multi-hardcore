#!/bin/sh
# Run a console command through RCON inside the container.
# Example (on the host): docker compose exec mc /opt/mc/rcon.sh "whitelist add Steve"
exec java -XX:TieredStopAtLevel=1 -Xmx32m -cp /opt/mc/rcon Rcon "$@"
