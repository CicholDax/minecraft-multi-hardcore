package multihardcore;

import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// マルチハードコアのサーバー MOD の入口。Fabric のイベントを各機能に配る。
// データは Paper 版と同じ plugins/MultiHardcoreDeathInfo/ に置くので、切り替えても記録・統計・エンダーチェストが残る。
public final class MultiHardcoreMod implements ModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MultiHardcore");
    // Paper 版のプラグインのデータフォルダ（サーバーのフォルダからの相対パス）
    private static final String DATA_DIR = "plugins/MultiHardcoreDeathInfo";
    private static MultiHardcoreMod instance;

    private final Scheduler scheduler = new Scheduler(LOGGER);
    private MinecraftServer server;
    private Path dataDir;
    private DeathInfo deathInfo;
    private EnderChestCarryOver enderChests;
    private PlayerStats stats;
    private KeepChunksLoaded keepChunks;
    private DeathReplay deathReplay;
    private DiscordNotifier discord = DiscordNotifier.NONE;

    @Override
    public void onInitialize() {
        instance = this;
        KeepChunksLoaded.registerTicketType();
        // Paper で作ったワールドを、ワールドを読む前にバニラの配置に合わせる
        PaperWorldMigration.run(Path.of("").toAbsolutePath(), LOGGER);
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) ->
                DeathInfo.registerCommands(dispatcher, this));
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop());
        ServerTickEvents.END_SERVER_TICK.register(server -> scheduler.tick());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onQuit(handler.getPlayer()));
        ServerMessageEvents.CHAT_MESSAGE.register((message, player, params) -> {
            if (discord instanceof DiscordBridge bridge) {
                bridge.onChat(player, message.signedContent());
            }
        });
        ServerMessageEvents.GAME_MESSAGE.register((server, message, overlay) -> {
            if (discord instanceof DiscordBridge bridge) {
                bridge.onGameMessage(message, overlay);
            }
        });
    }

    public static MultiHardcoreMod instance() {
        return instance;
    }

    private void start(MinecraftServer server) {
        this.server = server;
        this.dataDir = server.getServerDirectory().resolve(DATA_DIR);
        String worldId = WorldId.resolve(server.getWorldPath(LevelResource.ROOT), LOGGER);
        deathInfo = new DeathInfo(this, server, worldId);
        deathInfo.enable();
        enderChests = new EnderChestCarryOver(this, server, worldId);
        enderChests.enable();
        stats = new PlayerStats(this, server, worldId);
        stats.enable();
        deathReplay = new DeathReplay(this, server, worldId);
        deathReplay.enable();
        keepChunks = new KeepChunksLoaded(this, server, worldId);
        keepChunks.enable();
        discord = DiscordBridge.create(this, server, stats, deathInfo.nextWorldNumber());
        if (deathInfo.isNewWorld()) {
            discord.worldStarted(deathInfo.nextWorldNumber());
        }
        // 準備がすべて終わった印（テストもこの行を待つ）
        LOGGER.info("Multi Hardcore: world {} is ready", worldId);
    }

    private void stop() {
        if (deathInfo != null) {
            deathInfo.disable();
        }
        saveAllPlayerData();
        discord.disable();
        scheduler.shutdown();
    }

    // ワールドを消す直前やサーバー停止時に呼ぶ
    void saveAllPlayerData() {
        if (enderChests != null) {
            enderChests.saveAll();
        }
        if (stats != null) {
            stats.saveAll();
        }
    }

    private void onJoin(ServerPlayer player) {
        if (deathInfo == null) {
            return;
        }
        // 復元より先に他の処理が中身を触らないよう、エンダーチェストを最初に処理する
        enderChests.onPlayerJoin(player);
        deathInfo.onPlayerJoin(player);
        deathReplay.onPlayerJoin(player);
        keepChunks.onPlayerJoin(player);
    }

    private void onQuit(ServerPlayer player) {
        if (deathInfo == null) {
            return;
        }
        deathInfo.onPlayerQuit(player);
        enderChests.onPlayerQuit(player);
        stats.onPlayerQuit(player);
        keepChunks.onPlayerQuit(player);
    }

    // ServerPlayerMixin から、プレイヤーが死んだ瞬間に呼ばれる
    public void onPlayerDeath(ServerPlayer player, Component deathMessage) {
        if (deathInfo == null) {
            return;
        }
        deathInfo.onPlayerDeath(player, deathMessage);
        deathReplay.onPlayerDeath(player, deathMessage);
    }

    Logger logger() {
        return LOGGER;
    }

    Path dataDir() {
        return dataDir;
    }

    Scheduler scheduler() {
        return scheduler;
    }

    DeathInfo deathInfo() {
        return deathInfo;
    }

    DeathReplay deathReplay() {
        return deathReplay;
    }

    DiscordNotifier discord() {
        return discord;
    }
}
