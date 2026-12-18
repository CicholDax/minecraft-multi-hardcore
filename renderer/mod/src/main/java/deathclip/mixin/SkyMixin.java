package deathclip.mixin;

import deathclip.DeathClipRenderer;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 昇天→潜行カットで上空から見下ろしているあいだ、地平線の下の太陽と月を描かない
@Mixin(SkyRenderer.class)
public abstract class SkyMixin {
    @Inject(method = {"renderSun", "renderMoon"}, at = @At("HEAD"), cancellable = true)
    private void deathclip$hideSunAndMoon(CallbackInfo ci) {
        if (DeathClipRenderer.hideSunAndMoon()) {
            ci.cancel();
        }
    }
}
