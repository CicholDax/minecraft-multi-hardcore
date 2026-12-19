package deathclip.mixin;

import com.moulberry.flashback.playback.ReplayPlayer;
import com.moulberry.flashback.playback.ReplayServer;
import deathclip.DeathClipRenderer;
import com.mojang.datafixers.util.Pair;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 書き出し中は、リプレイを見ている観戦者を毎ティック、死んだプレイヤーの視点（1 人称）に付ける（昇天カットでは外す）。
// Flashback は「観戦している相手の UUID」を覚えていて、相手が見えるようになると視点を付け直すので、それを使う。
@Mixin(value = ReplayServer.class, remap = false)
public abstract class ReplayServerSpectateMixin {
    // 観戦者の画面に最後に送った「死んだプレイヤーが手に持っている物」と、送ってからのティック数
    private ItemStack deathclip$lastMainHand = null;
    private int deathclip$sinceSent = 0;

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void deathclip$spectateTarget(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        // ジョブなしで起動したときは何もしない
        UUID target = DeathClipRenderer.target();
        if (target == null) {
            // 昇天カット中は観戦をやめさせ、Flashback が覚えている相手も忘れさせる
            // （覚えたままだと、カメラのキーフレームで動かしても相手の視点に戻されてしまう）
            if (DeathClipRenderer.releaseCamera()) {
                for (ServerPlayer player : ((ReplayServer) (Object) this).getPlayerList().getPlayers()) {
                    if (player instanceof ReplayPlayer viewer) {
                        viewer.spectatingUuid = null;
                        viewer.spectatingUuidTickCount = 0;
                        viewer.forceRespectateTickCount = 0;
                        if (viewer.getCamera() != viewer) {
                            viewer.setCamera(viewer);
                        }
                    }
                }
            }
            return;
        }
        ReplayServer server = (ReplayServer) (Object) this;
        // リプレイを見ている観戦者（ふつうは 1 人）ごとに
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player instanceof ReplayPlayer viewer) {
                // 追う相手を死んだプレイヤーにする
                viewer.spectatingUuid = target;
                // 相手がいない間（ワープ直後や死んだ直後）も忘れないようにする
                viewer.spectatingUuidTickCount = 20;
            }
        }
        deathclip$syncMainHand(server, target);
    }

    // 1 人称で見える手の物を、ホットバーで選んでいるアイテムに合わせる。
    // ServerReplay は本人の装備の変化（ClientboundSetEquipmentPacket）を記録しないので、
    // 手に持つ物は区切りの時点のまま変わらない。ホットバーと選択スロットは記録されているので、そこから作って送る
    private void deathclip$syncMainHand(ReplayServer server, UUID target) {
        Player dead = null;
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(target);
            if (entity instanceof Player player) {
                dead = player;
                break;
            }
        }
        if (dead == null) {
            deathclip$lastMainHand = null;
            return;
        }
        ItemStack mainHand = dead.getInventory().getSelectedItem();
        deathclip$sinceSent++;
        // 変わったときと、区切りで装備が送り直されたときに備えて 10 ティックごとにも送る
        if (deathclip$lastMainHand != null && ItemStack.matches(deathclip$lastMainHand, mainHand) && deathclip$sinceSent < 10) {
            return;
        }
        deathclip$lastMainHand = mainHand.copy();
        deathclip$sinceSent = 0;
        ClientboundSetEquipmentPacket packet = new ClientboundSetEquipmentPacket(dead.getId(),
                List.of(Pair.of(EquipmentSlot.MAINHAND, mainHand.copy())));
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player instanceof ReplayPlayer viewer) {
                viewer.connection.send(packet);
            }
        }
    }
}
