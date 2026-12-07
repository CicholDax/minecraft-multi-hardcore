package multihardcore.mixin;

import multihardcore.MultiHardcoreMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// プレイヤーが死んだ瞬間に、バニラと同じ死亡メッセージを MOD に渡す
// （バニラは gamerule で死亡メッセージを切ると作らないので、ここで自分で作る）
@Mixin(ServerPlayer.class)
abstract class ServerPlayerMixin {
    @Inject(method = "die", at = @At("HEAD"))
    private void multihardcore$onDie(DamageSource source, CallbackInfo info) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        MultiHardcoreMod mod = MultiHardcoreMod.instance();
        if (mod != null) {
            mod.onPlayerDeath(self, self.getCombatTracker().getDeathMessage());
        }
    }
}
