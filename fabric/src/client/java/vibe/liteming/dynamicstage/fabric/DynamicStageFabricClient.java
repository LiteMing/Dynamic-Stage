package vibe.liteming.dynamicstage.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import vibe.liteming.dynamicstage.client.boundary.StageBoundaryRenderer;
import vibe.liteming.dynamicstage.client.command.StageLodClientCommands;
import vibe.liteming.dynamicstage.client.director.DirectorKeybinds;
import vibe.liteming.dynamicstage.client.director.StageDirectorDebugRenderer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import vibe.liteming.dynamicstage.client.StageClientEvents;
import vibe.liteming.dynamicstage.network.DynamicStageClientNetwork;

public final class DynamicStageFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        DynamicStageClientNetwork.register();
        vibe.liteming.dynamicstage.client.observer.StageObserverRuntime.startIfConfigured();
        KeyBindingHelper.registerKeyBinding(DirectorKeybinds.OPEN_STUDIO);
        KeyBindingHelper.registerKeyBinding(DirectorKeybinds.TOGGLE_GIZMO);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                StageLodClientCommands.register(dispatcher));
        ClientTickEvents.END_CLIENT_TICK.register(client -> StageClientEvents.tick());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> StageClientEvents.disconnect());
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (context.matrixStack() != null) {
                StageBoundaryRenderer.render(context.matrixStack(), context.camera());
                StageDirectorDebugRenderer.render(context.matrixStack(), context.camera(),
                        context.tickDelta(), context.projectionMatrix());
            }
        });
    }
}
