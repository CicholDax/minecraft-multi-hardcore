package multihardcore;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.commands.PluginSlashCommand;
import github.scarsz.discordsrv.api.commands.SlashCommand;
import github.scarsz.discordsrv.api.commands.SlashCommandProvider;
import github.scarsz.discordsrv.dependencies.jda.api.EmbedBuilder;
import github.scarsz.discordsrv.dependencies.jda.api.Permission;
import github.scarsz.discordsrv.dependencies.jda.api.entities.Category;
import github.scarsz.discordsrv.dependencies.jda.api.entities.Guild;
import github.scarsz.discordsrv.dependencies.jda.api.entities.MessageEmbed;
import github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel;
import github.scarsz.discordsrv.dependencies.jda.api.events.interaction.SlashCommandEvent;
import github.scarsz.discordsrv.dependencies.jda.api.interactions.commands.build.CommandData;
import github.scarsz.discordsrv.dependencies.jda.api.requests.restaction.ChannelAction;
import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

// DiscordSRV の Bot を使って、ワールドの開始・終了の通知とランキングを Discord に出す。
// 初回は「EXHC」カテゴリとチャンネルを作り、チャット同期とコンソールのチャンネルを DiscordSRV の設定に書き込む。
// DiscordSRV が無いと読み込めないので、DeathInfoPlugin からはリフレクションで作る。
public final class DiscordBridge implements DiscordNotifier, SlashCommandProvider {
    private static final String CATEGORY_NAME = "EXHC";
    private static final long READY_CHECK_TICKS = 20L * 5;
    private static final long RANKING_UPDATE_TICKS = 20L * 60 * 5;
    private static final int RANKING_LIMIT = 5;
    private static final Color GREEN = new Color(0x57F287);
    private static final Color RED = new Color(0xED4245);
    private static final Color GOLD = new Color(0xF1C40F);
    private static final String CHAT_CHANNEL = "global";

    private enum ChannelSpec {
        NEWS("お知らせ", "ワールドの開始と終了をお知らせします", Access.READ_ONLY),
        CHAT("マイクラチャット", "ゲーム内チャットとつながっています", Access.OPEN),
        RANKING("ランキング", "/ranking でも見られます", Access.READ_ONLY),
        CONSOLE("コンソール", "サーバーのログとコマンド（管理者のみ）", Access.ADMIN_ONLY);

        final String channelName;
        final String topic;
        final Access access;

        ChannelSpec(String channelName, String topic, Access access) {
            this.channelName = channelName;
            this.topic = topic;
            this.access = access;
        }
    }

    private enum Access {
        OPEN, READ_ONLY, ADMIN_ONLY
    }

    private final JavaPlugin plugin;
    private final PlayerStats stats;
    private final File file;
    private final List<MessageEmbed> pendingNews = new ArrayList<>();
    private final PluginSlashCommand rankingCommand;
    private BukkitTask readyCheck;
    private BukkitTask rankingTask;
    private volatile Guild guild;
    private volatile int worldNumber;

    public DiscordBridge(JavaPlugin plugin, PlayerStats stats, int worldNumber) {
        this.plugin = plugin;
        this.stats = stats;
        this.worldNumber = worldNumber;
        this.file = new File(plugin.getDataFolder(), "discord.yml");
        this.rankingCommand = new PluginSlashCommand(plugin, new CommandData("ranking", "EXHC のランキングを表示します"));
        DiscordSRV.api.addSlashCommandProvider(this);
        readyCheck = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::checkReady, 0L, READY_CHECK_TICKS);
    }

    @Override
    public Set<PluginSlashCommand> getSlashCommands() {
        return Set.of(rankingCommand);
    }

    @SlashCommand(path = "ranking")
    public void onRankingCommand(SlashCommandEvent event) {
        event.replyEmbeds(rankingEmbeds()).setEphemeral(true).queue();
    }

    @Override
    public void worldStarted(int number) {
        worldNumber = number;
        news(new EmbedBuilder()
                .setColor(GREEN)
                .setTitle("第" + number + "世界が始まりました")
                .setDescription("新しいワールドです。誰か1人でも死んだら、このワールドは終わります。")
                .build());
    }

    @Override
    public void worldEnded(int number, String deathMessage, long days, long seconds) {
        news(new EmbedBuilder()
                .setColor(RED)
                .setTitle("第" + number + "世界が終了しました")
                .setDescription(deathMessage)
                .addField("生存日数", days + "日", true)
                .addField("プレイ時間", PlayerStats.Category.PLAY_TIME.format(seconds), true)
                .build());
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::updateRanking);
    }

    @Override
    public void disable() {
        DiscordSRV.api.removeSlashCommandProvider(this);
        if (readyCheck != null) {
            readyCheck.cancel();
        }
        if (rankingTask != null) {
            rankingTask.cancel();
        }
    }

    private void news(MessageEmbed embed) {
        synchronized (pendingNews) {
            if (guild == null) {
                pendingNews.add(embed);
                return;
            }
        }
        TextChannel channel = channel(ChannelSpec.NEWS);
        if (channel != null) {
            channel.sendMessageEmbeds(embed).queue();
        }
    }

    private void checkReady() {
        if (!DiscordSRV.isReady || DiscordSRV.getPlugin().getJda() == null) {
            return;
        }
        readyCheck.cancel();
        try {
            setUp();
        } catch (RuntimeException e) {
            plugin.getLogger().severe("Discord setup failed: " + e);
            return;
        }
        List<MessageEmbed> pending;
        synchronized (pendingNews) {
            pending = new ArrayList<>(pendingNews);
            pendingNews.clear();
        }
        pending.forEach(this::news);
        DiscordSRV.api.updateSlashCommands();
        rankingTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::updateRanking, 0L, RANKING_UPDATE_TICKS);
    }

    // Bot が入っているサーバーにカテゴリとチャンネルを用意する。あるものはそのまま使う
    private void setUp() {
        List<Guild> guilds = DiscordSRV.getPlugin().getJda().getGuilds();
        if (guilds.size() != 1) {
            throw new IllegalStateException("The bot must be in exactly one Discord server, but is in " + guilds.size());
        }
        Guild target = guilds.get(0);
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        Category category = target.getCategoryById(data.getLong("category"));
        if (category == null) {
            category = target.getCategoriesByName(CATEGORY_NAME, false).stream().findFirst()
                    .orElseGet(() -> target.createCategory(CATEGORY_NAME).complete());
            data.set("category", category.getIdLong());
        }
        for (ChannelSpec spec : ChannelSpec.values()) {
            String path = "channels." + spec.name().toLowerCase();
            TextChannel channel = target.getTextChannelById(data.getLong(path));
            if (channel == null) {
                channel = findOrCreate(target, category, spec);
                data.set(path, channel.getIdLong());
            }
        }
        save(data);
        synchronized (pendingNews) {
            guild = target;
        }
        configureDiscordSrv(data);
        plugin.getLogger().info("Discord channels are ready in " + target.getName());
    }

    private TextChannel findOrCreate(Guild target, Category category, ChannelSpec spec) {
        for (TextChannel channel : category.getTextChannels()) {
            if (channel.getName().equals(spec.channelName)) {
                return channel;
            }
        }
        ChannelAction<TextChannel> action = category.createTextChannel(spec.channelName).setTopic(spec.topic);
        EnumSet<Permission> botAllow = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_WRITE, Permission.MESSAGE_EMBED_LINKS);
        switch (spec.access) {
            case READ_ONLY -> action = action
                    .addPermissionOverride(target.getPublicRole(), EnumSet.noneOf(Permission.class), EnumSet.of(Permission.MESSAGE_WRITE))
                    .addPermissionOverride(target.getSelfMember(), botAllow, EnumSet.noneOf(Permission.class));
            case ADMIN_ONLY -> action = action
                    .addPermissionOverride(target.getPublicRole(), EnumSet.noneOf(Permission.class), EnumSet.of(Permission.VIEW_CHANNEL))
                    .addPermissionOverride(target.getSelfMember(), botAllow, EnumSet.noneOf(Permission.class));
            case OPEN -> {
            }
        }
        plugin.getLogger().info("Creating Discord channel #" + spec.channelName);
        return action.complete();
    }

    // チャット同期とコンソールのチャンネル ID を DiscordSRV の config.yml に書き、読み直させる
    private void configureDiscordSrv(YamlConfiguration data) {
        File config = new File(DiscordSRV.getPlugin().getDataFolder(), "config.yml");
        String chatId = Long.toString(data.getLong("channels.chat"));
        String consoleId = Long.toString(data.getLong("channels.console"));
        try {
            String text = Files.readString(config.toPath(), StandardCharsets.UTF_8);
            String updated = text
                    .replaceFirst("(?m)^Channels:.*$", "Channels: {\"" + CHAT_CHANNEL + "\": \"" + chatId + "\"}")
                    .replaceFirst("(?m)^DiscordConsoleChannelId:.*$", "DiscordConsoleChannelId: \"" + consoleId + "\"");
            if (updated.equals(text)) {
                return;
            }
            Files.writeString(config.toPath(), updated, StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not update " + config + ": " + e);
            return;
        }
        plugin.getLogger().info("Wrote the Discord channel IDs into DiscordSRV's config.yml; reloading DiscordSRV");
        Bukkit.getScheduler().runTask(plugin, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "discord reload"));
    }

    // #ランキング の1つのメッセージを書き換え続ける。消されていたら新しく投稿する
    private void updateRanking() {
        TextChannel channel = channel(ChannelSpec.RANKING);
        if (channel == null) {
            return;
        }
        List<MessageEmbed> embeds = rankingEmbeds();
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        long messageId = data.getLong("ranking-message");
        if (messageId != 0) {
            try {
                channel.editMessageEmbedsById(messageId, embeds).complete();
                return;
            } catch (RuntimeException e) {
                plugin.getLogger().info("Posting a new ranking message: " + e.getMessage());
            }
        }
        long newId = channel.sendMessageEmbeds(embeds).complete().getIdLong();
        data.set("ranking-message", newId);
        save(data);
    }

    private List<MessageEmbed> rankingEmbeds() {
        EnumSet<PlayerStats.Category> currentCategories = EnumSet.complementOf(EnumSet.of(PlayerStats.Category.WORLDS));
        return List.of(
                rankingEmbed("第" + worldNumber + "世界のランキング", GREEN, false, currentCategories),
                rankingEmbed("累計ランキング（全ワールド）", GOLD, true, EnumSet.allOf(PlayerStats.Category.class)));
    }

    private MessageEmbed rankingEmbed(String title, Color color, boolean cumulative, Set<PlayerStats.Category> categories) {
        EmbedBuilder embed = new EmbedBuilder().setTitle(title).setColor(color);
        for (PlayerStats.Category category : categories) {
            List<PlayerStats.Row> rows = stats.ranking(category, cumulative, RANKING_LIMIT);
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < rows.size(); i++) {
                PlayerStats.Row row = rows.get(i);
                text.append(i + 1).append(". ").append(escape(row.name())).append("  ").append(category.format(row.value())).append('\n');
            }
            embed.addField(category.label, text.isEmpty() ? "まだ記録がありません" : text.toString(), true);
        }
        embed.setFooter("5分ごとに更新");
        embed.setTimestamp(java.time.Instant.now());
        return embed.build();
    }

    private static String escape(String name) {
        return name.replace("_", "\\_").replace("*", "\\*");
    }

    private TextChannel channel(ChannelSpec spec) {
        Guild target = guild;
        if (target == null) {
            return null;
        }
        long id = YamlConfiguration.loadConfiguration(file).getLong("channels." + spec.name().toLowerCase());
        return target.getTextChannelById(id);
    }

    private void save(YamlConfiguration data) {
        try {
            plugin.getDataFolder().mkdirs();
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save " + file + ": " + e);
        }
    }
}
