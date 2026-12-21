package multihardcore;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

// 誰もいない間も畑やかまどが進むよう、決まった場所のチャンクをしばらく読み込んだままにする。
// - ログアウトした人の、ログアウト地点の周り 3×3 チャンク（その人がログインしたら外す）
// - 初期スポーン地点の周り 5×5 チャンク（誰かがログアウトするたびに期限を延ばす）
// どちらも設定から KEEP_MILLIS たったら外す。記録は loaded-chunks.yml に置き、再起動しても期限まで続ける。
// 専用のチケットを使うので、管理者が /forceload で読み込ませた範囲には触らない。
final class KeepChunksLoaded {
    // 読み込んだままにする時間（実時間）。作物が育ち切るのに十分な長さ
    static final long KEEP_MILLIS = 2L * 60 * 60 * 1000;
    // ログアウト地点とスポーン地点の、中心から何チャンク先まで読み込むか
    private static final int LOGOUT_RADIUS = 1;
    private static final int SPAWN_RADIUS = 2;
    private static final String SPAWN_KEY = "spawn";
    // 期限切れを確かめる間隔（1分）
    private static final long CHECK_INTERVAL_TICKS = 20L * 60;
    // チケットの強さ。/forceload と同じ（そのチャンクで作物が育ち、動物やかまども動く）
    private static final int TICKET_RADIUS = 2;
    // 読み込み・動作に効き、無人でもディメンションを止めない。ワールドには保存しない（起動時に記録から付け直す）
    private static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, "multihardcore:keep_loaded",
            new TicketType(TicketType.NO_TIMEOUT,
                    TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE));

    private record Spot(ResourceKey<Level> dimension, int chunkX, int chunkZ, int radius, long until) {
    }

    private record LoadedChunk(ResourceKey<Level> dimension, long chunk) {
    }

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final String worldId;
    private final Path file;
    private final Map<String, Spot> spots = new HashMap<>();
    // いまチケットを付けているチャンク（重なりは1つにまとめる）
    private final Set<LoadedChunk> applied = new HashSet<>();

    // クラスを読み込んだ時点でチケットの種類を登録する（MOD の初期化中に呼ぶ）
    static void registerTicketType() {
        TICKET.hashCode();
    }

    KeepChunksLoaded(MultiHardcoreMod mod, MinecraftServer server, String worldId) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.worldId = worldId;
        this.file = mod.dataDir().resolve("loaded-chunks.yml");
    }

    void enable() {
        YamlFile data = YamlFile.load(file, logger);
        // 前のワールドの記録は捨てる
        if (worldId.equals(data.getString("world"))) {
            for (String key : data.keys("spots")) {
                String path = "spots." + key;
                try {
                    ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION,
                            Identifier.parse(data.getString(path + ".dimension")));
                    spots.put(key, new Spot(dimension, (int) data.getLong(path + ".x"), (int) data.getLong(path + ".z"),
                            (int) data.getLong(path + ".radius"), data.getLong(path + ".until")));
                } catch (RuntimeException e) {
                    logger.warn("Ignoring a broken entry {} in {}: {}", key, file, e.toString());
                }
            }
        }
        // 起動中にすでに入っている人はいないが、念のため
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            spots.remove(player.getUUID().toString());
        }
        update();
        mod.scheduler().repeat(this::update, CHECK_INTERVAL_TICKS, CHECK_INTERVAL_TICKS);
    }

    void onPlayerQuit(ServerPlayer player) {
        long until = System.currentTimeMillis() + KEEP_MILLIS;
        ChunkPos chunk = player.chunkPosition();
        spots.put(player.getUUID().toString(), new Spot(player.level().dimension(), chunk.x(), chunk.z(), LOGOUT_RADIUS, until));
        ServerLevel overworld = server.overworld();
        BlockPos spawn = overworld.getRespawnData().pos();
        spots.put(SPAWN_KEY, new Spot(overworld.dimension(), spawn.getX() >> 4, spawn.getZ() >> 4, SPAWN_RADIUS, until));
        update();
    }

    void onPlayerJoin(ServerPlayer player) {
        if (spots.remove(player.getUUID().toString()) != null) {
            update();
        }
    }

    // 期限切れを外し、記録どおりにチケットを付け外しして保存する
    private void update() {
        long now = System.currentTimeMillis();
        spots.values().removeIf(spot -> spot.until <= now);
        Set<LoadedChunk> wanted = new HashSet<>();
        for (Spot spot : spots.values()) {
            for (int dx = -spot.radius; dx <= spot.radius; dx++) {
                for (int dz = -spot.radius; dz <= spot.radius; dz++) {
                    wanted.add(new LoadedChunk(spot.dimension, ChunkPos.pack(spot.chunkX + dx, spot.chunkZ + dz)));
                }
            }
        }
        if (!wanted.equals(applied)) {
            for (LoadedChunk chunk : Set.copyOf(applied)) {
                if (!wanted.contains(chunk) && change(chunk, false)) {
                    applied.remove(chunk);
                }
            }
            for (LoadedChunk chunk : wanted) {
                if (!applied.contains(chunk) && change(chunk, true)) {
                    applied.add(chunk);
                }
            }
            logger.info("Keeping {} chunks loaded for {} places (logout spots and spawn)", applied.size(), spots.size());
        }
        save();
    }

    private boolean change(LoadedChunk chunk, boolean add) {
        ServerLevel level = server.getLevel(chunk.dimension);
        if (level == null) {
            return false;
        }
        ChunkPos pos = ChunkPos.unpack(chunk.chunk);
        if (add) {
            level.getChunkSource().addTicketWithRadius(TICKET, pos, TICKET_RADIUS);
        } else {
            level.getChunkSource().removeTicketWithRadius(TICKET, pos, TICKET_RADIUS);
        }
        return true;
    }

    private void save() {
        YamlFile data = YamlFile.empty(file, logger);
        data.set("world", worldId);
        for (Map.Entry<String, Spot> entry : spots.entrySet()) {
            Spot spot = entry.getValue();
            String path = "spots." + entry.getKey();
            data.set(path + ".dimension", spot.dimension.identifier().toString());
            data.set(path + ".x", spot.chunkX);
            data.set(path + ".z", spot.chunkZ);
            data.set(path + ".radius", spot.radius);
            data.set(path + ".until", spot.until);
        }
        data.save();
    }
}

