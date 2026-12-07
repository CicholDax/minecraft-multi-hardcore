package multihardcore;

// Discord への通知。トークンが無いときは何もしない実装（NONE）を使う。
interface DiscordNotifier {
    DiscordNotifier NONE = new DiscordNotifier() {
    };

    default void worldStarted(int number) {
    }

    default void worldEnded(int number, String deathMessage, long days, long seconds) {
    }

    // 死亡リプレイを保存できた
    default void deathReplaySaved(String player, String cause, int clips) {
    }

    default void disable() {
    }
}
