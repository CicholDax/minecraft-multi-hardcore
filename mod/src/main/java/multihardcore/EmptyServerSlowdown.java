package multihardcore;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import org.slf4j.Logger;

// 誰もいない間は、ゲーム内の時間を通常の半分の速度で進める（サーバーのティックレートを 20 から 10 に下げる）。
// ティックレートはワールドに保存されないので、途中で止まっても次の起動では必ず 20 から始まる。
final class EmptyServerSlowdown {
    private static final float NORMAL_RATE = 20.0F;
    private static final float EMPTY_RATE = 10.0F;

    private final Logger logger;
    // この MOD が下げている間だけ true（管理者が /tick rate で決めた速度は変えない）
    private boolean slowed;

    EmptyServerSlowdown(Logger logger) {
        this.logger = logger;
    }

    // サーバースレッドから毎 tick 呼ぶ（END_SERVER_TICK）。人が入った次の tick には元の速度に戻る
    void tick(MinecraftServer server) {
        ServerTickRateManager ticks = server.tickRateManager();
        // /tick freeze や /tick sprint の間は触らない
        if (ticks.isFrozen() || ticks.isSprinting()) {
            return;
        }
        boolean empty = server.getPlayerList().getPlayerCount() == 0;
        if (empty && ticks.tickrate() == NORMAL_RATE) {
            ticks.setTickRate(EMPTY_RATE);
            slowed = true;
            logger.info("No players online: running at half speed");
        } else if (!empty && slowed) {
            if (ticks.tickrate() == EMPTY_RATE) {
                ticks.setTickRate(NORMAL_RATE);
                logger.info("Player online: back to normal speed");
            }
            slowed = false;
        }
    }
}
