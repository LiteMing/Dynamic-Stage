package vibe.liteming.dynamicstage.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import vibe.liteming.dynamicstage.client.director.DirectorGizmoController;

/** Intercepts mouse press/move/scroll for 3D Gizmo and AUI Studio 3D viewport orbit/pan/zoom. */
@Mixin(MouseHandler.class)
public final class MouseHandlerMixin {

    @Shadow private double xpos;
    @Shadow private double ypos;

    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void dynamicstage$onGizmoMousePress(long window, int button, int action, int mods, CallbackInfo ci) {
        if (DirectorGizmoController.onMousePress(this.xpos, this.ypos, button, action, mods)) {
            ci.cancel();
        }
    }

    @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
    private void dynamicstage$onStudioMouseMove(long window, double newX, double newY, CallbackInfo ci) {
        double dx = newX - this.xpos;
        double dy = newY - this.ypos;
        if (DirectorGizmoController.onMouseMove(newX, newY, dx, dy)) {
            this.xpos = newX;
            this.ypos = newY;
            ci.cancel();
        }
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void dynamicstage$onGizmoMouseScroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
        if (DirectorGizmoController.onMouseScroll(this.xpos, this.ypos, yOffset)) {
            ci.cancel();
        }
    }
}
