package deathclip.mixin;

import deathclip.DeathClipRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 昇天→潜行カットのあいだ、霧の距離をカメラの高さに合わせる（四角く切れた地形の端を見せないため）
@Mixin(FogRenderer.class)
public abstract class FogMixin {
    @Inject(method = "setupFog", at = @At("RETURN"))
    private void deathclip$flightFog(Camera camera, int renderDistance, DeltaTracker deltaTracker, float darkness,
                                     ClientLevel level, CallbackInfoReturnable<FogData> cir) {
        DeathClipRenderer.adjustFog(cir.getReturnValue(), camera.position(), camera.xRot());
    }
}
