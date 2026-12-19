package deathclip.mixin;

import deathclip.DeathClipRenderer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 書き出し中は、岩盤の下側の面を描かない。
// 奈落から見上げたとき、ワールドの底の岩盤が黒い床になって、上の洞窟や拠点を隠してしまうため。
@Mixin(Block.class)
public abstract class BedrockFloorMixin {
    @Inject(method = "shouldRenderFace", at = @At("HEAD"), cancellable = true)
    private static void deathclip$hideBedrockFloor(BlockState state, BlockState neighbor, Direction direction,
                                                   CallbackInfoReturnable<Boolean> cir) {
        if (direction == Direction.DOWN && DeathClipRenderer.active() && state.is(Blocks.BEDROCK)) {
            cir.setReturnValue(false);
        }
    }
}
