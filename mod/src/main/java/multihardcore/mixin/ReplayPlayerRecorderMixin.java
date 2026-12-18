package multihardcore.mixin;

import multihardcore.ReplayHotbar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// ServerReplay（中の Arcade）は、記録を数分ごとに区切るときの「スナップショット」にホットバーを入れない。
// Flashback はリプレイの途中から再生するときスナップショットから始めるので、死亡動画（死亡の少し前から）では
// その間に持ち替えたり拾ったりしなかったアイテムが手にもホットバーにも映らない。
// スナップショットの最後に、今のホットバーと選んでいるスロット（と体力・空腹）を書き足す。
// ServerReplay が入っていなければ、このクラスは何もしない（@Pseudo、require = 0）。
@Pseudo
@Mixin(targets = "net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder", remap = false)
abstract class ReplayPlayerRecorderMixin {
    @Inject(method = "takeSnapshot", at = @At("TAIL"), require = 0)
    private void multihardcore$recordHotbar(CallbackInfo info) {
        ReplayHotbar.recordSnapshot(this);
    }
}
