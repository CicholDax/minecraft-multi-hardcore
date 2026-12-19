package deathclip.mixin;

import com.mojang.datafixers.util.Pair;
import com.moulberry.flashback.playback.ReplayGamePacketHandler;
import com.moulberry.flashback.playback.ReplayServer;
import deathclip.DeathClipRenderer;
import java.util.List;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// ServerReplay の録画には、本人のホットバー・選んでいるスロット・体力・空腹・経験値が普通のパケットで入っているが、
// Flashback 0.50 はそれを読み捨て、自分で録画したときの独自形式（pov_changes）しか使わない。
// そのため、ホットバーは手に持つ物が 1 番目のスロットに出るだけで、ほかは空になる。
// 読み捨てられるパケットを、独自形式と同じ入口（handlePovChanges）に渡して画面に出す。
@Mixin(value = ReplayGamePacketHandler.class, remap = false)
public abstract class ReplayInventoryMixin {
    @Shadow
    @Final
    private ReplayServer replayServer;
    @Shadow
    public int localPlayerId;

    @Shadow
    private Entity getEntityOrPending(int id) {
        throw new AssertionError();
    }

    @Inject(method = "handleSetHeldSlot", at = @At("HEAD"))
    private void deathclip$heldSlot(ClientboundSetHeldSlotPacket packet, CallbackInfo ci) {
        deathclip$apply(packet);
    }

    @Inject(method = "handleSetHealth", at = @At("HEAD"))
    private void deathclip$health(ClientboundSetHealthPacket packet, CallbackInfo ci) {
        deathclip$apply(packet);
    }

    @Inject(method = "handleSetExperience", at = @At("HEAD"))
    private void deathclip$experience(ClientboundSetExperiencePacket packet, CallbackInfo ci) {
        deathclip$apply(packet);
    }

    @Inject(method = "handleSetPlayerInventory", at = @At("HEAD"))
    private void deathclip$inventory(ClientboundSetPlayerInventoryPacket packet, CallbackInfo ci) {
        int slot = deathclip$menuSlot(packet.slot());
        if (slot >= 0) {
            deathclip$apply(deathclip$setSlot(slot, packet.contents()));
        }
    }

    // 防具とオフハンドは装備のパケットで届く。handlePovChanges は持ち物の全スロットを書き直すので、
    // こちらにも伝えておかないと古い装備に戻ってしまう（手に持つ物はホットバーのほうで決まる）
    @Inject(method = "handleSetEquipment", at = @At("TAIL"))
    private void deathclip$equipment(ClientboundSetEquipmentPacket packet, CallbackInfo ci) {
        if (packet.getEntity() != localPlayerId) {
            return;
        }
        for (Pair<EquipmentSlot, ItemStack> entry : packet.getSlots()) {
            int slot = switch (entry.getFirst()) {
                case HEAD -> 5;
                case CHEST -> 6;
                case LEGS -> 7;
                case FEET -> 8;
                case OFFHAND -> 45;
                default -> -1;
            };
            if (slot >= 0) {
                deathclip$apply(deathclip$setSlot(slot, entry.getSecond()));
            }
        }
    }

    // プレイヤーの持ち物の番号を、持ち物画面のスロット番号に直す
    private static int deathclip$menuSlot(int inventorySlot) {
        if (inventorySlot >= 0 && inventorySlot < 9) {
            return 36 + inventorySlot; // ホットバー
        }
        if (inventorySlot < 36) {
            return inventorySlot; // かばんの中
        }
        if (inventorySlot < 40) {
            return 8 - (inventorySlot - 36); // 足・脚・胴・頭
        }
        return inventorySlot == 40 ? 45 : -1; // オフハンド
    }

    private static ClientboundContainerSetSlotPacket deathclip$setSlot(int slot, ItemStack item) {
        return new ClientboundContainerSetSlotPacket(0, 0, slot, item.copy());
    }

    private void deathclip$apply(Packet<? super ClientGamePacketListener> packet) {
        // ジョブなしで起動したときは何もしない
        if (!DeathClipRenderer.hasJob()) {
            return;
        }
        Entity player = getEntityOrPending(localPlayerId);
        if (player != null) {
            replayServer.handlePovChanges(player.getUUID(), List.of(packet));
        }
    }
}
