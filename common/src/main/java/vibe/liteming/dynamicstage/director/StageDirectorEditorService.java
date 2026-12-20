package vibe.liteming.dynamicstage.director;

import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import vibe.liteming.dynamicstage.event.StageDirectorEvents;
import vibe.liteming.dynamicstage.flight.StageFlightAssets;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.network.StageDirectorStatePacket;
import vibe.liteming.dynamicstage.stage.StageBoundary;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.stage.StageClock;
import vibe.liteming.dynamicstage.stage.StageInstance;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageSessionData;
import vibe.liteming.dynamicstage.stage.StageSessionManager;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateStore;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OP-only Stage Director editor & live preview service, cleanly separated from the runtime playback engine
 * ({@link StageDirectorManager}). Owns opted-in preview subscribers, typed editor packet handling,
 * dirty-diff hot-reloading, and snapshot broadcasting.
 */
public final class StageDirectorEditorService {

    private static final Set<UUID> PREVIEW_PLAYERS = ConcurrentHashMap.newKeySet();

    private StageDirectorEditorService() {
    }

    public static boolean isPreviewEditor(ServerPlayer player) {
        return player != null && PREVIEW_PLAYERS.contains(player.getUUID()) && player.hasPermissions(2);
    }

    public static void onPlayerLeftStage(ServerPlayer player) {
        if (player != null && PREVIEW_PLAYERS.remove(player.getUUID())) {
            DynamicStageNetwork.sendDirectorState(player, StageDirectorStatePacket.disabled());
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        if (playerId != null) {
            PREVIEW_PLAYERS.remove(playerId);
        }
    }

    public static void onServerStopped() {
        PREVIEW_PLAYERS.clear();
    }

    public static boolean setPreviewEnabled(ServerPlayer player, boolean enabled) {
        if (player == null || !player.hasPermissions(2)) {
            return false;
        }
        if (!enabled) {
            PREVIEW_PLAYERS.remove(player.getUUID());
            DynamicStageNetwork.sendDirectorState(player, StageDirectorStatePacket.disabled());
            return true;
        }
        MinecraftServer server = player.getServer();
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (server == null || session == null) {
            return false;
        }
        PREVIEW_PLAYERS.add(player.getUUID());
        StageDirectorManager.ActiveDirector active = StageDirectorManager.activeDirector(session.instanceId());
        if (active != null) {
            sendPreviewToPlayer(server, active, player);
        } else {
            StageTemplate template = StageDirectorManager.loadTemplateQuietly(server, session.stageId());
            StageDirectorSpec spec = template != null ? template.director() : StageDirectorSpec.EMPTY;
            String firstId = spec.isEmpty() ? "" : spec.segments().get(0).id();
            sendDirectorSnapshot(server, session.instanceId(), session.stageId(), spec, firstId, 0, true, false, player);
        }
        return true;
    }

    public static void handleAction(ServerPlayer player, StageDirectorActionPacket packet) {
        if (player == null || packet == null || !player.hasPermissions(2)) {
            return;
        }
        MinecraftServer server = player.getServer();
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (server == null || session == null) {
            return;
        }
        StageInstance instance = StageSessionData.get(server).findInstance(session.instanceId()).orElse(null);
        if (instance == null) {
            return;
        }
        StageDirectorActionPacket.Payload payload = packet.payload();
        if (payload instanceof StageDirectorActionPacket.RequestState) {
            setPreviewEnabled(player, true);
        } else if (payload instanceof StageDirectorActionPacket.SetPreview sp) {
            setPreviewEnabled(player, sp.enabled());
        } else if (payload instanceof StageDirectorActionPacket.Transport tr) {
            handleTransport(server, instance, tr);
        } else if (payload instanceof StageDirectorActionPacket.UpdateEventTransform uet) {
            handleEventTransform(server, instance, player, uet);
        } else if (payload instanceof StageDirectorActionPacket.SaveDirector sd) {
            handleSaveDirector(server, instance, player, sd);
        } else if (payload instanceof StageDirectorActionPacket.UpdateScene us) {
            handleUpdateScene(server, instance, player, us);
        } else if (payload instanceof StageDirectorActionPacket.UpdateBoundary ub) {
            handleUpdateBoundary(server, instance, player, ub);
        }
    }

    private static void handleTransport(MinecraftServer server, StageInstance instance,
                                        StageDirectorActionPacket.Transport tr) {
        UUID instanceId = instance.instanceId();
        switch (tr.op()) {
            case START, RESTART -> {
                StageTemplate template = StageDirectorManager.loadTemplateQuietly(server, instance.stageId());
                if (template != null && template.hasDirector()) {
                    StageDirectorManager.start(server, instance, template.director(), 0);
                }
            }
            case STOP -> StageDirectorManager.stop(server, instanceId, true);
            case PAUSE -> {
                ensureIdleDirector(server, instance);
                StageDirectorManager.pause(server, instanceId);
            }
            case RESUME -> {
                ensureIdleDirector(server, instance);
                StageDirectorManager.resume(server, instanceId);
            }
            case JUMP -> {
                ensureIdleDirector(server, instance);
                StageDirectorManager.jumpToSegment(server, instanceId, tr.segmentId());
            }
            case SEEK -> {
                ensureIdleDirector(server, instance);
                StageDirectorManager.ActiveDirector director = StageDirectorManager.activeDirector(instanceId);
                if (director != null && !tr.segmentId().isEmpty()
                        && !tr.segmentId().equals(director.currentSegmentId())) {
                    StageDirectorManager.jumpToSegment(server, instanceId, tr.segmentId());
                }
                StageDirectorManager.seek(server, instanceId, tr.tick());
            }
            case PLAY_FROM_HERE -> {
                ensureIdleDirector(server, instance);
                StageDirectorManager.ActiveDirector director = StageDirectorManager.activeDirector(instanceId);
                if (director != null) {
                    if (!tr.segmentId().isEmpty() && !tr.segmentId().equals(director.currentSegmentId())) {
                        StageDirectorManager.jumpToSegment(server, instanceId, tr.segmentId());
                    }
                    StageDirectorManager.seek(server, instanceId, tr.tick());
                    StageDirectorManager.resume(server, instanceId);
                }
            }
            case NONE -> { }
        }
    }

    private static void handleEventTransform(MinecraftServer server, StageInstance instance, ServerPlayer player,
                                             StageDirectorActionPacket.UpdateEventTransform uet) {
        try {
            StageTemplate template = StageTemplateStore.load(server, instance.stageId());
            if (template == null) {
                player.sendSystemMessage(Component.literal("No saved template found for stage '" + instance.stageId() + "'."));
                return;
            }
            StageDirectorSpec.Segment segment = template.director().findSegment(uet.segmentId());
            if (segment == null) return;
            StageDirectorSpec.EventSpec target = segment.events().stream()
                    .filter(e -> e.id().equals(uet.eventId())).findFirst().orElse(null);
            if (target == null) return;
            Vec3 roundedPos = new Vec3(
                    Math.round(uet.pos().x * 100.0D) / 100.0D,
                    Math.round(uet.pos().y * 100.0D) / 100.0D,
                    Math.round(uet.pos().z * 100.0D) / 100.0D);
            StageDirectorSpec.EventSpec updatedEvent = target.withTransform(
                    roundedPos,
                    Math.round(uet.yaw() * 10.0F) / 10.0F,
                    Math.round(uet.pitch() * 10.0F) / 10.0F,
                    uet.tick());
            StageDirectorSpec updatedSpec = template.director().withSegment(segment.withEvent(updatedEvent));
            StageTemplateStore.save(template.withDirector(updatedSpec));
            refreshAfterTemplateEdit(server, instance, updatedSpec);
        } catch (IOException | RuntimeException e) {
            player.sendSystemMessage(Component.literal("Failed to update event point: " + e.getMessage()));
        }
    }

    private static void handleSaveDirector(MinecraftServer server, StageInstance instance, ServerPlayer player,
                                           StageDirectorActionPacket.SaveDirector sd) {
        try {
            StageTemplate template = StageTemplateStore.load(server, instance.stageId());
            if (template == null) {
                player.sendSystemMessage(Component.literal(
                        "No saved template for '" + instance.stageId() + "'. Save it first with /dstage template save."));
                return;
            }
            StageDirectorSpec parsed = sd.directorJson().isBlank()
                    ? StageDirectorSpec.EMPTY
                    : StageDirectorSpec.fromJson(JsonParser.parseString(sd.directorJson()).getAsJsonObject());
            StageTemplateStore.save(template.withDirector(parsed));
            refreshAfterTemplateEdit(server, instance, parsed);
        } catch (IOException | RuntimeException e) {
            player.sendSystemMessage(Component.literal("Failed to save Stage Director: " + e.getMessage()));
        }
    }

    private static void handleUpdateScene(MinecraftServer server, StageInstance instance, ServerPlayer player,
                                          StageDirectorActionPacket.UpdateScene us) {
        try {
            StageSessionManager.setAnchor(player, us.lodAnchor());
            StageSessionManager.setLodBlur(player, Math.max(0.0F, Math.min(StageClientScene.MAX_BLUR_RADIUS, us.lodBlurRadius())));
            StageSessionManager.setSkyMode(player, us.skyMode());
            StageSessionManager.setClientTime(player, StageClientScene.TimeMode.FIXED,
                    Math.floorMod(us.dayTime(), 24_000L), 0L);
            if (Float.isFinite(us.lodMovementScale()) && us.lodMovementScale() >= StageClientScene.MIN_LOD_MOVEMENT_SCALE) {
                float clampedScale = Math.min(StageClientScene.MAX_LOD_MOVEMENT_SCALE, us.lodMovementScale());
                StageSessionManager.setLodMovementScale(player, clampedScale);
            }
            StageTemplate template = StageTemplateStore.load(server, instance.stageId());
            if (template != null) {
                StageSession updatedSession = StageSessionManager.get(player).orElse(null);
                StageClientScene updatedScene = updatedSession != null ? updatedSession.clientScene() : template.clientScene();
                StageTemplateStore.save(template.withSceneAndAnchor(us.lodAnchor(), updatedScene));
            }
            StageDirectorManager.ActiveDirector active = StageDirectorManager.activeDirector(instance.instanceId());
            if (active != null) {
                broadcastPreview(server, active);
            } else if (PREVIEW_PLAYERS.contains(player.getUUID())) {
                setPreviewEnabled(player, true);
            }
        } catch (IOException | RuntimeException e) {
            player.sendSystemMessage(Component.literal("Failed to update stage scene: " + e.getMessage()));
        }
    }

    private static void handleUpdateBoundary(MinecraftServer server, StageInstance instance, ServerPlayer player,
                                             StageDirectorActionPacket.UpdateBoundary ub) {
        try {
            int w = Math.max(StageBoundary.MIN_HORIZONTAL_SIZE, Math.min(StageBoundary.MAX_HORIZONTAL_SIZE, ub.width()));
            int d = Math.max(StageBoundary.MIN_HORIZONTAL_SIZE, Math.min(StageBoundary.MAX_HORIZONTAL_SIZE, ub.depth()));
            int h = Math.max(StageBoundary.MIN_HEIGHT, Math.min(StageBoundary.MAX_HEIGHT, ub.height()));
            int color = ub.color() < 0 ? StageBoundary.UNSET_COLOR : (ub.color() & 0xFFFFFF);
            StageBoundary boundary = new StageBoundary(w, d, h, color);

            StageTemplate template = StageTemplateStore.load(server, instance.stageId());
            if (template != null) {
                StageTemplateStore.save(template.withBoundarySettings(boundary, ub.boundaryBarrier(), ub.confineEntities()));
            }
            StageSessionManager.setBoundary(player, boundary, ub.boundaryBarrier(), ub.confineEntities());

            StageDirectorManager.ActiveDirector active = StageDirectorManager.activeDirector(instance.instanceId());
            if (active != null) {
                broadcastPreview(server, active);
            } else if (PREVIEW_PLAYERS.contains(player.getUUID())) {
                setPreviewEnabled(player, true);
            }
        } catch (IOException | RuntimeException e) {
            player.sendSystemMessage(Component.literal("Failed to update stage boundary: " + e.getMessage()));
        }
    }

    private static void ensureIdleDirector(MinecraftServer server, StageInstance instance) {
        if (StageDirectorManager.activeDirector(instance.instanceId()) != null) {
            return;
        }
        StageTemplate template = StageDirectorManager.loadTemplateQuietly(server, instance.stageId());
        if (template == null || !template.hasDirector()) {
            return;
        }
        StageDirectorManager.ActiveDirector idle = StageDirectorManager.registerIdleDirector(instance, template.director());
        StageDirectorSpec.Segment first = idle.currentSegment();
        if (first != null) {
            StageDirectorManager.applySegmentMovementScale(server, idle, first);
            StageDirectorManager.applySegmentFlightAtTick(server, idle, first, 0, true);
            StageDirectorManager.applyBackdropEffectsAtTick(server, idle, first, 0, true);
            StageDirectorManager.applyAutomationCurvesAtTick(server, idle, first, 0, true);
        }
    }

    /**
     * Diff-aware hot-reload after an editor mutation: only re-installs flight assets, effects, automation curves,
     * or music for the specific sub-domains that actually changed.
     */
    public static void refreshAfterTemplateEdit(MinecraftServer server, StageInstance instance,
                                                StageDirectorSpec updatedSpec) {
        if (server == null || instance == null || updatedSpec == null) {
            return;
        }
        StageDirectorManager.ActiveDirector existing = StageDirectorManager.activeDirector(instance.instanceId());
        if (updatedSpec.isEmpty()) {
            StageDirectorManager.stop(server, instance.instanceId(), false);
            return;
        }
        if (existing == null) {
            StageDirectorManager.ActiveDirector idle = StageDirectorManager.registerIdleDirector(instance, updatedSpec);
            StageDirectorSpec.Segment first = idle.currentSegment();
            if (first != null) {
                StageDirectorManager.applySegmentMovementScale(server, idle, first);
                StageDirectorManager.applySegmentFlightAtTick(server, idle, first, 0, true);
                StageDirectorManager.applyBackdropEffectsAtTick(server, idle, first, 0, true);
                StageDirectorManager.applyAutomationCurvesAtTick(server, idle, first, 0, true);
            }
            broadcastPreview(server, idle);
            return;
        }
        StageDirectorSpec.Segment prev = existing.currentSegment();
        List<StageDirectorSpec.FlightClip> prevClips = prev == null ? List.of() : prev.flightClips();
        List<StageDirectorSpec.BackdropEffectClip> prevEffects = prev == null ? List.of() : prev.backdropEffects();
        List<StageDirectorSpec.ScaleKeyframe> prevScaleKeys = prev == null ? List.of() : prev.scaleKeys();
        List<StageDirectorSpec.BoundaryKeyframe> prevBoundaryKeys = prev == null ? List.of() : prev.boundaryKeys();
        StageDirectorSpec.MusicSpec prevMusic = prev == null ? null : prev.music();
        Float prevScale = prev == null ? null : prev.lodMovementScale();

        String currentId = existing.currentSegmentId();
        existing.spec = updatedSpec;
        int idx = updatedSpec.indexOfSegment(currentId);
        existing.segmentIndex = idx >= 0 ? idx : 0;
        StageDirectorSpec.Segment updated = existing.currentSegment();

        if (updated != null) {
            if (!Objects.equals(prevScale, updated.lodMovementScale())) {
                StageDirectorManager.applySegmentMovementScale(server, existing, updated);
            }
            if (!Objects.equals(prevClips, updated.flightClips())) {
                if (updated.flightClips().isEmpty()) {
                    StageSessionManager.clearInstanceFlight(server, existing.instanceId,
                            StageClientScene.Transition.INSTANT, 0);
                } else {
                    StageDirectorManager.applySegmentFlightAtTick(server, existing, updated, existing.segmentTick, true);
                }
            }
            if (!Objects.equals(prevEffects, updated.backdropEffects())) {
                StageDirectorManager.applyBackdropEffectsAtTick(server, existing, updated, existing.segmentTick, true);
            }
            if (!Objects.equals(prevScaleKeys, updated.scaleKeys())
                    || !Objects.equals(prevBoundaryKeys, updated.boundaryKeys())) {
                StageDirectorManager.applyAutomationCurvesAtTick(server, existing, updated, existing.segmentTick, true);
            }
            if (!Objects.equals(prevMusic, updated.music())) {
                List<ServerPlayer> members = StageDirectorManager.onlineMembersInStage(server, existing.instanceId, true);
                if (!members.isEmpty()) {
                    long gameTime = server.overworld().getGameTime();
                    StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                            existing.instanceId, existing.stageId, updated.id(),
                            updated.music(), updated.music() == null, members, gameTime));
                    StageDirectorTelemetry.recordMusicDispatched(existing.instanceId, updated.id(),
                            existing.segmentTick, updated.music(), updated.music() == null, members.size(), gameTime);
                }
            }
        }
        broadcastPreview(server, existing);
    }

    static void broadcastPreview(MinecraftServer server, StageDirectorManager.ActiveDirector director) {
        for (StageSession member : StageSessionData.get(server).members(director.instanceId)) {
            if (!PREVIEW_PLAYERS.contains(member.playerId())) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(member.playerId());
            if (player != null && player.hasPermissions(2)) {
                sendPreviewToPlayer(server, director, player);
            }
        }
    }

    static void broadcastPreviewDisabled(MinecraftServer server, UUID instanceId) {
        for (StageSession member : StageSessionData.get(server).members(instanceId)) {
            if (!PREVIEW_PLAYERS.contains(member.playerId())) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(member.playerId());
            if (player != null) {
                DynamicStageNetwork.sendDirectorState(player, StageDirectorStatePacket.disabled());
            }
        }
    }

    static void sendPreviewToPlayer(MinecraftServer server, StageDirectorManager.ActiveDirector director,
                                    ServerPlayer player) {
        sendDirectorSnapshot(server, director.instanceId, director.stageId, director.spec,
                director.currentSegmentId(), director.segmentTick, director.paused, director.running, player);
    }

    private static void sendDirectorSnapshot(MinecraftServer server, UUID instanceId, String stageId,
                                             StageDirectorSpec spec, String segmentId, int segmentTick,
                                             boolean paused, boolean running, ServerPlayer player) {
        long gameTime = StageClock.serverNow(server);
        StageInstance instance = StageSessionData.get(server).findInstance(instanceId).orElse(null);
        ResourceLocation lodPack = instance != null
                ? instance.lodPackId() : new ResourceLocation("dynamicstage", "none");
        BlockPos anchor = instance != null ? instance.lodAnchor() : BlockPos.ZERO;
        StageClientScene scene = instance != null ? instance.clientScene() : StageClientScene.defaults(6000L, gameTime);
        String json = spec.isEmpty() ? "" : spec.toJson().toString();
        StageBoundary boundary = instance != null ? instance.boundary() : StageBoundary.defaults();
        StageTemplate template = StageDirectorManager.loadTemplateQuietly(server, stageId);
        boolean barrier = template == null || template.boundaryBarrier();
        boolean confine = instance != null ? instance.confineEntities() : (template == null || template.confineEntities());
        DynamicStageNetwork.sendDirectorState(player, new StageDirectorStatePacket(
                true, instanceId, stageId, segmentId, segmentTick, gameTime, paused, running,
                json, lodPack, anchor, scene.lodBlurRadius(), scene.skyMode(), scene.timeBaseDayTime(),
                StageFlightAssets.listLibraryFlights(), scene.lodMovementScale(),
                boundary.width(), boundary.depth(), boundary.height(), boundary.color(), barrier, confine));
    }
}
