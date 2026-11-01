package multihardcore;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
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
    private static final String UNKNOWN_END_JSON = GsonComponentSerializer.gson()
            .serialize(Component.text("前のワールドはリセットされました。", NamedTextColor.RED));

    private final Set<UUID> dialogShown = new HashSet<>();
    // ワールドを消しても残るよう、状態はワールドの外に保存する
    private final Set<UUID> worldPlayers = new HashSet<>();
    private final Map<UUID, String> pendingNotices = new HashMap<>();
    private File stateFile;
    private String messageJson;
    private Component message;
    private long endedAtMillis;
    private boolean resetting;

    @Override
    public void onEnable() {
        stateFile = new File(getDataFolder(), "state.yml");
        loadState();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::update, 0L, UPDATE_INTERVAL_TICKS);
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
        saveState();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        dialogShown.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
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
        saveState();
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
                        DialogBody.plainMessage(Component.text("ここは新しいワールドです。"))))
                .build();
        player.showDialog(Dialog.create(factory -> factory.empty().base(base).type(DialogType.notice())));
    }

    private Dialog createNextWorldDialog() {
        ActionButton next = ActionButton.builder(Component.text("次の世界へ", NamedTextColor.GREEN))
                .tooltip(Component.text("全員が切断され、新しいワールドで再起動します"))
                .action(DialogAction.staticAction(ClickEvent.runCommand("/nextworld")))
                .build();
        ActionButton watch = ActionButton.builder(Component.text("このまま観戦する")).build();
        DialogBase base = DialogBase.builder(Component.text("このワールドは終了しました", NamedTextColor.RED))
                .body(List.of(
                        DialogBody.plainMessage(message),
                        DialogBody.plainMessage(Component.text(
                                "「次の世界へ」を押すと、このワールドを削除して再起動します。全員が切断されるので、30秒ほど待って繋ぎ直してください。"))))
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
        String currentWorld = Bukkit.getWorlds().get(0).getUID().toString();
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
        if (currentWorld.equals(state.getString("world"))) {
            worldPlayers.addAll(savedPlayers);
            messageJson = savedMessage;
            if (messageJson != null) {
                message = GsonComponentSerializer.gson().deserialize(messageJson);
            }
            return;
        }
        // ワールドが作り直された: ボタンでも reset-world.bat でもここを通る
        for (UUID player : savedPlayers) {
            pendingNotices.put(player, savedMessage != null ? savedMessage : UNKNOWN_END_JSON);
        }
        saveState();
    }

    private void saveState() {
        YamlConfiguration state = new YamlConfiguration();
        state.set("world", Bukkit.getWorlds().get(0).getUID().toString());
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
}
