# Multi Hardcore server image (Paper + our own plugin + datapack).
# Build from the repository root:  docker compose build
# Works on both x86_64 and arm64 (Oracle Cloud A1).

ARG JAVA_VERSION=25

# ---------- 1) Fetch Paper and build the plugin ----------
FROM eclipse-temurin:${JAVA_VERSION}-jdk AS build

# Pin the Paper build and its checksum (see https://fill.papermc.io/v3/projects/paper/versions/<ver>/builds).
ARG PAPER_VERSION=26.3
ARG PAPER_BUILD=273
ARG PAPER_SHA256=2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364

RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /build
RUN curl -fsSL -A "multi-hardcore-docker-build" -o paper.jar \
      "https://fill-data.papermc.io/v1/objects/${PAPER_SHA256}/paper-${PAPER_VERSION}-${PAPER_BUILD}.jar" \
 && echo "${PAPER_SHA256}  paper.jar" | sha256sum -c - \
 # Extract the libraries Paper ships with, so the plugin can be compiled against them
 && java -Dpaperclip.patchonly=true -jar paper.jar

# DiscordSRV: Discord integration, also needed to compile our plugin (keep in step with build.bat)
ARG DISCORDSRV_VERSION=1.30.5
ARG DISCORDSRV_URL=https://cdn.modrinth.com/data/UmLGoGij/versions/ATlquwiT/DiscordSRV-Build-1.30.5.jar
ARG DISCORDSRV_SHA256=ef2fa1f2eb146c7c77412b7190a7dd33f1fc91282683fe45407739554c8aefef
RUN mkdir -p out \
 && curl -fsSL -A "multi-hardcore-docker-build" -o "out/DiscordSRV-Build-${DISCORDSRV_VERSION}.jar" "${DISCORDSRV_URL}" \
 && echo "${DISCORDSRV_SHA256}  out/DiscordSRV-Build-${DISCORDSRV_VERSION}.jar" | sha256sum -c -

COPY plugin/src plugin/src
COPY docker/build-plugin.sh docker/build-plugin.sh
RUN sh docker/build-plugin.sh /build /build/out

# Small RCON client used by the healthcheck and backups (the runtime image has no compiler)
COPY docker/Rcon.java docker/Rcon.java
RUN javac --release 25 -d /build/rcon docker/Rcon.java

# ---------- 2) Runtime ----------
FROM eclipse-temurin:${JAVA_VERSION}-jre

# rsync: datapack sync. The server runs as an unprivileged user.
RUN apt-get update \
 && apt-get install -y --no-install-recommends rsync \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 1500 minecraft \
 && useradd --uid 1500 --gid 1500 --home-dir /data --no-create-home --shell /usr/sbin/nologin minecraft \
 && mkdir -p /data /opt/mc/plugins \
 && chown minecraft:minecraft /data

COPY --from=build /build/paper.jar /opt/mc/paper.jar
COPY --from=build /build/out/*.jar /opt/mc/plugins/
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
EXPOSE 25565/tcp

ENV MEMORY=4G \
    EULA=false

# Answers "up" once the server accepts RCON commands (i.e. finished starting)
HEALTHCHECK --interval=30s --timeout=15s --start-period=5m --retries=3 \
  CMD /opt/mc/rcon.sh list >/dev/null || exit 1

ENTRYPOINT ["/opt/mc/entrypoint.sh"]
