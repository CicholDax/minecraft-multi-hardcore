# Multi Hardcore server image (Fabric + our own mod + datapack + ServerReplay + Geyser/Floodgate).
# Build from the repository root:  docker compose build
# Works on both x86_64 and arm64 (Oracle Cloud A1).

ARG JAVA_VERSION=25

# ---------- 1) Build the mod ----------
FROM eclipse-temurin:${JAVA_VERSION}-jdk AS build

WORKDIR /build/mod
# The Gradle wrapper checks the Gradle download against distributionSha256Sum
COPY mod/gradlew mod/build.gradle mod/settings.gradle mod/gradle.properties ./
COPY mod/gradle gradle
RUN chmod 755 gradlew && ./gradlew --no-daemon -q --version
COPY mod/src src
RUN ./gradlew --no-daemon -q build \
 && cp build/libs/multi-hardcore-*.jar /build/multi-hardcore.jar

# Small RCON client used by the healthcheck and backups (the runtime image has no compiler)
COPY docker/Rcon.java /build/Rcon.java
RUN javac --release 25 -d /build/rcon /build/Rcon.java

# ---------- 2) Fetch the Fabric server launcher and mods (pinned in mods.lock, SHA-512 checked) ----------
FROM eclipse-temurin:${JAVA_VERSION}-jdk AS fetch
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /fetch
COPY mods.lock mods.lock
RUN set -eu; \
    grep -Ev '^[[:space:]]*(#|$)' mods.lock | while read -r name sha url; do \
      mkdir -p "$(dirname "$name")"; \
      curl -fsSL -A "multi-hardcore-docker-build" -o "$name" "$url"; \
      echo "$sha  $name" | sha512sum -c -; \
    done

# ---------- 3) Runtime ----------
FROM eclipse-temurin:${JAVA_VERSION}-jre

# rsync: datapack and mod sync. The server runs as an unprivileged user.
RUN apt-get update \
 && apt-get install -y --no-install-recommends rsync \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 1500 minecraft \
 && useradd --uid 1500 --gid 1500 --home-dir /data --no-create-home --shell /usr/sbin/nologin minecraft \
 && mkdir -p /data /opt/mc/mods /opt/mc/config \
 && chown minecraft:minecraft /data

COPY --from=fetch /fetch/fabric-server-launch.jar /opt/mc/fabric-server-launch.jar
COPY --from=fetch /fetch/mods/ /opt/mc/mods/
COPY --from=build /build/multi-hardcore.jar /opt/mc/mods/multi-hardcore.jar
COPY config/server-replay.json /opt/mc/config/server-replay.json
COPY datapack /opt/mc/datapack
# Fail the build if the datapack arrived without its functions (death detection and game rules live there)
RUN test -f /opt/mc/datapack/multi_hardcore/data/multi_hardcore/function/load.mcfunction
COPY docker/server.properties /opt/mc/server.properties.default
COPY --from=build /build/rcon /opt/mc/rcon
COPY docker/entrypoint.sh docker/rcon.sh /opt/mc/
RUN chmod 755 /opt/mc/entrypoint.sh /opt/mc/rcon.sh

USER minecraft
WORKDIR /data
VOLUME /data
EXPOSE 25565/tcp 19132/tcp 19132/udp

ENV MEMORY=4G \
    EULA=false

# Which repository files this image was built from (set by deploy/deploy.sh; compared before restarting)
ARG INPUTS=unknown
LABEL multi-hardcore.inputs=$INPUTS

# Answers "up" once the server accepts RCON commands (i.e. finished starting)
HEALTHCHECK --interval=30s --timeout=15s --start-period=5m --retries=3 \
  CMD /opt/mc/rcon.sh list >/dev/null || exit 1

ENTRYPOINT ["/opt/mc/entrypoint.sh"]
