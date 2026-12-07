package multihardcore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.stats.Stats;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;

// ランキング用にプレイヤーごとの統計を集める。
// バニラの統計はワールドと一緒に消えるので、今のワールドの値を定期的に stats.yml へ写しておき、
// 違うワールドで起動したら前のワールドの分を累計に足す（/nextworld でも reset-world.bat でも同じ）。
final class PlayerStats {
    private static final long SAVE_INTERVAL_TICKS = 20L * 60;
    private static final long TICKS_PER_SECOND = 20L;

    enum Category {
        PLAY_TIME("プレイ時間"),
        DIAMONDS("ダイヤ採掘数"),
        DEATHS("死亡回数"),
        WORLDS("参加ワールド数");

        final String label;

        Category(String label) {
            this.label = label;
        }

        String format(long value) {
            return switch (this) {
                case PLAY_TIME -> (value / 3600) + "時間" + (value % 3600 / 60) + "分";
                case DIAMONDS -> value + "個";
                case DEATHS -> value + "回";
                case WORLDS -> value + "世界";
            };
        }
    }

    record Entry(String name, long playSeconds, long diamonds, long deaths, long worlds) {
        long get(Category category) {
            return switch (category) {
                case PLAY_TIME -> playSeconds;
                case DIAMONDS -> diamonds;
                case DEATHS -> deaths;
                case WORLDS -> worlds;
            };
        }

        Entry plus(Entry other) {
            return new Entry(other.name, playSeconds + other.playSeconds, diamonds + other.diamonds,
                    deaths + other.deaths, worlds + other.worlds);
        }
    }

    record Row(String name, long value) {
    }

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final String worldId;
    private final Path file;
    private final Map<UUID, Entry> current = new HashMap<>();
    private final Map<UUID, Entry> totals = new HashMap<>();

    PlayerStats(MultiHardcoreMod mod, MinecraftServer server, String worldId) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.worldId = worldId;
        this.file = mod.dataDir().resolve("stats.yml");
    }

    void enable() {
        load();
        mod.scheduler().repeat(this::saveAll, SAVE_INTERVAL_TICKS, SAVE_INTERVAL_TICKS);
    }

    void onPlayerQuit(ServerPlayer player) {
        store(player);
        save();
    }

    // ワールドを消す直前やサーバー停止時にも呼ぶ
    void saveAll() {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            store(player);
        }
        save();
    }

    synchronized List<Row> ranking(Category category, boolean cumulative, int limit) {
        Map<UUID, Entry> source = cumulative ? cumulative() : current;
        List<Row> rows = new ArrayList<>();
        source.values().stream()
                .filter(entry -> entry.get(category) > 0)
                .sorted(Comparator.comparingLong((Entry entry) -> entry.get(category)).reversed()
                        .thenComparing(Entry::name))
                .limit(limit)
                .forEach(entry -> rows.add(new Row(entry.name(), entry.get(category))));
        return rows;
    }

    private Map<UUID, Entry> cumulative() {
        Map<UUID, Entry> sum = new HashMap<>(totals);
        current.forEach((id, entry) -> sum.merge(id, entry, Entry::plus));
        return sum;
    }

    private void store(ServerPlayer player) {
        ServerStatsCounter stats = player.getStats();
        long diamonds = stats.getValue(Stats.BLOCK_MINED.get(Blocks.DIAMOND_ORE))
                + stats.getValue(Stats.BLOCK_MINED.get(Blocks.DEEPSLATE_DIAMOND_ORE));
        Entry entry = new Entry(player.getPlainTextName(),
                stats.getValue(Stats.CUSTOM.get(Stats.PLAY_TIME)) / TICKS_PER_SECOND,
                diamonds,
                stats.getValue(Stats.CUSTOM.get(Stats.DEATHS)),
                1);
        synchronized (this) {
            current.put(player.getUUID(), entry);
        }
    }

    private synchronized void load() {
        YamlFile data = YamlFile.load(file, logger);
        read(data, "totals", totals);
        read(data, "current", current);
        if (!worldId.equals(data.getString("world", worldId))) {
            current.forEach((id, entry) -> totals.merge(id, entry, Entry::plus));
            current.clear();
        }
        save();
    }

    private synchronized void save() {
        YamlFile data = YamlFile.empty(file, logger);
        data.set("world", worldId);
        write(data, "current", current);
        write(data, "totals", totals);
        data.save();
    }

    private static void read(YamlFile data, String section, Map<UUID, Entry> into) {
        for (String id : data.keys(section)) {
            String p = section + "." + id;
            try {
                into.put(UUID.fromString(id), new Entry(data.getString(p + ".name", "?"), data.getLong(p + ".play-seconds"),
                        data.getLong(p + ".diamonds"), data.getLong(p + ".deaths"), data.getLong(p + ".worlds")));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private static void write(YamlFile data, String path, Map<UUID, Entry> entries) {
        entries.forEach((id, entry) -> {
            String p = path + "." + id;
            data.set(p + ".name", entry.name());
            data.set(p + ".play-seconds", entry.playSeconds());
            data.set(p + ".diamonds", entry.diamonds());
            data.set(p + ".deaths", entry.deaths());
            data.set(p + ".worlds", entry.worlds());
        });
    }
}
