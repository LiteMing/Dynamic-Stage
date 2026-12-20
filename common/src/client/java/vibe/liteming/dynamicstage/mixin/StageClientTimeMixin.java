package vibe.liteming.dynamicstage.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import vibe.liteming.dynamicstage.client.StageClientTime;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.world.StageWorlds;

@Mixin(ClientLevel.class)
public abstract class StageClientTimeMixin {
    @Shadow
    @Final
    private ClientLevel.ClientLevelData clientLevelData;

    @Inject(method = "setDayTime", at = @At("TAIL"))
    private void dynamicstage$pinStageDayTimeOnSet(long time, CallbackInfo ci) {
        dynamicstage$applyStageDayTime();
    }

    @Inject(method = "tickTime", at = @At("TAIL"))
    private void dynamicstage$pinStageDayTimeOnTick(CallbackInfo ci) {
        dynamicstage$applyStageDayTime();
    }

    private void dynamicstage$applyStageDayTime() {
        ClientLevel level = (ClientLevel) (Object) this;
        ClientStageSession.Snapshot snapshot = ClientStageSession.active();
        if (!StageWorlds.isStageLevel(level) || snapshot == null) {
            return;
        }
        this.clientLevelData.setDayTime(StageClientTime.dayTime(snapshot.clientScene(), level.getGameTime()));
    }
}
