package multihardcore;

import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

// Discord 連携（DiscordSRV の代わり）。Bot のトークンで直接 Discord につなぐ。
// - 初回は「EXHC」カテゴリとチャンネルを作る（同じ名前・保存済みの ID があればそれを使う）
// - #お知らせ: ワールドの開始と終了、死亡リプレイ
// - #マイクラチャット: ゲーム内チャットとの双方向同期、参加・退出・死亡・進捗
// - #ランキング: 1つのメッセージを5分ごとに書き換える。/ranking で本人だけに表示
// - #コンソール: サーバーのログを流し、管理者が書いたコマンドを実行する
final class DiscordBridge extends ListenerAdapter implements DiscordNotifier {
    private static final String CATEGORY_NAME = "EXHC";
    private static final long RANKING_UPDATE_MINUTES = 5;
    private static final long CONSOLE_FLUSH_SECONDS = 3;
    private static final int RANKING_LIMIT = 5;
    private static final int DISCORD_MESSAGE_LIMIT = 2000;
    private static final Color GREEN = new Color(0x57F287);
    private static final Color RED = new Color(0xED4245);
    private static final Color GOLD = new Color(0xF1C40F);
    private static final Color PURPLE = new Color(0x9B59B6);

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

        String key() {
            return "channels." + name().toLowerCase();
        }
    }

    private enum Access {
        OPEN, READ_ONLY, ADMIN_ONLY
    }

    private final MultiHardcoreMod mod;
    private final MinecraftServer server;
    private final Logger logger;
    private final PlayerStats stats;
    private final Path file;
    private final List<MessageEmbed> pendingNews = new ArrayList<>();
    private final ConcurrentLinkedQueue<String> consoleLines = new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MultiHardcore-discord");
        thread.setDaemon(true);
        return thread;
    });
    private final JDA jda;
    private volatile Guild guild;
    private volatile long chatChannelId;
    private volatile long consoleChannelId;
    private volatile int worldNumber;
    private ConsoleAppender appender;

    private DiscordBridge(MultiHardcoreMod mod, MinecraftServer server, PlayerStats stats, int worldNumber, String token) {
        this.mod = mod;
        this.server = server;
        this.logger = mod.logger();
        this.stats = stats;
        this.worldNumber = worldNumber;
        this.file = mod.dataDir().resolve("discord.yml");
        this.jda = JDABuilder.createLight(token, GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
                .setMemberCachePolicy(MemberCachePolicy.NONE)
                .disableCache(EnumSet.allOf(CacheFlag.class))
                .addEventListeners(this)
                .build();
    }

    // トークンがあれば Discord 連携を始める。無ければ何もしない
    static DiscordNotifier create(MultiHardcoreMod mod, MinecraftServer server, PlayerStats stats, int worldNumber) {
        String token = findToken(server, mod.logger());
        if (token == null) {
            mod.logger().info("No Discord bot token (DISCORDSRV_TOKEN or plugins/DiscordSRV/.token): Discord is off");
            return DiscordNotifier.NONE;
        }
        try {
            return new DiscordBridge(mod, server, stats, worldNumber, token);
        } catch (RuntimeException | LinkageError e) {
            mod.logger().error("Could not start the Discord integration: {}", e.toString());
            return DiscordNotifier.NONE;
        }
    }

    private static String findToken(MinecraftServer server, Logger logger) {
        String env = System.getenv("DISCORDSRV_TOKEN");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        // Paper 版（DiscordSRV）と同じ場所のトークンファイル
        Path file = server.getServerDirectory().resolve("plugins/DiscordSRV/.token");
        try {
            if (Files.exists(file)) {
                String token = Files.readString(file, StandardCharsets.UTF_8).trim();
                return token.isEmpty() ? null : token;
            }
        } catch (java.io.IOException e) {
            logger.warn("Could not read {}: {}", file, e.toString());
        }
        return null;
    }

    @Override
    public void onReady(ReadyEvent event) {
        try {
            setUp();
        } catch (RuntimeException e) {
            logger.error("Discord setup failed: {}", e.toString());
            return;
        }
        List<MessageEmbed> pending;
        synchronized (pendingNews) {
            pending = new ArrayList<>(pendingNews);
            pendingNews.clear();
        }
        pending.forEach(this::news);
        guild.upsertCommand("ranking", "EXHC のランキングを表示します").queue();
        timer.scheduleAtFixedRate(this::updateRankingSafely, 0, RANKING_UPDATE_MINUTES, TimeUnit.MINUTES);
        appender = ConsoleAppender.attach(consoleLines);
        timer.scheduleWithFixedDelay(this::flushConsole, CONSOLE_FLUSH_SECONDS, CONSOLE_FLUSH_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (event.getName().equals("ranking")) {
            event.replyEmbeds(rankingEmbeds()).setEphemeral(true).queue();
        }
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot() || event.isWebhookMessage()) {
            return;
        }
        long channel = event.getChannel().getIdLong();
        if (channel == chatChannelId) {
            fromDiscordChat(event);
        } else if (channel == consoleChannelId) {
            fromDiscordConsole(event);
        }
    }

    // Discord の書き込みをゲーム内に流す
    private void fromDiscordChat(MessageReceivedEvent event) {
        Message message = event.getMessage();
        String text = message.getContentDisplay();
        if (!message.getAttachments().isEmpty()) {
            text = (text + " (添付ファイル)").trim();
        }
        if (text.isBlank()) {
            return;
        }
        Member member = event.getMember();
        String name = member != null ? member.getEffectiveName() : event.getAuthor().getName();
        Component line = Component.empty()
                .append(Texts.text("[Discord] ", ChatFormatting.BLUE))
                .append(Component.literal(name + ": " + text));
        server.execute(() -> server.getPlayerList().broadcastSystemMessage(line, false));
    }

    // #コンソール に管理者が書いた文をコマンドとして実行する
    private void fromDiscordConsole(MessageReceivedEvent event) {
        Member member = event.getMember();
        if (member == null || !member.hasPermission(Permission.ADMINISTRATOR)) {
            return;
        }
        String command = event.getMessage().getContentRaw().trim();
        if (command.startsWith("/")) {
            command = command.substring(1);
        }
        if (command.isEmpty()) {
            return;
        }
        String toRun = command;
        logger.info("{} ran a command from Discord: {}", member.getEffectiveName(), toRun);
        server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), toRun));
    }

    // ゲーム内のチャットを Discord に流す
    void onChat(ServerPlayer player, String text) {
        chat("**" + escape(player.getPlainTextName()) + "**: " + escape(text));
    }

    // バニラが全員に流すお知らせ（参加・退出・死亡・進捗・/say）を Discord に流す
    void onGameMessage(Component message, boolean overlay) {
        if (overlay || !(message.getContents() instanceof TranslatableContents translatable)) {
            return;
        }
        String key = translatable.getKey();
        String text = escape(message.getString());
        if (key.startsWith("multiplayer.player.joined")) {
            chat(":inbox_tray: " + text);
        } else if (key.equals("multiplayer.player.left")) {
            chat(":outbox_tray: " + text);
        } else if (key.startsWith("death.")) {
            chat(":skull: " + text);
        } else if (key.startsWith("chat.type.advancement.")) {
            chat(":trophy: " + text);
        } else if (key.equals("chat.type.announcement")) {
            chat(":loudspeaker: " + text);
        }
    }

    private void chat(String text) {
        TextChannel channel = channel(ChannelSpec.CHAT);
        if (channel == null) {
            return;
        }
        channel.sendMessage(truncate(text)).setAllowedMentions(Set.of()).queue();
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
        timer.execute(this::updateRankingSafely);
    }

    @Override
    public void deathReplaySaved(String player, String cause, int clips) {
        news(new EmbedBuilder()
                .setColor(PURPLE)
                .setTitle(player + "が死亡、リプレイあり")
                .setDescription(cause)
                .setFooter("リプレイ " + clips + " 件を保存しました（7日間保存）")
                .build());
    }

    @Override
    public void disable() {
        ConsoleAppender.detach(appender);
        timer.shutdown();
        flushConsole();
        jda.shutdown();
        try {
            // キューに残ったお知らせ（ワールド終了など）を送り終えるまで少し待つ
            if (!jda.awaitShutdown(Duration.ofSeconds(10))) {
                jda.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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

    // Bot が入っているサーバーにカテゴリとチャンネルを用意する。あるものはそのまま使う
    private void setUp() {
        List<Guild> guilds = jda.getGuilds();
        if (guilds.size() != 1) {
            throw new IllegalStateException("The bot must be in exactly one Discord server, but is in " + guilds.size());
        }
        Guild target = guilds.get(0);
        YamlFile data = YamlFile.load(file, logger);
        Category category = target.getCategoryById(data.getLong("category"));
        if (category == null) {
            category = target.getCategoriesByName(CATEGORY_NAME, false).stream().findFirst()
                    .orElseGet(() -> target.createCategory(CATEGORY_NAME).complete());
            data.set("category", category.getIdLong());
        }
        for (ChannelSpec spec : ChannelSpec.values()) {
            TextChannel channel = target.getTextChannelById(data.getLong(spec.key()));
            if (channel == null) {
                channel = findOrCreate(target, category, spec);
                data.set(spec.key(), channel.getIdLong());
            }
        }
        data.save();
        chatChannelId = data.getLong(ChannelSpec.CHAT.key());
        consoleChannelId = data.getLong(ChannelSpec.CONSOLE.key());
        synchronized (pendingNews) {
            guild = target;
        }
        logger.info("Discord channels are ready in {}", target.getName());
    }

    private TextChannel findOrCreate(Guild target, Category category, ChannelSpec spec) {
        for (TextChannel channel : category.getTextChannels()) {
            if (channel.getName().equals(spec.channelName)) {
                return channel;
            }
        }
        ChannelAction<TextChannel> action = category.createTextChannel(spec.channelName).setTopic(spec.topic);
        EnumSet<Permission> botAllow = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS);
        switch (spec.access) {
            case READ_ONLY -> action = action
                    .addPermissionOverride(target.getPublicRole(), EnumSet.noneOf(Permission.class), EnumSet.of(Permission.MESSAGE_SEND))
                    .addPermissionOverride(target.getSelfMember(), botAllow, EnumSet.noneOf(Permission.class));
            case ADMIN_ONLY -> action = action
                    .addPermissionOverride(target.getPublicRole(), EnumSet.noneOf(Permission.class), EnumSet.of(Permission.VIEW_CHANNEL))
                    .addPermissionOverride(target.getSelfMember(), botAllow, EnumSet.noneOf(Permission.class));
            case OPEN -> {
            }
        }
        logger.info("Creating Discord channel #{}", spec.channelName);
        return action.complete();
    }

    private void updateRankingSafely() {
        try {
            updateRanking();
        } catch (RuntimeException e) {
            logger.warn("Could not update the Discord ranking: {}", e.toString());
        }
    }

    // #ランキング の1つのメッセージを書き換え続ける。消されていたら新しく投稿する
    private void updateRanking() {
        TextChannel channel = channel(ChannelSpec.RANKING);
        if (channel == null) {
            return;
        }
        List<MessageEmbed> embeds = rankingEmbeds();
        YamlFile data = YamlFile.load(file, logger);
        long messageId = data.getLong("ranking-message");
        if (messageId != 0) {
            try {
                channel.editMessageEmbedsById(messageId, embeds).complete();
                return;
            } catch (RuntimeException e) {
                logger.info("Posting a new ranking message: {}", e.getMessage());
            }
        }
        long newId = channel.sendMessageEmbeds(embeds).complete().getIdLong();
        data.set("ranking-message", newId);
        data.save();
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
        embed.setTimestamp(Instant.now());
        return embed.build();
    }

    // ログをまとめて #コンソール に送る（1通 2000 文字まで）
    private void flushConsole() {
        TextChannel channel = channel(ChannelSpec.CONSOLE);
        if (channel == null) {
            consoleLines.clear();
            return;
        }
        StringBuilder block = new StringBuilder();
        String line;
        while ((line = consoleLines.poll()) != null) {
            String safe = line.replace("```", "`​``");
            if (safe.length() > DISCORD_MESSAGE_LIMIT - 10) {
                safe = safe.substring(0, DISCORD_MESSAGE_LIMIT - 10);
            }
            if (block.length() + safe.length() + 1 > DISCORD_MESSAGE_LIMIT - 8) {
                sendConsole(channel, block);
                block.setLength(0);
            }
            block.append(safe).append('\n');
        }
        if (!block.isEmpty()) {
            sendConsole(channel, block);
        }
    }

    private static void sendConsole(TextChannel channel, StringBuilder block) {
        channel.sendMessage("```\n" + block + "```").setAllowedMentions(Set.of()).queue();
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("_", "\\_").replace("*", "\\*").replace("~", "\\~")
                .replace("`", "\\`").replace("|", "\\|").replace(">", "\\>");
    }

    private static String truncate(String text) {
        return text.length() <= DISCORD_MESSAGE_LIMIT ? text : text.substring(0, DISCORD_MESSAGE_LIMIT - 1) + "…";
    }

    private TextChannel channel(ChannelSpec spec) {
        Guild target = guild;
        if (target == null) {
            return null;
        }
        long id = YamlFile.load(file, logger).getLong(spec.key());
        return target.getTextChannelById(id);
    }
}
