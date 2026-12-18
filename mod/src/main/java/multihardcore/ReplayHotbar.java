package multihardcore;

import java.lang.reflect.Method;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// ServerReplay の記録のスナップショットに、記録しているプレイヤーのホットバー・体力・空腹を書き足す（ReplayPlayerRecorderMixin から呼ぶ）。
// ServerReplay はコンパイル時に無いので、ReplayPlayerRecorder のメソッドは名前で呼ぶ。
public final class ReplayHotbar {
    private static final Logger LOGGER = LoggerFactory.getLogger("multihardcore");
    private static Method getPlayer;
    private static Method record;
    // 失敗したら 1 回だけログに出して、あとは何もしない
    private static boolean broken;

    private ReplayHotbar() {
    }

    public static void recordSnapshot(Object recorder) {
        if (broken) {
            return;
        }
        try {
            if (getPlayer == null || record == null) {
                getPlayer = recorder.getClass().getMethod("getPlayerOrThrow");
                record = recorder.getClass().getMethod("record", Packet.class);
            }
            ServerPlayer player = (ServerPlayer) getPlayer.invoke(recorder);
            Inventory inventory = player.getInventory();
            // Flashback は ClientboundSetPlayerInventoryPacket の 0〜8 をホットバー、SetHeldSlot を手に持つスロットとして再生する
            for (int slot = 0; slot < 9; slot++) {
                record.invoke(recorder, new ClientboundSetPlayerInventoryPacket(slot, inventory.getItem(slot).copy()));
            }
            record.invoke(recorder, new ClientboundSetHeldSlotPacket(inventory.getSelectedSlot()));
            // 体力と空腹も、変わったときしか記録されないので一緒に書き足す（無いと満タンに見える）
            record.invoke(recorder, new ClientboundSetHealthPacket(player.getHealth(),
                    player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            broken = true;
            LOGGER.warn("Could not add the hotbar to the replay snapshot; held items may be missing in death clips: {}", e.toString());
        }
    }
}
