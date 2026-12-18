package multihardcore;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelData;
import org.slf4j.Logger;

// 死亡リプレイ。ServerReplay がログイン中の全員を自動で記録しているので、
// 誰かが死んだら5秒待ってから、死んだ人と近くにいた人の記録を止めて保存し、recordings/deaths/<ワールドID>/ へ移す。
// 一覧は recordings/deaths/death-clips.json に追記する。古いものは7日で消し、全体を約5GBまでに抑える。
final class DeathReplay {
    private static final String SERVER_REPLAY_MOD_ID = "server-replay";
    // 死亡の瞬間のあとも少し映るように待つ
    private static final long STOP_DELAY_TICKS = 20L * 5;
    // この距離にいた人の記録も保存する
    private static final double NEARBY_BLOCKS = 64.0;
    private static final Duration KEEP = Duration.ofDays(7);
    private static final long MAX_TOTAL_BYTES = 5L * 1024 * 1024 * 1024;
    // 記録ファイルが書き終わるのを待つ最大時間
    private static final Duration SAVE_TIMEOUT = Duration.ofMinutes(2);
    // ServerReplay のファイル名（記録の開始時刻）
    private static final DateTimeFormatter RECORDING_NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd--HH-mm-ss");
    // リス地点からこの距離（水平）にいたら「リス地点の近くにいた」とみなす。動画の昇天カットはこの時刻の町を映す
    private static final double NEAR_RESPAWN_BLOCKS = 32.0;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final String worldId;
    private final Path recordings;
    private final Path players;
    private final Path deaths;
    private final Path clipsFile;
    private final boolean available;
    private final Map<UUID, Instant> joinTimes = new ConcurrentHashMap<>();
    // 最後にリス地点の近くにいた時刻
    private final Map<UUID, Instant> nearRespawnTimes = new ConcurrentHashMap<>();
    // 保存中の死亡の数（/nextworld はこれが 0 になるまで待つ）
    private final AtomicInteger busy = new AtomicInteger();
    private Method getRecorders;
    private Method stopRecorder;

    DeathReplay(MultiHardcoreMod mod, MinecraftServer server, String worldId) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.worldId = worldId;
        this.recordings = server.getServerDirectory().resolve("recordings");
        this.players = recordings.resolve("players");
        this.deaths = recordings.resolve("deaths");
        this.clipsFile = deaths.resolve("death-clips.json");
        this.available = FabricLoader.getInstance().isModLoaded(SERVER_REPLAY_MOD_ID);
    }

    void enable() {
        if (!available) {
            logger.info("ServerReplay is not installed: death replays are off");
            return;
        }
        try {
            // ServerReplay（中の Arcade ライブラリ）の API を名前で探す。見つからなければコマンドで止める
            Class<?> recorders = Class.forName("net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders");
            Class<?> recorder = Class.forName("net.casual.arcade.replay.recorder.ReplayRecorder");
            getRecorders = recorders.getMethod("get", ServerPlayer.class);
            stopRecorder = recorder.getMethod("stop", boolean.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            logger.warn("ServerReplay API not found, falling back to the replay command: {}", e.toString());
        }
        mod.scheduler().repeat(this::trackRespawnVisits, 20L, 20L);
        mod.scheduler().async(this::prune);
    }

    // 1 秒ごと: リス地点の近くにいる人の時刻を覚える
    private void trackRespawnVisits() {
        Instant now = Instant.now();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            LevelData.RespawnData spot = respawnSpot(player);
            if (spot == null || !player.level().dimension().equals(spot.dimension())) {
                continue;
            }
            double dx = player.getX() - (spot.pos().getX() + 0.5);
            double dz = player.getZ() - (spot.pos().getZ() + 0.5);
            if (dx * dx + dz * dz <= NEAR_RESPAWN_BLOCKS * NEAR_RESPAWN_BLOCKS) {
                nearRespawnTimes.put(player.getUUID(), now);
            }
        }
    }

    // ベッドやリスポーンアンカーで決めたリス地点。なければワールドの初期スポーン
    private LevelData.RespawnData respawnSpot(ServerPlayer player) {
        try {
            ServerPlayer.RespawnConfig config = player.getRespawnConfig();
            if (config != null && config.respawnData() != null) {
                return config.respawnData();
            }
            return server.overworld().getRespawnData();
        } catch (RuntimeException e) {
            return null;
        }
    }

    boolean isBusy() {
        return busy.get() > 0;
    }

    void onPlayerJoin(ServerPlayer player) {
        joinTimes.put(player.getUUID(), Instant.now());
    }

    void onPlayerDeath(ServerPlayer dead, Component deathMessage) {
        if (!available) {
            return;
        }
        Instant deathTime = Instant.now();
        String deadName = dead.getPlainTextName();
        String cause = deathMessage.getString();
        // 死んだ人を先頭に、近くにいた人を加える
        Map<UUID, String> targets = new LinkedHashMap<>();
        targets.put(dead.getUUID(), deadName);
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (other != dead && other.level() == dead.level()
                    && other.distanceToSqr(dead) <= NEARBY_BLOCKS * NEARBY_BLOCKS) {
                targets.put(other.getUUID(), other.getPlainTextName());
            }
        }
        busy.incrementAndGet();
        logger.info("{} died; saving replays of {} in {} seconds", deadName, targets.values(), STOP_DELAY_TICKS / 20);
        int worldNumber = mod.deathInfo() != null ? mod.deathInfo().nextWorldNumber() - 1 : 0;
        LevelData.RespawnData respawn = respawnSpot(dead);
        Instant nearRespawn = nearRespawnTimes.get(dead.getUUID());
        Death death = new Death(deadName, dead.getUUID(), cause, deathTime, worldNumber, respawn, nearRespawn);
        mod.scheduler().later(() -> stopAndCollect(death, targets), STOP_DELAY_TICKS);
    }

    private record Death(String player, UUID uuid, String cause, Instant time, int worldNumber,
                         LevelData.RespawnData respawn, Instant nearRespawn) {
    }

    // サーバースレッド: 記録を止める。ファイルを探して移すのは別スレッド
    private void stopAndCollect(Death death, Map<UUID, String> targets) {
        Map<String, CompletableFuture<?>> stopping = new LinkedHashMap<>();
        Map<String, Instant> started = new HashMap<>();
        targets.forEach((uuid, name) -> {
            started.put(name, joinTimes.get(uuid));
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            // ログアウト済みなら、ServerReplay がその時点で保存している
            stopping.put(name, player == null ? CompletableFuture.completedFuture(null) : stop(player));
        });
        mod.scheduler().async(() -> {
            try {
                collect(death, stopping, started);
            } finally {
                busy.decrementAndGet();
            }
        });
    }

    private CompletableFuture<?> stop(ServerPlayer player) {
        if (getRecorders != null && stopRecorder != null) {
            try {
                List<CompletableFuture<?>> futures = new ArrayList<>();
                for (Object recorder : (Collection<?>) getRecorders.invoke(null, player)) {
                    futures.add((CompletableFuture<?>) stopRecorder.invoke(recorder, true));
                }
                return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                logger.warn("Could not stop the recording of {} through the API: {}", player.getPlainTextName(), e.toString());
            }
        }
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                "replay stop players " + player.getPlainTextName() + " true");
        return CompletableFuture.completedFuture(null);
    }

    // 別スレッド: 保存された記録ファイルを見つけて deaths へ移し、一覧に追記する
    private void collect(Death death, Map<String, CompletableFuture<?>> stopping, Map<String, Instant> started) {
        List<JsonObject> entries = new ArrayList<>();
        for (Map.Entry<String, CompletableFuture<?>> target : stopping.entrySet()) {
            String name = target.getKey();
            try {
                target.getValue().get(SAVE_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (Exception e) {
                logger.warn("Saving the recording of {} did not finish cleanly: {}", name, e.toString());
            }
            Optional<Path> saved = waitForRecording(name, death.time());
            if (saved.isEmpty()) {
                logger.warn("No saved recording of {} was found for the death of {}", name, death.player());
                continue;
            }
            try {
                entries.add(move(death, name, saved.get(), started.get(name)));
            } catch (IOException e) {
                logger.error("Could not move the recording {}: {}", saved.get(), e.toString());
            }
        }
        if (entries.isEmpty()) {
            return;
        }
        appendClips(entries);
        prune();
        logger.info("Saved {} death replay(s) for {}", entries.size(), death.player());
        mod.discord().deathReplaySaved(death.player(), death.cause(), entries.size());
    }

    // recordings/players/<名前>/ に、死亡より後に書き終わった zip が現れるまで待つ
    private Optional<Path> waitForRecording(String name, Instant deathTime) {
        Path dir = players.resolve(name);
        long deadline = System.nanoTime() + SAVE_TIMEOUT.toNanos();
        long lastSize = -1;
        Path last = null;
        while (System.nanoTime() < deadline) {
            Optional<Path> newest = newestZip(dir, deathTime);
            if (newest.isPresent()) {
                try {
                    long size = Files.size(newest.get());
                    // 2回続けて同じ大きさなら書き終わったとみなす
                    if (newest.get().equals(last) && size == lastSize && size > 0) {
                        return newest;
                    }
                    last = newest.get();
                    lastSize = size;
                } catch (IOException ignored) {
                }
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static Optional<Path> newestZip(Path dir, Instant after) {
        if (!Files.isDirectory(dir)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".zip"))
                    .filter(file -> modified(file).isAfter(after.minusSeconds(1)))
                    .max(Comparator.comparing(DeathReplay::modified));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Instant modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }

    private JsonObject move(Death death, String recordedPlayer, Path source, Instant joined) throws IOException {
        Path dir = deaths.resolve(worldId);
        Files.createDirectories(dir);
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(death.time().atZone(ZoneId.systemDefault()));
        String fileName = death.player() + "-" + stamp + (recordedPlayer.equals(death.player()) ? "" : "-by-" + recordedPlayer) + ".zip";
        Path target = dir.resolve(fileName);
        Instant start = recordingStart(source).orElse(joined);
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        JsonObject entry = new JsonObject();
        entry.addProperty("player", death.player());
        entry.addProperty("uuid", death.uuid().toString());
        entry.addProperty("cause", death.cause());
        entry.addProperty("deathTime", death.time().atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
        entry.addProperty("recordedPlayer", recordedPlayer);
        entry.addProperty("world", worldId);
        entry.addProperty("worldNumber", death.worldNumber());
        // recordings からの相対パス
        entry.addProperty("file", recordings.relativize(target).toString().replace('\\', '/'));
        if (start != null) {
            entry.addProperty("recordingStart", start.atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
            entry.addProperty("secondsFromStartToDeath", Math.max(0, Duration.between(start, death.time()).toSeconds()));
        }
        // 死んだ本人の録画には、リス地点と、この録画の中でリス地点の近くにいた最後の時刻を書く（動画の昇天カット用）
        if (recordedPlayer.equals(death.player()) && death.respawn() != null) {
            JsonObject respawn = new JsonObject();
            respawn.addProperty("dimension", death.respawn().dimension().identifier().toString());
            respawn.addProperty("x", death.respawn().pos().getX());
            respawn.addProperty("y", death.respawn().pos().getY());
            respawn.addProperty("z", death.respawn().pos().getZ());
            entry.add("respawn", respawn);
            if (start != null && death.nearRespawn() != null && !death.nearRespawn().isBefore(start)) {
                entry.addProperty("secondsFromStartToRespawnVisit", Duration.between(start, death.nearRespawn()).toSeconds());
            }
        }
        entry.addProperty("bytes", Files.size(target));
        return entry;
    }

    // ServerReplay はファイル名を記録の開始時刻にしている（例: 2026-12-07--19-32-24.zip）
    private static Optional<Instant> recordingStart(Path file) {
        String name = file.getFileName().toString().replaceFirst("\\.zip$", "");
        try {
            return Optional.of(LocalDateTime.parse(name, RECORDING_NAME).atZone(ZoneId.systemDefault()).toInstant());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private synchronized void appendClips(List<JsonObject> entries) {
        JsonArray clips = readClips();
        entries.forEach(clips::add);
        writeClips(clips);
    }

    private JsonArray readClips() {
        if (!Files.exists(clipsFile)) {
            return new JsonArray();
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(clipsFile, StandardCharsets.UTF_8));
            return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read {}: {}", clipsFile, e.toString());
            return new JsonArray();
        }
    }

    private void writeClips(JsonArray clips) {
        try {
            Files.createDirectories(clipsFile.getParent());
            Path tmp = clipsFile.resolveSibling(clipsFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(clips) + "\n", StandardCharsets.UTF_8);
            Files.move(tmp, clipsFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.error("Could not save {}: {}", clipsFile, e.toString());
        }
    }

    // 7日より古いものを消し、合計が5GBを超えたら古い順に消す。消したものは一覧からも外す
    synchronized void prune() {
        if (!Files.isDirectory(deaths)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(deaths)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".zip"))
                    .sorted(Comparator.comparing(DeathReplay::modified))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        } catch (IOException e) {
            logger.warn("Could not list {}: {}", deaths, e.toString());
            return;
        }
        Instant cutoff = Instant.now().minus(KEEP);
        long total = 0;
        for (Path file : files) {
            total += size(file);
        }
        for (Path file : List.copyOf(files)) {
            if (modified(file).isBefore(cutoff) || total > MAX_TOTAL_BYTES) {
                long size = size(file);
                try {
                    Files.deleteIfExists(file);
                    total -= size;
                    files.remove(file);
                    logger.info("Deleted old death replay {}", deaths.relativize(file));
                } catch (IOException e) {
                    logger.warn("Could not delete {}: {}", file, e.toString());
                }
            }
        }
        // 空になったワールドのフォルダを消す
        try (Stream<Path> dirs = Files.list(deaths)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                try (Stream<Path> inside = Files.list(dir)) {
                    if (inside.findAny().isEmpty()) {
                        Files.delete(dir);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        JsonArray clips = readClips();
        JsonArray kept = new JsonArray();
        for (JsonElement clip : clips) {
            if (clip.isJsonObject() && clip.getAsJsonObject().has("file")
                    && Files.exists(recordings.resolve(clip.getAsJsonObject().get("file").getAsString()))) {
                kept.add(clip);
            }
        }
        if (kept.size() != clips.size()) {
            writeClips(kept);
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

}
