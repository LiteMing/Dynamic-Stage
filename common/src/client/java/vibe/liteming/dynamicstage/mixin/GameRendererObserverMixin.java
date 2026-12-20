package vibe.liteming.dynamicstage.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import vibe.liteming.dynamicstage.client.observer.StageObserverCapture;

/** Hooks exact frame-complete points in GameRenderer.render for clean AI observer screenshots. */
@Mixin(GameRenderer.class)
public abstract class GameRendererObserverMixin {

    @Inject(method = "render", at = @At("HEAD"))
    private void dynamicstage$observerRenderHead(float partialTick, long nanoTime, boolean renderLevel,
                                                 CallbackInfo ci) {
        StageObserverCapture.onRenderHead(renderLevel);
    }

    @Inject(method = "render",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(FJLcom/mojang/blaze3d/vertex/PoseStack;)V",
                    shift = At.Shift.AFTER))
    private void dynamicstage$observerAfterRenderLevel(float partialTick, long nanoTime, boolean renderLevel,
                                                       CallbackInfo ci) {
        StageObserverCapture.onAfterRenderLevel();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void dynamicstage$observerRenderTail(float partialTick, long nanoTime, boolean renderLevel,
                                                 CallbackInfo ci) {
        StageObserverCapture.onRenderTail();
    }
}
