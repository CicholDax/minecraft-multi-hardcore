package multihardcore;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

// ランキング用にプレイヤーごとの統計を集める。
// バニラの統計はワールドと一緒に消えるので、今のワールドの値を定期的に stats.yml へ写しておき、
// 違うワールドで起動したら前のワールドの分を累計に足す（/nextworld でも reset-world.bat でも同じ）。
final class PlayerStats implements Listener {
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

    private final JavaPlugin plugin;
    private final String worldId;
    private final File file;
    private final Map<UUID, Entry> current = new HashMap<>();
    private final Map<UUID, Entry> totals = new HashMap<>();

    PlayerStats(JavaPlugin plugin, String worldId) {
        this.plugin = plugin;
        this.worldId = worldId;
        this.file = new File(plugin.getDataFolder(), "stats.yml");
    }

    void enable() {
        load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::saveAll, SAVE_INTERVAL_TICKS, SAVE_INTERVAL_TICKS);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        store(event.getPlayer());
        save();
    }

    // ワールドを消す直前やサーバー停止時にも呼ぶ
    void saveAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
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

    private void store(Player player) {
        long diamonds = player.getStatistic(Statistic.MINE_BLOCK, Material.DIAMOND_ORE)
                + player.getStatistic(Statistic.MINE_BLOCK, Material.DEEPSLATE_DIAMOND_ORE);
        Entry entry = new Entry(player.getName(),
                player.getStatistic(Statistic.PLAY_ONE_MINUTE) / TICKS_PER_SECOND,
                diamonds,
                player.getStatistic(Statistic.DEATHS),
                1);
        synchronized (this) {
            current.put(player.getUniqueId(), entry);
        }
    }

    private synchronized void load() {
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        read(data.getConfigurationSection("totals"), totals);
        read(data.getConfigurationSection("current"), current);
        if (!worldId.equals(data.getString("world", worldId))) {
            current.forEach((id, entry) -> totals.merge(id, entry, Entry::plus));
            current.clear();
        }
        save();
    }

    private synchronized void save() {
        YamlConfiguration data = new YamlConfiguration();
        data.set("world", worldId);
        write(data, "current", current);
        write(data, "totals", totals);
        try {
            plugin.getDataFolder().mkdirs();
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save " + file + ": " + e);
        }
    }

    private static void read(ConfigurationSection section, Map<UUID, Entry> into) {
        if (section == null) {
            return;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(id);
            into.put(UUID.fromString(id), new Entry(s.getString("name"), s.getLong("play-seconds"),
                    s.getLong("diamonds"), s.getLong("deaths"), s.getLong("worlds")));
        }
    }

    private static void write(YamlConfiguration data, String path, Map<UUID, Entry> entries) {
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
