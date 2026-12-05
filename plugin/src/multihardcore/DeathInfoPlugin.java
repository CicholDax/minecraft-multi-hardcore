package multihardcore;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Objective;

// 最初の死亡メッセージを全員に表示し、次のワールドへ進むボタンを出す。
// ワールドが作り直されたら、前のワールドで遊んでいた人に次のログイン時に知らせる。
// 全員スペクテイター化はデータパック側、ワールドの削除と再起動は start.bat 側が担当する。
public final class DeathInfoPlugin extends JavaPlugin implements Listener {
    private static final long UPDATE_INTERVAL_TICKS = 20L;
    // GAME OVER の表示とかぶらないよう、ダイアログを少し遅らせる
    private static final long DIALOG_DELAY_MILLIS = 8000L;
    private static final int DIALOG_MIN_TICKS_ONLINE = 60;
    private static final String RESET_MARKER = "next-world.requested";
    private static final long SAVE_INTERVAL_SECONDS = 60L;
    private static final long TICKS_PER_DAY = 24000L;
    private static final int DIALOG_RECORD_LIMIT = 5;
    private static final int COMMAND_RECORD_LIMIT = 10;
    private static final int RECORD_LINE_WIDTH = 300;
    private static final String UNKNOWN_END_JSON = GsonComponentSerializer.gson()
            .serialize(Component.text("前のワールドはリセットされました。", NamedTextColor.RED));

    private final Set<UUID> dialogShown = new HashSet<>();
    // ワールドを消しても残るよう、状態はワールドの外に保存する
    private final Set<UUID> worldPlayers = new HashSet<>();
    private final Map<UUID, String> pendingNotices = new HashMap<>();
    private File stateFile;
    private File historyFile;
    private String worldId;
    // 誰かがログインしていた秒数。ゲーム内日数と違い、無人で動かしていた時間を含まない
    private long activeSeconds;
    private String messageJson;
    private Component message;
    private long endedAtMillis;
    private boolean resetting;
    private EnderChestCarryOver enderChests;
    private PlayerStats stats;
    private DiscordNotifier discord;
    // 前回と違うワールドで起動した（Discord に開始を知らせる）
    private boolean newWorld;

    @Override
    public void onEnable() {
        stateFile = new File(getDataFolder(), "state.yml");
        historyFile = new File(getDataFolder(), "history.yml");
        worldId = overworld().getUID().toString();
        loadState();
        enderChests = new EnderChestCarryOver(this, worldId);
        enderChests.enable();
        stats = new PlayerStats(this, worldId);
        stats.enable();
        discord = createDiscordNotifier();
        if (discord != null && newWorld) {
            discord.worldStarted(loadRecords().size() + 1);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::update, 0L, UPDATE_INTERVAL_TICKS);
    }

    @Override
    public void onDisable() {
        saveState();
        if (enderChests != null) {
            enderChests.saveAll();
        }
        if (stats != null) {
            stats.saveAll();
        }
        if (discord != null) {
            discord.disable();
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (worldPlayers.add(event.getPlayer().getUniqueId())) {
            saveState();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (message != null) {
            return;
        }
        Component deathMessage = event.deathMessage();
        if (deathMessage == null) {
            deathMessage = event.getEntity().name().append(Component.text(" died"));
        }
        message = Component.empty().color(NamedTextColor.RED).append(deathMessage);
        messageJson = GsonComponentSerializer.gson().serialize(message);
        endedAtMillis = System.currentTimeMillis();
        recordEnd();
        saveState();
        notifyEnd(deathMessage);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        dialogShown.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("records")) {
            showRecords(sender);
            return true;
        }
        if (message == null) {
            sender.sendMessage(Component.text("このワールドはまだ続いています。", NamedTextColor.GRAY));
            return true;
        }
        startNextWorld(sender);
        return true;
    }

    private void update() {
        if (resetting) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getTicksLived() >= DIALOG_MIN_TICKS_ONLINE) {
                showPendingNotice(player);
            }
        }
        adoptEndFromDatapack();
        if (message == null) {
            countActiveTime();
            return;
        }
        Component actionBar = message.append(Component.text(" / 次の世界へ: /nextworld", NamedTextColor.GRAY));
        boolean dialogReady = System.currentTimeMillis() - endedAtMillis >= DIALOG_DELAY_MILLIS;
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendActionBar(actionBar);
            if (dialogReady && !player.isDead() && player.getTicksLived() >= DIALOG_MIN_TICKS_ONLINE
                    && dialogShown.add(player.getUniqueId())) {
                player.showDialog(createNextWorldDialog());
            }
        }
    }

    // プラグイン導入前の死亡などで死因が記録されていなくても、データパックが終了させていれば終了扱いにする
    private void adoptEndFromDatapack() {
        if (message != null) {
            return;
        }
        Objective state = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("hc.state");
        if (state == null || state.getScore("#over").getScore() != 1) {
            return;
        }
        message = Component.text("死因は記録されていません", NamedTextColor.RED);
        messageJson = GsonComponentSerializer.gson().serialize(message);
        recordEnd();
        saveState();
        notifyEnd(message);
    }

    private void countActiveTime() {
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        activeSeconds++;
        if (activeSeconds % SAVE_INTERVAL_SECONDS == 0) {
            saveState();
        }
    }

    private void recordEnd() {
        YamlConfiguration history = YamlConfiguration.loadConfiguration(historyFile);
        int number = loadRecords().size() + 1;
        String path = "records." + number;
        history.set(path + ".message", messageJson);
        history.set(path + ".days", overworld().getFullTime() / TICKS_PER_DAY);
        history.set(path + ".seconds", activeSeconds);
        history.set(path + ".date", LocalDate.now().toString());
        try {
            getDataFolder().mkdirs();
            history.save(historyFile);
        } catch (IOException e) {
            getLogger().severe("Could not save " + historyFile + ": " + e);
        }
    }

    private List<WorldRecord> loadRecords() {
        List<WorldRecord> records = new ArrayList<>();
        YamlConfiguration history = YamlConfiguration.loadConfiguration(historyFile);
        ConfigurationSection section = history.getConfigurationSection("records");
        if (section == null) {
            return records;
        }
        for (String number : section.getKeys(false)) {
            ConfigurationSection record = section.getConfigurationSection(number);
            records.add(new WorldRecord(Integer.parseInt(number), record.getString("message"),
                    record.getLong("days"), record.getLong("seconds"), record.getString("date")));
        }
        return records;
    }

    private List<WorldRecord> loadRanking() {
        List<WorldRecord> records = loadRecords();
        records.sort(Comparator.comparingLong(WorldRecord::seconds).reversed()
                .thenComparing(Comparator.comparingInt(WorldRecord::number).reversed()));
        return records;
    }

    private void showRecords(CommandSender sender) {
        List<WorldRecord> ranking = loadRanking();
        if (ranking.isEmpty()) {
            sender.sendMessage(Component.text("まだ記録はありません。", NamedTextColor.GRAY));
            return;
        }
        sender.sendMessage(Component.text("歴代記録（プレイ時間順）", NamedTextColor.GOLD));
        ranking.stream().limit(COMMAND_RECORD_LIMIT).forEach(record -> sender.sendMessage(record.toComponent()));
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
            body.add(DialogBody.plainMessage(Component.text("新記録！", NamedTextColor.GOLD)));
        }
        body.add(DialogBody.plainMessage(Component.text("今回: ").append(current.toComponent()), RECORD_LINE_WIDTH));
        body.add(DialogBody.plainMessage(Component.text("歴代記録（プレイ時間順）", NamedTextColor.GOLD)));
        ranking.stream().limit(DIALOG_RECORD_LIMIT)
                .forEach(record -> body.add(DialogBody.plainMessage(record.toComponent(), RECORD_LINE_WIDTH)));
        return body;
    }

    private void showPendingNotice(Player player) {
        String noticeJson = pendingNotices.remove(player.getUniqueId());
        if (noticeJson == null) {
            return;
        }
        saveState();
        Component notice = GsonComponentSerializer.gson().deserialize(noticeJson);
        Component title = Component.text("前のワールドは終了しました", NamedTextColor.RED);
        player.sendMessage(Component.empty().append(title).append(Component.text(": ")).append(notice));
        DialogBase base = DialogBase.builder(title)
                .body(List.of(
                        DialogBody.plainMessage(notice),
                        DialogBody.plainMessage(Component.text("ここは新しいワールドです。歴代記録は /records で見られます。"))))
                .build();
        player.showDialog(Dialog.create(factory -> factory.empty().base(base).type(DialogType.notice())));
    }

    private Dialog createNextWorldDialog() {
        ActionButton next = ActionButton.builder(Component.text("次の世界へ", NamedTextColor.GREEN))
                .tooltip(Component.text("全員が切断され、新しいワールドで再起動します"))
                .action(DialogAction.staticAction(ClickEvent.runCommand("/nextworld")))
                .build();
        ActionButton watch = ActionButton.builder(Component.text("このまま観戦する")).build();
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(message));
        body.addAll(createRecordBody());
        body.add(DialogBody.plainMessage(Component.text(
                "「次の世界へ」を押すと、このワールドを削除して再起動します。全員が切断されるので、30秒ほど待って繋ぎ直してください。")));
        DialogBase base = DialogBase.builder(Component.text("このワールドは終了しました", NamedTextColor.RED))
                .body(body)
                .build();
        return Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(next, watch)));
    }

    private void startNextWorld(CommandSender requester) {
        if (resetting) {
            return;
        }
        try {
            new File(getServer().getWorldContainer(), RESET_MARKER).createNewFile();
        } catch (IOException e) {
            getLogger().severe("Could not write " + RESET_MARKER + ": " + e);
            requester.sendMessage(Component.text("次のワールドの準備に失敗しました。", NamedTextColor.RED));
            return;
        }
        resetting = true;
        getLogger().info(requester.getName() + " requested the next world");
        enderChests.saveAll();
        stats.saveAll();
        Component kickMessage = Component.text("新しいワールドを準備しています。30秒ほど待って繋ぎ直してください。");
        for (Player player : Bukkit.getOnlinePlayers()) {
            // この場にいる人は切断メッセージで分かるので、次回の通知は出さない
            worldPlayers.remove(player.getUniqueId());
            player.kick(kickMessage);
        }
        saveState();
        getServer().getScheduler().runTask(this, Bukkit::shutdown);
    }

    private void loadState() {
        if (!stateFile.exists()) {
            // 導入前からこのワールドで遊んでいる人も通知の対象にする
            for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
                if (player.hasPlayedBefore()) {
                    worldPlayers.add(player.getUniqueId());
                }
            }
            saveState();
            return;
        }
        YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile);
        ConfigurationSection notices = state.getConfigurationSection("pending-notices");
        if (notices != null) {
            for (String id : notices.getKeys(false)) {
                pendingNotices.put(UUID.fromString(id), notices.getString(id));
            }
        }
        Set<UUID> savedPlayers = state.getStringList("world-players").stream()
                .map(UUID::fromString)
                .collect(Collectors.toSet());
        String savedMessage = state.getString("end-message");
        if (worldId.equals(state.getString("world"))) {
            worldPlayers.addAll(savedPlayers);
            activeSeconds = state.getLong("active-seconds");
            messageJson = savedMessage;
            if (messageJson != null) {
                message = GsonComponentSerializer.gson().deserialize(messageJson);
            }
            return;
        }
        // ワールドが作り直された: ボタンでも reset-world.bat でもここを通る
        newWorld = true;
        for (UUID player : savedPlayers) {
            pendingNotices.put(player, savedMessage != null ? savedMessage : UNKNOWN_END_JSON);
        }
        saveState();
    }

    private void saveState() {
        YamlConfiguration state = new YamlConfiguration();
        state.set("world", worldId);
        state.set("active-seconds", activeSeconds);
        state.set("end-message", messageJson);
        state.set("world-players", worldPlayers.stream().map(UUID::toString).toList());
        pendingNotices.forEach((player, notice) -> state.set("pending-notices." + player, notice));
        try {
            getDataFolder().mkdirs();
            state.save(stateFile);
        } catch (IOException e) {
            getLogger().severe("Could not save " + stateFile + ": " + e);
        }
    }

    // DiscordSRV が入っているときだけ Discord に通知する。無ければ DiscordBridge クラスは読み込まない
    private DiscordNotifier createDiscordNotifier() {
        if (!getServer().getPluginManager().isPluginEnabled("DiscordSRV")) {
            return null;
        }
        try {
            return (DiscordNotifier) Class.forName("multihardcore.DiscordBridge")
                    .getConstructor(JavaPlugin.class, PlayerStats.class, int.class)
                    .newInstance(this, stats, loadRecords().size() + 1);
        } catch (ReflectiveOperationException | LinkageError e) {
            getLogger().severe("Could not start the Discord integration: " + e);
            return null;
        }
    }

    private void notifyEnd(Component deathMessage) {
        if (discord == null) {
            return;
        }
        // サーバーには英語の訳しか無いので英語で出す
        String text = PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(deathMessage, Locale.US));
        discord.worldEnded(loadRecords().size(), text, overworld().getFullTime() / TICKS_PER_DAY, activeSeconds);
    }

    private World overworld() {
        return Bukkit.getWorlds().get(0);
    }

    private record WorldRecord(int number, String messageJson, long days, long seconds, String date) {
        Component toComponent() {
            String summary = "第" + number + "世界 " + days + "日生存 / " + (seconds / 3600) + "時間" + (seconds % 3600 / 60)
                    + "分 / " + date + " / ";
            return Component.text(summary).append(GsonComponentSerializer.gson().deserialize(messageJson));
        }
    }
}
