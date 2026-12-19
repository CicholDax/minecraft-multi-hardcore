package deathclip.mixin;

import com.moulberry.flashback.playback.ReplayPlayer;
import com.moulberry.flashback.playback.ReplayServer;
import deathclip.DeathClipRenderer;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 書き出し中は、リプレイを見ている観戦者を毎ティック、死んだプレイヤーの視点（1 人称）に付ける（昇天カットでは外す）。
// Flashback は「観戦している相手の UUID」を覚えていて、相手が見えるようになると視点を付け直すので、それを使う。
@Mixin(value = ReplayServer.class, remap = false)
public abstract class ReplayServerSpectateMixin {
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
        // リプレイを見ている観戦者（ふつうは 1 人）ごとに
        for (ServerPlayer player : ((ReplayServer) (Object) this).getPlayerList().getPlayers()) {
            if (player instanceof ReplayPlayer viewer) {
                // 追う相手を死んだプレイヤーにする
                viewer.spectatingUuid = target;
                // 相手がいない間（ワープ直後や死んだ直後）も忘れないようにする
                viewer.spectatingUuidTickCount = 20;
            }
        }
    }
}
