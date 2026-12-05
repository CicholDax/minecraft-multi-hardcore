package multihardcore;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

// エンダーチェストの中身だけはワールドが作り直されても各プレイヤーに引き継ぐ。
// 中身はワールドの外 (enderchests.yml) に保存し、保存したときと違うワールドに入ったら戻す。
// 新しいワールドでは、初期スポーン地点の近くにエンダーチェストを1つ置く。
final class EnderChestCarryOver implements Listener {
    private static final long SAVE_INTERVAL_TICKS = 20L * 60;
    // 生成直後のワールドだけに置く。導入時に遊んでいる途中のワールドには置かない
    private static final long NEW_WORLD_MAX_TICKS = 20L * 60;
    private static final int MIN_OFFSET = 3;

    private final JavaPlugin plugin;
    private final String worldId;
    private final File file;
    private YamlConfiguration data;

    EnderChestCarryOver(JavaPlugin plugin, String worldId) {
        this.plugin = plugin;
        this.worldId = worldId;
        this.file = new File(plugin.getDataFolder(), "enderchests.yml");
    }

    void enable() {
        data = YamlConfiguration.loadConfiguration(file);
        placeChestInNewWorld();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::saveAll, SAVE_INTERVAL_TICKS, SAVE_INTERVAL_TICKS);
    }

    // ワールドを消す直前やサーバー停止時にも呼ぶ。クラッシュしても失うのは最後の1分ほどで済む
    void saveAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            store(player);
        }
        write();
    }

    // 復元より先に他のプラグインが中身を触らないよう、早めに処理する
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String path = path(player.getUniqueId());
        if (worldId.equals(data.getString(path + ".world"))) {
            return;
        }
        // このワールドに初めて入った
        String saved = data.getString(path + ".items");
        int restored = restore(player, saved);
        if (restored < 0) {
            // 手で戻せるよう、戻せなかった中身を残しておく
            data.set(path + ".unrestored-items", saved);
        }
        store(player);
        write();
        if (restored > 0) {
            player.sendMessage(Component.text("前のワールドのエンダーチェストの中身（" + restored + "スタック）を引き継ぎました。",
                    NamedTextColor.LIGHT_PURPLE));
        }
        String where = data.getString("chest." + worldId);
        if (where != null) {
            player.sendMessage(Component.text("エンダーチェストは" + where + "にあります。中身は次のワールドにも引き継がれます。",
                    NamedTextColor.GRAY));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        store(event.getPlayer());
        write();
    }

    private int restore(Player player, String itemsBase64) {
        if (itemsBase64 == null) {
            return 0;
        }
        ItemStack[] saved;
        try {
            saved = ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(itemsBase64));
        } catch (RuntimeException e) {
            plugin.getLogger().severe("Could not read the saved ender chest of " + player.getName() + ": " + e);
            return -1;
        }
        Inventory chest = player.getEnderChest();
        if (!isEmpty(chest.getContents())) {
            // 新しいワールドなら空のはず。中身を消してしまわないよう、上書きしない
            plugin.getLogger().warning("Ender chest of " + player.getName() + " is not empty; the saved contents were not restored");
            return -1;
        }
        ItemStack[] contents = Arrays.copyOf(saved, chest.getSize());
        chest.setContents(contents);
        plugin.getLogger().info("Restored the ender chest of " + player.getName());
        return (int) Arrays.stream(contents).filter(item -> item != null && !item.isEmpty()).count();
    }

    private void store(Player player) {
        ItemStack[] contents = Arrays.stream(player.getEnderChest().getContents())
                .map(item -> item == null ? ItemStack.empty() : item)
                .toArray(ItemStack[]::new);
        String path = path(player.getUniqueId());
        data.set(path + ".name", player.getName());
        data.set(path + ".world", worldId);
        data.set(path + ".items", Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(contents)));
    }

    private void write() {
        try {
            plugin.getDataFolder().mkdirs();
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save " + file + ": " + e);
        }
    }

    private void placeChestInNewWorld() {
        if (data.contains("chest." + worldId)) {
            return;
        }
        World world = Bukkit.getWorlds().get(0);
        if (world.getGameTime() > NEW_WORLD_MAX_TICKS) {
            return;
        }
        // スポーン保護の範囲内だとOP以外は開けないので、その外側に置く
        int offset = Math.max(MIN_OFFSET, Bukkit.getSpawnRadius() + 1);
        Location spawn = world.getSpawnLocation();
        int x = spawn.getBlockX() + offset;
        int z = spawn.getBlockZ();
        Block ground = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (ground.isLiquid() || !ground.getType().isSolid()) {
            ground.setType(Material.COBBLESTONE);
        }
        Block block = ground.getRelative(BlockFace.UP);
        block.setType(Material.ENDER_CHEST);
        if (block.getBlockData() instanceof Directional facing) {
            facing.setFacing(BlockFace.WEST);
            block.setBlockData(facing);
        }
        String where = "スポーン地点から東へ" + offset + "ブロックの所";
        data.set("chest." + worldId, where);
        write();
        plugin.getLogger().info("Placed an ender chest at " + block.getX() + " " + block.getY() + " " + block.getZ());
    }

    private static boolean isEmpty(ItemStack[] contents) {
        return Arrays.stream(contents).filter(Objects::nonNull).allMatch(ItemStack::isEmpty);
    }

    private static String path(UUID player) {
        return "players." + player;
    }
}
