package vibe.liteming.dynamicstage.client;

import net.minecraft.client.Minecraft;
import vibe.liteming.dynamicstage.client.flight.StageFlightController;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.client.lod.LodPackDownloadManager;
import vibe.liteming.dynamicstage.client.lod.VoxyLodCollision;
import vibe.liteming.dynamicstage.client.lod.VoxyBackdropRuntime;
import vibe.liteming.dynamicstage.world.StageWorlds;
import vibe.liteming.dynamicstage.stage.StageBoundaryAccess;
import vibe.liteming.dynamicstage.client.editor.StageTemplateEditorState;
import vibe.liteming.dynamicstage.client.gui.StageBrowserState;

public final class StageClientEvents {
    private StageClientEvents() {
    }

    public static void disconnect() {
        LodPackDownloadManager.disconnect();
        VoxyLodCollision.reset();
        ClientStageSession.clearLocal();
        VoxyBackdropRuntime.resetForDisconnect();
        StageTemplateEditorState.clear();
        StageBrowserState.clear();
        StageTransitionManager.clear();
        vibe.liteming.dynamicstage.client.observer.StageObserverCapture.cancelPending("disconnected");
        vibe.liteming.dynamicstage.client.director.StudioCameraController.clearObserverCamera();
        vibe.liteming.dynamicstage.client.director.AuiDirectorEditorBridge.close();
        vibe.liteming.dynamicstage.client.director.ClientDirectorPreview.clear();
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        StageClientClock.tick(mc.isPaused());
        VoxyBackdropRuntime.tickNormalRestore();
        StageTransitionManager.tick();
        if (mc.player == null || mc.level == null) {
            return;
        }
        StageBoundaryAccess.bindClientPlayer(mc.player.getUUID());
        if (StageWorlds.isStageLevel(mc.level)) {
            ClientStageSession.tickBackdropSwitch();
            if (ClientStageSession.activateLodIfNeeded()) {
                StageFlightController.tick();
                VoxyLodCollision.tick();
                ClientStageSession.Snapshot snapshot = ClientStageSession.active();
                if (snapshot != null) {
                    StageTransitionManager.markTargetReady(snapshot.instanceId());
                }
            }
            vibe.liteming.dynamicstage.client.director.DirectorKeybinds.handleTick();
            vibe.liteming.dynamicstage.client.director.DirectorGizmoController.tick();
            vibe.liteming.dynamicstage.client.director.AuiDirectorEditorBridge.tick();
        } else if (ClientStageSession.active() == null) {
            StageFlightController.clear();
            vibe.liteming.dynamicstage.client.director.StudioCameraController.clearObserverCamera();
            vibe.liteming.dynamicstage.client.director.AuiDirectorEditorBridge.close();
        }
    }
}
