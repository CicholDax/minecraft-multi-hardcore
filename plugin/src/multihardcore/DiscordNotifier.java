package multihardcore;

// Discord への通知。DiscordSRV が無いサーバーでも本体が動くよう、実装 (DiscordBridge) はこの型越しにだけ使う。
interface DiscordNotifier {
    void worldStarted(int number);

    void worldEnded(int number, String deathMessage, long days, long seconds);

    void disable();
}
