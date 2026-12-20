package vibe.liteming.dynamicstage.forge.client;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import vibe.liteming.dynamicstage.DynamicStage;
import vibe.liteming.dynamicstage.client.StageClientEvents;
import vibe.liteming.dynamicstage.client.boundary.StageBoundaryRenderer;
import vibe.liteming.dynamicstage.client.command.StageLodClientCommands;
import vibe.liteming.dynamicstage.client.director.DirectorKeybinds;
import vibe.liteming.dynamicstage.client.director.StageDirectorDebugRenderer;
import vibe.liteming.dynamicstage.network.DynamicStageClientNetwork;

@Mod.EventBusSubscriber(modid = DynamicStage.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ClientForgeEvents {
    static {
        DynamicStageClientNetwork.register();
        vibe.liteming.dynamicstage.client.observer.StageObserverRuntime.startIfConfigured();
    }

    private ClientForgeEvents() {
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        StageClientEvents.disconnect();
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        StageLodClientCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            StageClientEvents.tick();
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            StageBoundaryRenderer.render(event.getPoseStack(), event.getCamera());
            StageDirectorDebugRenderer.render(event.getPoseStack(), event.getCamera(),
                    event.getPartialTick(), event.getProjectionMatrix());
        }
    }

    @Mod.EventBusSubscriber(modid = DynamicStage.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class ModBusEvents {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(DirectorKeybinds.OPEN_STUDIO);
            event.register(DirectorKeybinds.TOGGLE_GIZMO);
        }
    }
}
