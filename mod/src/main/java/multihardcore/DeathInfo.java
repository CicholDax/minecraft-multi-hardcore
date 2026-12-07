package multihardcore;

import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.ConfirmationDialog;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ReadOnlyScoreInfo;
import net.minecraft.world.scores.ScoreHolder;
import org.slf4j.Logger;

// 最初の死亡メッセージを全員に表示し、次のワールドへ進むボタンを出す。
// ワールドが作り直されたら、前のワールドで遊んでいた人に次のログイン時に知らせる。
// 全員スペクテイター化はデータパック側、ワールドの削除と再起動は start.bat / entrypoint.sh 側が担当する。
final class DeathInfo {
    private static final long UPDATE_INTERVAL_TICKS = 20L;
    // GAME OVER の表示とかぶらないよう、ダイアログを少し遅らせる
    private static final long DIALOG_DELAY_MILLIS = 8000L;
    private static final int DIALOG_MIN_TICKS_ONLINE = 60;
    static final String RESET_MARKER = "next-world.requested";
    private static final long SAVE_INTERVAL_SECONDS = 60L;
    static final long TICKS_PER_DAY = 24000L;
    private static final int DIALOG_RECORD_LIMIT = 5;
    private static final int COMMAND_RECORD_LIMIT = 10;
    private static final int RECORD_LINE_WIDTH = 300;
    private static final int MESSAGE_WIDTH = 200;
    private static final int BUTTON_WIDTH = 150;
    // シャットダウン前に死亡リプレイの保存を待つ最大時間
    private static final long MAX_WAIT_FOR_REPLAYS_TICKS = 20L * 60;

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final Path stateFile;
    private final Path historyFile;
    private final String worldId;
    private final Set<UUID> dialogShown = new HashSet<>();
    // ワールドを消しても残るよう、状態はワールドの外に保存する
    private final Set<UUID> worldPlayers = new HashSet<>();
    private final Map<UUID, String> pendingNotices = new HashMap<>();
    // 誰かがログインしていた秒数。ゲーム内日数と違い、無人で動かしていた時間を含まない
    private long activeSeconds;
    private String messageJson;
    private Component message;
    private long endedAtMillis;
    private boolean resetting;
    // 前回と違うワールドで起動した（Discord に開始を知らせる）
    private boolean newWorld;

    DeathInfo(MultiHardcoreMod mod, MinecraftServer server, String worldId) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.worldId = worldId;
        this.stateFile = mod.dataDir().resolve("state.yml");
        this.historyFile = mod.dataDir().resolve("history.yml");
    }

    void enable() {
        loadState();
        mod.scheduler().repeat(this::update, 1, UPDATE_INTERVAL_TICKS);
    }

    boolean isNewWorld() {
        return newWorld;
    }

    int nextWorldNumber() {
        return loadRecords().size() + 1;
    }

    void disable() {
        saveState();
    }

    static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher, MultiHardcoreMod mod) {
        dispatcher.register(Commands.literal("records").executes(context -> {
            DeathInfo info = mod.deathInfo();
            if (info != null) {
                info.showRecords(context.getSource());
            }
            return 1;
        }));
        dispatcher.register(Commands.literal("nextworld").executes(context -> {
            DeathInfo info = mod.deathInfo();
            if (info != null) {
                info.onNextWorldCommand(context.getSource());
            }
            return 1;
        }));
    }

    void onPlayerJoin(ServerPlayer player) {
        if (worldPlayers.add(player.getUUID())) {
            saveState();
        }
    }

    void onPlayerQuit(ServerPlayer player) {
        dialogShown.remove(player.getUUID());
    }

    // ServerPlayer.die の先頭から呼ばれる。deathMessage はバニラが表示するものと同じ
    void onPlayerDeath(ServerPlayer player, Component deathMessage) {
        if (message != null) {
            return;
        }
        message = Component.empty().withStyle(ChatFormatting.RED).append(deathMessage);
        messageJson = Texts.toJson(message, server.registryAccess());
        endedAtMillis = System.currentTimeMillis();
        recordEnd();
        saveState();
        notifyEnd(deathMessage);
    }

    private void onNextWorldCommand(CommandSourceStack source) {
        if (message == null) {
            source.sendSystemMessage(Texts.text("このワールドはまだ続いています。", ChatFormatting.GRAY));
            return;
        }
        startNextWorld(source);
    }

    private void update() {
        if (resetting) {
            return;
        }
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (player.tickCount >= DIALOG_MIN_TICKS_ONLINE) {
                showPendingNotice(player);
            }
        }
        adoptEndFromDatapack();
        if (message == null) {
            countActiveTime();
            return;
        }
        Component actionBar = message.copy().append(Texts.text(" / 次の世界へ: /nextworld", ChatFormatting.GRAY));
        boolean dialogReady = System.currentTimeMillis() - endedAtMillis >= DIALOG_DELAY_MILLIS;
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            player.connection.send(new ClientboundSetActionBarTextPacket(actionBar));
            if (dialogReady && !player.isDeadOrDying() && player.tickCount >= DIALOG_MIN_TICKS_ONLINE
                    && dialogShown.add(player.getUUID())) {
                showDialog(player, createNextWorldDialog());
            }
        }
    }

    // MOD 導入前の死亡などで死因が記録されていなくても、データパックが終了させていれば終了扱いにする
    private void adoptEndFromDatapack() {
        if (message != null) {
            return;
        }
        Objective state = server.getScoreboard().getObjective("hc.state");
        if (state == null) {
            return;
        }
        ReadOnlyScoreInfo over = server.getScoreboard().getPlayerScoreInfo(ScoreHolder.forNameOnly("#over"), state);
        if (over == null || over.value() != 1) {
            return;
        }
        message = Texts.text("死因は記録されていません", ChatFormatting.RED);
        messageJson = Texts.toJson(message, server.registryAccess());
        recordEnd();
        saveState();
        notifyEnd(message);
    }

    private void countActiveTime() {
        if (server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        activeSeconds++;
        if (activeSeconds % SAVE_INTERVAL_SECONDS == 0) {
            saveState();
        }
    }

    long worldDays() {
        return server.overworld().getOverworldClockTime() / TICKS_PER_DAY;
    }

    private void recordEnd() {
        YamlFile history = YamlFile.load(historyFile, logger);
        int number = loadRecords().size() + 1;
        String path = "records." + number;
        history.set(path + ".message", messageJson);
        history.set(path + ".days", worldDays());
        history.set(path + ".seconds", activeSeconds);
        history.set(path + ".date", LocalDate.now().toString());
        history.save();
    }

    List<WorldRecord> loadRecords() {
        List<WorldRecord> records = new ArrayList<>();
        YamlFile history = YamlFile.load(historyFile, logger);
        for (String number : history.keys("records")) {
            String path = "records." + number;
            try {
                records.add(new WorldRecord(Integer.parseInt(number), history.getString(path + ".message"),
                        history.getLong(path + ".days"), history.getLong(path + ".seconds"),
                        history.getString(path + ".date", "")));
            } catch (NumberFormatException e) {
                logger.warn("Skipping a record with a bad number in {}: {}", historyFile, number);
            }
        }
        return records;
    }

    private List<WorldRecord> loadRanking() {
        List<WorldRecord> records = loadRecords();
        records.sort(Comparator.comparingLong(WorldRecord::seconds).reversed()
                .thenComparing(Comparator.comparingInt(WorldRecord::number).reversed()));
        return records;
    }

    private void showRecords(CommandSourceStack source) {
        List<WorldRecord> ranking = loadRanking();
        if (ranking.isEmpty()) {
            source.sendSystemMessage(Texts.text("まだ記録はありません。", ChatFormatting.GRAY));
            return;
        }
        source.sendSystemMessage(Texts.text("歴代記録（プレイ時間順）", ChatFormatting.GOLD));
        ranking.stream().limit(COMMAND_RECORD_LIMIT).forEach(record -> source.sendSystemMessage(toComponent(record)));
    }

    private List<DialogBody> createRecordBody() {
        List<DialogBody> body = new ArrayList<>();
        List<WorldRecord> ranking = loadRanking();
        if (ranking.isEmpty()) {
            return body;
        }
        int latest = ranking.stream().mapToInt(WorldRecord::number).max().getAsInt();
        WorldRecord current = ranking.stream().filter(record -> record.number() == latest).findFirst().orElseThrow();
        if (ranking.size() > 1 && ranking.get(0).number() == latest) {
            body.add(plain(Texts.text("新記録！", ChatFormatting.GOLD), MESSAGE_WIDTH));
        }
        body.add(plain(Component.literal("今回: ").append(toComponent(current)), RECORD_LINE_WIDTH));
        body.add(plain(Texts.text("歴代記録（プレイ時間順）", ChatFormatting.GOLD), MESSAGE_WIDTH));
        ranking.stream().limit(DIALOG_RECORD_LIMIT).forEach(record -> body.add(plain(toComponent(record), RECORD_LINE_WIDTH)));
        return body;
    }

    private void showPendingNotice(ServerPlayer player) {
        String noticeJson = pendingNotices.remove(player.getUUID());
        if (noticeJson == null) {
            return;
        }
        saveState();
        Component notice = Texts.fromJsonOrRaw(noticeJson, server.registryAccess());
        Component title = Texts.text("前のワールドは終了しました", ChatFormatting.RED);
        player.sendSystemMessage(Component.empty().append(title).append(Component.literal(": ")).append(notice));
        CommonDialogData common = common(title, List.of(
                plain(notice, MESSAGE_WIDTH),
                plain(Component.literal("ここは新しいワールドです。歴代記録は /records で見られます。"), MESSAGE_WIDTH)));
        ActionButton ok = new ActionButton(new CommonButtonData(Component.translatable("gui.ok"), BUTTON_WIDTH), Optional.empty());
        showDialog(player, new NoticeDialog(common, ok));
    }

    private Dialog createNextWorldDialog() {
        ActionButton next = new ActionButton(
                new CommonButtonData(Texts.text("次の世界へ", ChatFormatting.GREEN),
                        Optional.of(Component.literal("全員が切断され、新しいワールドで再起動します")), BUTTON_WIDTH),
                Optional.of(new StaticAction(new ClickEvent.RunCommand("/nextworld"))));
        ActionButton watch = new ActionButton(new CommonButtonData(Component.literal("このまま観戦する"), BUTTON_WIDTH), Optional.empty());
        List<DialogBody> body = new ArrayList<>();
        body.add(plain(message, MESSAGE_WIDTH));
        body.addAll(createRecordBody());
        body.add(plain(Component.literal(
                "「次の世界へ」を押すと、このワールドを削除して再起動します。全員が切断されるので、30秒ほど待って繋ぎ直してください。"),
                MESSAGE_WIDTH));
        return new ConfirmationDialog(common(Texts.text("このワールドは終了しました", ChatFormatting.RED), body), next, watch);
    }

    private static CommonDialogData common(Component title, List<DialogBody> body) {
        return new CommonDialogData(title, Optional.empty(), true, true, DialogAction.CLOSE, body, List.of());
    }

    private static PlainMessage plain(Component text, int width) {
        return new PlainMessage(text, width);
    }

    private static void showDialog(ServerPlayer player, Dialog dialog) {
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }

    private void startNextWorld(CommandSourceStack requester) {
        if (resetting) {
            return;
        }
        try {
            Path marker = server.getServerDirectory().resolve(RESET_MARKER);
            if (!Files.exists(marker)) {
                Files.createFile(marker);
            }
        } catch (IOException e) {
            logger.error("Could not write {}: {}", RESET_MARKER, e.toString());
            requester.sendSystemMessage(Texts.text("次のワールドの準備に失敗しました。", ChatFormatting.RED));
            return;
        }
        resetting = true;
        logger.info("{} requested the next world", requester.getTextName());
        mod.saveAllPlayerData();
        Component kickMessage = Component.literal("新しいワールドを準備しています。30秒ほど待って繋ぎ直してください。");
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            // この場にいる人は切断メッセージで分かるので、次回の通知は出さない
            worldPlayers.remove(player.getUUID());
            player.connection.disconnect(kickMessage);
        }
        saveState();
        // 死亡リプレイを保存している途中なら、終わるまで（最大1分）待ってから止める
        waitForReplaysThenHalt(0);
    }

    private void waitForReplaysThenHalt(long waited) {
        if (mod.deathReplay().isBusy() && waited < MAX_WAIT_FOR_REPLAYS_TICKS) {
            mod.scheduler().later(() -> waitForReplaysThenHalt(waited + 20), 20);
            return;
        }
        server.halt(false);
    }

    private void loadState() {
        if (!Files.exists(stateFile)) {
            // 導入前からこのワールドで遊んでいる人も通知の対象にする
            Path playerData = server.getWorldPath(LevelResource.PLAYER_DATA_DIR);
            try (Stream<Path> files = Files.exists(playerData) ? Files.list(playerData) : Stream.empty()) {
                files.map(file -> file.getFileName().toString())
                        .filter(name -> name.endsWith(".dat"))
                        .forEach(name -> {
                            try {
                                worldPlayers.add(UUID.fromString(name.substring(0, name.length() - 4)));
                            } catch (IllegalArgumentException ignored) {
                            }
                        });
            } catch (IOException e) {
                logger.warn("Could not list {}: {}", playerData, e.toString());
            }
            saveState();
            return;
        }
        YamlFile state = YamlFile.load(stateFile, logger);
        for (String id : state.keys("pending-notices")) {
            try {
                pendingNotices.put(UUID.fromString(id), state.getString("pending-notices." + id));
            } catch (IllegalArgumentException ignored) {
            }
        }
        Set<UUID> savedPlayers = new HashSet<>();
        for (String id : state.getStringList("world-players")) {
            try {
                savedPlayers.add(UUID.fromString(id));
            } catch (IllegalArgumentException ignored) {
            }
        }
        String savedMessage = state.getString("end-message");
        if (worldId.equals(state.getString("world"))) {
            worldPlayers.addAll(savedPlayers);
            activeSeconds = state.getLong("active-seconds");
            messageJson = savedMessage;
            if (messageJson != null) {
                message = Texts.fromJsonOrRaw(messageJson, server.registryAccess());
            }
            return;
        }
        // ワールドが作り直された: ボタンでも reset-world.bat でもここを通る
        newWorld = true;
        String unknownEnd = Texts.toJson(Texts.text("前のワールドはリセットされました。", ChatFormatting.RED), server.registryAccess());
        for (UUID player : savedPlayers) {
            pendingNotices.put(player, savedMessage != null ? savedMessage : unknownEnd);
        }
        saveState();
    }

    void saveState() {
        YamlFile state = YamlFile.empty(stateFile, logger);
        state.set("world", worldId);
        state.set("active-seconds", activeSeconds);
        state.set("end-message", messageJson);
        state.set("world-players", worldPlayers.stream().map(UUID::toString).toList());
        pendingNotices.forEach((player, notice) -> state.set("pending-notices." + player, notice));
        state.save();
    }

    private void notifyEnd(Component deathMessage) {
        // サーバーには英語の訳しか無いので英語で出す
        mod.discord().worldEnded(loadRecords().size(), deathMessage.getString(), worldDays(), activeSeconds);
    }

    private MutableComponent toComponent(WorldRecord record) {
        long seconds = record.seconds();
        String summary = "第" + record.number() + "世界 " + record.days() + "日生存 / " + (seconds / 3600) + "時間"
                + (seconds % 3600 / 60) + "分 / " + record.date() + " / ";
        return Component.literal(summary).append(Texts.fromJsonOrRaw(record.messageJson(), server.registryAccess()));
    }

    record WorldRecord(int number, String messageJson, long days, long seconds, String date) {
    }
}
