package multihardcore;

import com.mojang.serialization.Dynamic;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;

// エンダーチェストの中身だけはワールドが作り直されても各プレイヤーに引き継ぐ。
// 中身はワールドの外 (enderchests.yml) に保存し、保存したときと違うワールドに入ったら戻す。
// 新しいワールドでは、初期スポーン地点の近くにエンダーチェストを1つ置く。
// 中身の形式は Paper の ItemStack.serializeItemsAsBytes と同じなので、Paper 版のデータをそのまま読める。
final class EnderChestCarryOver {
    private static final long SAVE_INTERVAL_TICKS = 20L * 60;
    // 生成直後のワールドだけに置く。導入時に遊んでいる途中のワールドには置かない
    private static final long NEW_WORLD_MAX_TICKS = 20L * 60;
    private static final int MIN_OFFSET = 3;
    // Paper の形式の版番号
    private static final int FORMAT_VERSION = 1;

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final String worldId;
    private final Path file;
    private YamlFile data;

    EnderChestCarryOver(MultiHardcoreMod mod, MinecraftServer server, String worldId) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.worldId = worldId;
        this.file = mod.dataDir().resolve("enderchests.yml");
    }

    void enable() {
        data = YamlFile.load(file, logger);
        placeChestInNewWorld();
        mod.scheduler().repeat(this::saveAll, SAVE_INTERVAL_TICKS, SAVE_INTERVAL_TICKS);
    }

    // ワールドを消す直前やサーバー停止時にも呼ぶ。クラッシュしても失うのは最後の1分ほどで済む
    void saveAll() {
        if (data == null) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            store(player);
        }
        data.save();
    }

    void onPlayerJoin(ServerPlayer player) {
        String path = path(player.getUUID());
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
        data.save();
        player.sendSystemMessage(Texts.text("新しい世界のはじまりには、スポーン地点の近くにエンダーチェストがひとつ置かれています。中身は前の世界から引き継がれます。",
                ChatFormatting.LIGHT_PURPLE));
    }

    void onPlayerQuit(ServerPlayer player) {
        store(player);
        data.save();
    }

    private int restore(ServerPlayer player, String itemsBase64) {
        if (itemsBase64 == null) {
            return 0;
        }
        List<ItemStack> saved;
        try {
            saved = deserialize(Base64.getDecoder().decode(itemsBase64));
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read the saved ender chest of {}: {}", player.getPlainTextName(), e.toString());
            return -1;
        }
        PlayerEnderChestContainer chest = player.getEnderChestInventory();
        if (!chest.isEmpty()) {
            // 新しいワールドなら空のはず。中身を消してしまわないよう、上書きしない
            logger.warn("Ender chest of {} is not empty; the saved contents were not restored", player.getPlainTextName());
            return -1;
        }
        int count = 0;
        for (int slot = 0; slot < Math.min(saved.size(), chest.getContainerSize()); slot++) {
            ItemStack item = saved.get(slot);
            chest.setItem(slot, item);
            if (!item.isEmpty()) {
                count++;
            }
        }
        logger.info("Restored the ender chest of {}", player.getPlainTextName());
        return count;
    }

    private void store(ServerPlayer player) {
        PlayerEnderChestContainer chest = player.getEnderChestInventory();
        List<ItemStack> contents = new ArrayList<>();
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            contents.add(chest.getItem(slot));
        }
        String path = path(player.getUUID());
        data.set(path + ".name", player.getPlainTextName());
        data.set(path + ".world", worldId);
        try {
            data.set(path + ".items", Base64.getEncoder().encodeToString(serialize(contents)));
        } catch (IOException | RuntimeException e) {
            logger.error("Could not save the ender chest of {}: {}", player.getPlainTextName(), e.toString());
        }
    }

    // [版番号 1byte][個数 int]、続いて各スロットごとに [長さ int][gzip された NBT]。空のスロットは長さ 0
    private byte[] serialize(List<ItemStack> items) throws IOException {
        RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        int dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(FORMAT_VERSION);
            out.writeInt(items.size());
            for (ItemStack item : items) {
                if (item.isEmpty()) {
                    out.writeInt(0);
                    continue;
                }
                CompoundTag tag = (CompoundTag) ItemStack.CODEC.encodeStart(ops, item).getOrThrow();
                tag.putInt("DataVersion", dataVersion);
                ByteArrayOutputStream one = new ByteArrayOutputStream();
                NbtIo.writeCompressed(tag, one);
                out.writeInt(one.size());
                out.write(one.toByteArray());
            }
        }
        return bytes.toByteArray();
    }

    private List<ItemStack> deserialize(byte[] bytes) throws IOException {
        RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        List<ItemStack> items = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int version = in.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IOException("unknown format version " + version);
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int length = in.readInt();
                if (length == 0) {
                    items.add(ItemStack.EMPTY);
                    continue;
                }
                byte[] one = in.readNBytes(length);
                CompoundTag tag = NbtIo.readCompressed(new ByteArrayInputStream(one), NbtAccounter.unlimitedHeap());
                int saved = tag.getIntOr("DataVersion", current);
                tag.remove("DataVersion");
                Tag fixed = tag;
                if (saved < current) {
                    // 古い版で保存されたアイテムは今の版の形式に直す
                    fixed = DataFixers.getDataFixer()
                            .update(References.ITEM_STACK, new Dynamic<>(NbtOps.INSTANCE, (Tag) tag), saved, current)
                            .getValue();
                }
                items.add(ItemStack.CODEC.parse(ops, fixed).getOrThrow());
            }
        }
        return items;
    }

    private void placeChestInNewWorld() {
        if (data.contains("chest." + worldId)) {
            return;
        }
        ServerLevel world = server.overworld();
        if (world.getGameTime() > NEW_WORLD_MAX_TICKS) {
            return;
        }
        // スポーン保護の範囲内だとOP以外は開けないので、その外側に置く
        int radius = server instanceof DedicatedServer dedicated ? dedicated.spawnProtectionRadius() : 16;
        int offset = Math.max(MIN_OFFSET, radius + 1);
        BlockPos spawn = world.getRespawnData().pos();
        int x = spawn.getX() + offset;
        int z = spawn.getZ();
        // 読み込まれていないチャンクの高さは分からないので、先に読み込む（生成もされる）
        world.getChunk(x >> 4, z >> 4);
        // getHeight は一番上のブロックの1つ上を返す
        int top = world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        BlockPos ground = new BlockPos(x, top - 1, z);
        BlockState groundState = world.getBlockState(ground);
        if (!groundState.getFluidState().isEmpty() || !groundState.isSolid()) {
            world.setBlockAndUpdate(ground, Blocks.COBBLESTONE.defaultBlockState());
        }
        BlockPos block = ground.above();
        world.setBlockAndUpdate(block, Blocks.ENDER_CHEST.defaultBlockState().setValue(EnderChestBlock.FACING, Direction.WEST));
        String where = block.getX() + " " + block.getY() + " " + block.getZ();
        data.set("chest." + worldId, where);
        data.save();
        logger.info("Placed an ender chest at {}", where);
    }

    private static String path(UUID player) {
        return "players." + player;
    }
}
