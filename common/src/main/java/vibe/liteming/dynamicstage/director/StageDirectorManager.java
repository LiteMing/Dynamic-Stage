package vibe.liteming.dynamicstage.director;

import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vibe.liteming.dynamicstage.event.StageDirectorEvents;
import vibe.liteming.dynamicstage.flight.StageFlightAssets;
import vibe.liteming.dynamicstage.flight.StageFlightCodec;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.stage.StageClock;
import vibe.liteming.dynamicstage.stage.StageInstance;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageSessionData;
import vibe.liteming.dynamicstage.stage.StageSessionManager;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateStore;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-authoritative runtime for two-level stage directors (segments + local timelines).
 *
 * <p>Lifecycle discipline:
 * <ul>
 *   <li>Stops cleanly BEFORE arena snapshots discard entities so cleanup never triggers CLEARED.</li>
 *   <li>Skips ticking whenever zero online members of the instance are in STG_STAGE.</li>
 *   <li>Re-anchors flightStartGameTime on resume/seek so LOD backdrops never teleport on unpause.</li>
 *   <li>Pushes DIRECTOR_STATE snapshots only on state transitions/edits to opted-in OP editors.</li>
 * </ul></p>
 */
public final class StageDirectorManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(StageDirectorManager.class);
    private static final Map<UUID, ActiveDirector> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<UUID, UUID> ENTITY_TO_INSTANCE = new ConcurrentHashMap<>();
    private static final List<WaitCondition> WAITERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    private StageDirectorManager() {
    }

    @Nullable
    static ActiveDirector activeDirector(UUID instanceId) {
        return ACTIVE.get(instanceId);
    }

    static ActiveDirector registerIdleDirector(StageInstance instance, StageDirectorSpec spec) {
        ActiveDirector idle = new ActiveDirector(instance.instanceId(), instance.stageId(),
                instance.stageOrigin(), spec);
        idle.paused = true;
        idle.running = true;
        ACTIVE.put(instance.instanceId(), idle);
        return idle;
    }

    public static boolean hasActiveDirector(UUID instanceId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        return director != null && !director.spec.isEmpty();
    }

    public static void onPlayerEntered(MinecraftServer server, StageInstance instance,
                                       ServerPlayer player, boolean instanceCreated) {
        if (server == null || instance == null || player == null) {
            return;
        }
        ActiveDirector existing = ACTIVE.get(instance.instanceId());
        if (existing != null) {
            emitActiveMusicToPlayer(server, existing, player);
            if (StageDirectorEditorService.isPreviewEditor(player)) {
                StageDirectorEditorService.sendPreviewToPlayer(server, existing, player);
            }
            return;
        }
        StageTemplate template = loadTemplateQuietly(server, instance.stageId());
        if (template == null || !template.hasDirector()) {
            return;
        }
        if (template.director().autoStart() && (instanceCreated || ACTIVE.get(instance.instanceId()) == null)) {
            start(server, instance, template.director(), 0);
        }
    }

    public static void onPlayerLeft(MinecraftServer server, UUID instanceId, ServerPlayer player) {
        if (player == null) {
            return;
        }
        StageDirectorEditorService.onPlayerLeftStage(player);
        if (server == null || instanceId == null) {
            return;
        }
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director != null) {
            StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                    instanceId, director.stageId, director.currentSegmentId(),
                    null, true, List.of(player), server.overworld().getGameTime()));
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        StageDirectorEditorService.onPlayerLogout(playerId);
    }

    public static boolean start(MinecraftServer server, StageInstance instance,
                                StageDirectorSpec spec, int startSegmentIndex) {
        if (server == null || instance == null || spec == null || spec.isEmpty()) {
            return false;
        }
        int clamped = Math.max(0, Math.min(spec.segments().size() - 1, startSegmentIndex));
        stop(server, instance.instanceId(), true);
        ActiveDirector director = new ActiveDirector(instance.instanceId(), instance.stageId(),
                instance.stageOrigin(), spec);
        ACTIVE.put(instance.instanceId(), director);
        long gameTime = StageClock.serverNow(server);
        StageDirectorTelemetry.beginRun(instance.instanceId(), instance.stageId(), gameTime);
        enterSegment(server, director, clamped, "");
        return true;
    }

    public static void stop(MinecraftServer server, UUID instanceId, boolean discardSpawned) {
        ActiveDirector removed = ACTIVE.remove(instanceId);
        if (removed == null) {
            return;
        }
        failWaitersFor(instanceId, "director_stopped");
        cleanupTrackedEntities(server, removed, discardSpawned);
        if (server != null) {
            List<ServerPlayer> members = onlineMembersInStage(server, instanceId, true);
            if (!members.isEmpty()) {
                long gameTime = server.overworld().getGameTime();
                StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                        instanceId, removed.stageId, removed.currentSegmentId(),
                        null, true, members, gameTime));
                StageDirectorTelemetry.recordMusicDispatched(instanceId, removed.currentSegmentId(),
                        removed.segmentTick, null, true, members.size(), gameTime);
            }
            StageDirectorEditorService.broadcastPreviewDisabled(server, instanceId);
        }
    }

    public static void onServerStopped() {
        ACTIVE.clear();
        ENTITY_TO_INSTANCE.clear();
        StageDirectorEditorService.onServerStopped();
        for (WaitCondition w : List.copyOf(WAITERS)) {
            w.future.complete("server_stopped");
        }
        WAITERS.clear();
        StageDirectorTelemetry.clearAll();
    }

    public static void tick(MinecraftServer server) {
        if (server == null || ACTIVE.isEmpty()) {
            return;
        }
        ServerLevel stageLevel = server.getLevel(StageWorlds.STG_STAGE);
        if (stageLevel == null) {
            return;
        }
        StageSessionData data = StageSessionData.get(server);
        for (ActiveDirector director : List.copyOf(ACTIVE.values())) {
            StageInstance instance = data.findInstance(director.instanceId).orElse(null);
            if (instance == null) {
                stop(server, director.instanceId, false);
                continue;
            }
            if (!director.running || director.paused) {
                evaluateWaiters(server, director);
                continue;
            }
            List<ServerPlayer> players = onlineMembersInStage(server, director.instanceId, false);
            if (players.isEmpty()) {
                boolean hasOpPreviewEditor = onlineMembersInStage(server, director.instanceId, true).stream()
                        .anyMatch(StageDirectorEditorService::isPreviewEditor);
                if (!hasOpPreviewEditor) {
                    continue;
                }
            }
            tickDirector(server, stageLevel, instance, director, players);
            evaluateWaiters(server, director);
        }
    }

    private static void tickDirector(MinecraftServer server, ServerLevel stageLevel, StageInstance instance,
                                     ActiveDirector director, List<ServerPlayer> players) {
        StageDirectorSpec.Segment segment = director.currentSegment();
        if (segment == null) {
            director.running = false;
            return;
        }
        net.minecraft.world.phys.AABB arenaBounds = instance.boundary().bounds(director.stageOrigin);
        // Refresh loaded tracked entity positions and prune any entities removed silently.
        if (director.segmentTick % 10 == 0) {
            reconcileTrackedEntities(stageLevel, instance, arenaBounds, director);
        } else if (instance.confineEntities()) {
            confineTrackedEntities(stageLevel, instance, director);
        }
        // Evaluate triggers for this tick.
        for (StageDirectorSpec.TriggerSpec trigger : segment.triggers()) {
            if (!director.firedTriggers.contains(trigger.id()) && matchesAnyPlayer(trigger, director.stageOrigin, players)) {
                director.firedTriggers.add(trigger.id());
            }
        }
        // Fire due multi-clip flight cuts on Track 1.
        for (StageDirectorSpec.FlightClip clip : segment.flightClips()) {
            if (director.segmentTick >= clip.atTick() && director.firedFlightClips.add(clip.id())) {
                applyFlightRef(server, director, segment.id(), clip.flight(), clip.atTick(), false);
            }
        }
        // Apply scheduled backdrop transitions, background blur, movement scale & boundary automation curves.
        applyBackdropEffectsAtTick(server, director, segment, director.segmentTick, false);
        applyAutomationCurvesAtTick(server, director, segment, director.segmentTick, false);
        // Fire due events.
        for (StageDirectorSpec.EventSpec event : segment.events()) {
            if (!event.triggerId().isEmpty() && !director.firedTriggers.contains(event.triggerId())) {
                continue;
            }
            int fired = director.eventFireCounts.getOrDefault(event.id(), 0);
            while (fired < event.repeatCount()) {
                int dueTick = event.atTick() + fired * event.repeatIntervalTicks();
                if (director.segmentTick < dueTick) {
                    break;
                }
                fireEvent(server, stageLevel, arenaBounds, director, segment, event, players);
                fired++;
                director.eventFireCounts.put(event.id(), fired);
            }
        }
        // Check segment advance condition (complex branching/skipping belongs to external scripts via StageDirectorApi).
        String advanceCause = evaluateAdvance(director, segment, players);
        if (advanceCause != null) {
            advanceSegment(server, director, segment, advanceCause);
            return;
        }
        director.segmentTick++;
        director.totalRunTicks++;
    }

    @Nullable
    private static String evaluateAdvance(ActiveDirector director, StageDirectorSpec.Segment segment,
                                          List<ServerPlayer> players) {
        if (segment.advanceTimeoutTicks() > 0 && director.segmentTick >= segment.advanceTimeoutTicks()) {
            return "TIMEOUT";
        }
        return switch (segment.advance()) {
            case TIMER -> director.segmentTick >= segment.durationTicks() ? "TIMER" : null;
            case CLEARED -> (allSpawnsFired(director, segment, null) && countAlive(director, null) == 0)
                    ? "CLEARED" : null;
            case OBJECTIVE_DEFEATED -> (allSpawnsFired(director, segment, StageDirectorSpec.EventSpec.Role.OBJECTIVE)
                    && countAlive(director, StageDirectorSpec.EventSpec.Role.OBJECTIVE) == 0)
                    ? "OBJECTIVE_DEFEATED" : null;
            case ENTER_BOX -> {
                if (segment.advanceTriggerId().isEmpty()) {
                    yield null;
                }
                if (director.firedTriggers.contains(segment.advanceTriggerId())) {
                    yield "ENTER_BOX";
                }
                for (StageDirectorSpec.TriggerSpec trigger : segment.triggers()) {
                    if (trigger.id().equals(segment.advanceTriggerId())
                            && matchesAnyPlayer(trigger, director.stageOrigin, players)) {
                        director.firedTriggers.add(trigger.id());
                        yield "ENTER_BOX";
                    }
                }
                yield null;
            }
            case SIGNAL -> !director.receivedSignals.isEmpty() ? "SIGNAL" : null;
        };
    }

    private static boolean allSpawnsFired(ActiveDirector director, StageDirectorSpec.Segment segment,
                                          @Nullable StageDirectorSpec.EventSpec.Role requiredRole) {
        boolean hasDirectSpawns = segment.events().stream()
                .anyMatch(e -> e.kind() == StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY
                        && (requiredRole == null || e.role() == requiredRole));
        boolean foundAny = false;
        for (StageDirectorSpec.EventSpec event : segment.events()) {
            boolean counts = false;
            if (event.kind() == StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY) {
                counts = (requiredRole == null || event.role() == requiredRole);
            } else if (event.kind() == StageDirectorSpec.EventSpec.Kind.CUE) {
                if (requiredRole != null) {
                    counts = event.role() == requiredRole;
                } else {
                    counts = !hasDirectSpawns || event.role() != StageDirectorSpec.EventSpec.Role.MOB;
                }
            }
            if (!counts) {
                continue;
            }
            foundAny = true;
            if (director.eventFireCounts.getOrDefault(event.id(), 0) < event.repeatCount()) {
                return false;
            }
        }
        return foundAny;
    }

    private static int countAlive(ActiveDirector director,
                                  @Nullable StageDirectorSpec.EventSpec.Role requiredRole) {
        int alive = 0;
        for (TrackedEntity tracked : director.trackedEntities.values()) {
            if (tracked.defeated) {
                continue;
            }
            if (requiredRole != null && tracked.role != requiredRole) {
                continue;
            }
            alive++;
        }
        return alive;
    }

    private static void advanceSegment(MinecraftServer server, ActiveDirector director,
                                       StageDirectorSpec.Segment current, String cause) {
        String nextId = current.nextSegmentId();
        int nextIndex;
        if ("end".equalsIgnoreCase(nextId)) {
            nextIndex = -1;
        } else if (nextId != null && !nextId.isEmpty()) {
            nextIndex = director.spec.indexOfSegment(nextId);
        } else {
            nextIndex = director.segmentIndex + 1;
            if (nextIndex >= director.spec.segments().size()) {
                nextIndex = -1;
            }
        }
        long gameTime = StageClock.serverNow(server);
        String resolvedNextId = nextIndex < 0 ? "end" : director.spec.segments().get(nextIndex).id();
        StageDirectorTelemetry.recordSegmentAdvance(director.instanceId, current.id(), director.segmentTick,
                cause, resolvedNextId, gameTime);
        if (nextIndex < 0) {
            director.running = false;
            List<ServerPlayer> members = onlineMembersInStage(server, director.instanceId, true);
            StageDirectorTelemetry.recordStageComplete(director.instanceId, current.id(), director.segmentTick, gameTime);
            StageDirectorEvents.postSegment(new StageDirectorEvents.SegmentEvent(
                    director.instanceId, director.stageId, current.id(), current.id(),
                    director.segmentIndex, true, members, gameTime));
            StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                    director.instanceId, director.stageId, current.id(), null, true, members, gameTime));
            StageDirectorTelemetry.recordMusicDispatched(director.instanceId, current.id(), director.segmentTick,
                    null, true, members.size(), gameTime);
            StageDirectorEditorService.broadcastPreview(server, director);
            return;
        }
        boolean selfLoop = (nextIndex == director.segmentIndex);
        enterSegment(server, director, nextIndex, current.id(), selfLoop);
    }

    private static void enterSegment(MinecraftServer server, ActiveDirector director,
                                     int segmentIndex, String previousSegmentId) {
        enterSegment(server, director, segmentIndex, previousSegmentId, false);
    }

    private static void enterSegment(MinecraftServer server, ActiveDirector director,
                                     int segmentIndex, String previousSegmentId, boolean preserveTrackedOnSelfLoop) {
        director.segmentIndex = segmentIndex;
        director.segmentTick = 0;
        director.running = true;
        director.firedTriggers.clear();
        director.eventFireCounts.clear();
        director.receivedSignals.clear();
        director.firedFlightClips.clear();
        director.firedVisibilityEffects.clear();
        director.activeFlightClipId = "";
        director.lastAppliedEffectBlur = Float.NaN;
        director.lastAppliedAnimatedScale = Float.NaN;
        if (!preserveTrackedOnSelfLoop) {
            clearTrackingReferencesOnly(director);
        }

        StageDirectorSpec.Segment segment = director.currentSegment();
        if (segment == null) {
            director.running = false;
            return;
        }
        long gameTime = StageClock.serverNow(server);
        StageDirectorTelemetry.recordSegmentEnter(director.instanceId, segment.id(), segmentIndex,
                previousSegmentId, gameTime);
        applySegmentMovementScale(server, director, segment);
        if (!(preserveTrackedOnSelfLoop && isContinuousEndlessSingleFlight(segment))) {
            applySegmentFlightAtTick(server, director, segment, 0, false);
        }
        applyBackdropEffectsAtTick(server, director, segment, 0, true);
        applyAutomationCurvesAtTick(server, director, segment, 0, true);

        List<ServerPlayer> members = onlineMembersInStage(server, director.instanceId, true);
        StageDirectorEvents.postSegment(new StageDirectorEvents.SegmentEvent(
                director.instanceId, director.stageId, segment.id(), previousSegmentId,
                segmentIndex, false, members, gameTime));
        if (segment.music() != null && !members.isEmpty()) {
            StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                    director.instanceId, director.stageId, segment.id(), segment.music(),
                    false, members, gameTime));
            StageDirectorTelemetry.recordMusicDispatched(director.instanceId, segment.id(), 0,
                    segment.music(), false, members.size(), gameTime);
        }
        StageDirectorEditorService.broadcastPreview(server, director);
    }

    private static boolean isContinuousEndlessSingleFlight(StageDirectorSpec.Segment segment) {
        List<StageDirectorSpec.FlightClip> clips = segment.flightClips();
        if (clips.size() != 1 || clips.get(0).atTick() != 0) {
            return false;
        }
        StageDirectorSpec.FlightRef fl = clips.get(0).flight();
        if (fl.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && fl.preset() != null) {
            return fl.preset().loop() < 0;
        }
        if (fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && fl.keyframes() != null) {
            return fl.keyframes().loop() < 0;
        }
        return false;
    }

    static void applyAutomationCurvesAtTick(MinecraftServer server, ActiveDirector director,
                                            StageDirectorSpec.Segment segment, int segmentTick,
                                            boolean resetMode) {
        StageTemplate template = loadTemplateQuietly(server, director.stageId);
        // 1. Keyframed LOD movement scale curve (scale_keys)
        if (!segment.scaleKeys().isEmpty()) {
            float fallback = segment.lodMovementScale() != null ? segment.lodMovementScale()
                    : (template != null ? template.clientScene().lodMovementScale() : 1.0F);
            float sampled = StageDirectorSpec.ScaleKeyframe.sampleAt(segment.scaleKeys(), segmentTick, fallback);
            if (resetMode || Float.isNaN(director.lastAppliedAnimatedScale)
                    || Math.abs(sampled - director.lastAppliedAnimatedScale) >= 0.02F) {
                StageSessionManager.setInstanceLodMovementScale(server, director.instanceId, sampled);
                director.lastAppliedAnimatedScale = sampled;
            }
        } else if (resetMode && !Float.isNaN(director.lastAppliedAnimatedScale)) {
            director.lastAppliedAnimatedScale = Float.NaN;
            applySegmentMovementScale(server, director, segment);
        }

        // 2. Keyframed arena boundary curve (boundary_keys)
        if (!segment.boundaryKeys().isEmpty()) {
            vibe.liteming.dynamicstage.stage.StageBoundary base = template != null
                    ? template.boundary() : vibe.liteming.dynamicstage.stage.StageBoundary.defaults();
            vibe.liteming.dynamicstage.stage.StageBoundary sampled =
                    StageDirectorSpec.BoundaryKeyframe.sampleAt(segment.boundaryKeys(), segmentTick, base);
            boolean clearOnce = !director.clearedBarrierForAnimation;
            if (clearOnce) {
                director.clearedBarrierForAnimation = true;
            }
            StageSessionManager.setInstanceAnimatedBoundary(server, director.instanceId, sampled, clearOnce);
        } else if (resetMode && director.clearedBarrierForAnimation && template != null) {
            StageSessionManager.setInstanceAnimatedBoundary(server, director.instanceId, template.boundary(), false);
        }
    }

    static void applySegmentMovementScale(MinecraftServer server, ActiveDirector director,
                                          StageDirectorSpec.Segment segment) {
        Float override = segment.lodMovementScale();
        float targetScale;
        if (override != null) {
            targetScale = override;
        } else {
            StageTemplate template = loadTemplateQuietly(server, director.stageId);
            if (template == null) {
                return;
            }
            targetScale = template.clientScene().lodMovementScale();
        }
        StageSessionManager.setInstanceLodMovementScale(server, director.instanceId, targetScale);
    }

    static void applySegmentFlightAtTick(MinecraftServer server, ActiveDirector director,
                                         StageDirectorSpec.Segment segment, int segmentTick,
                                         boolean seekMode) {
        List<StageDirectorSpec.FlightClip> clips = segment.flightClips();
        if (clips.isEmpty()) {
            return;
        }
        director.firedFlightClips.clear();
        StageDirectorSpec.FlightClip activeClip = null;
        for (StageDirectorSpec.FlightClip clip : clips) {
            if (clip.atTick() <= segmentTick) {
                director.firedFlightClips.add(clip.id());
                activeClip = clip;
            }
        }
        if (activeClip == null) {
            director.activeFlightClipId = "";
            StageSessionManager.clearInstanceFlight(server, director.instanceId,
                    StageClientScene.Transition.INSTANT, 0);
            return;
        }
        director.activeFlightClipId = activeClip.id();
        applyFlightRef(server, director, segment.id(), activeClip.flight(), activeClip.atTick(), seekMode);
    }

    private static void applyFlightRef(MinecraftServer server, ActiveDirector director,
                                       String segmentId, StageDirectorSpec.FlightRef ref,
                                       int clipStartTick, boolean seekMode) {
        if (ref == null) {
            return;
        }
        try {
            if (ref.kind() == StageDirectorSpec.FlightRef.Kind.CLEAR) {
                StageSessionManager.clearInstanceFlight(server, director.instanceId,
                        seekMode ? StageClientScene.Transition.INSTANT : ref.transition(),
                        seekMode ? 0 : ref.transitionTicks());
                return;
            }
            byte[] sceneJson;
            if (ref.kind() == StageDirectorSpec.FlightRef.Kind.LIBRARY) {
                sceneJson = StageFlightAssets.readLibraryJson(ref.flightName());
            } else if (ref.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES) {
                StageFlightCodec.Scene compiled = vibe.liteming.dynamicstage.flight.StageFlightKeyframes.compile(ref.keyframes());
                sceneJson = compiled.json();
            } else {
                StageFlightCodec.Scene compiled = StageFlightPresets.compile(ref.preset());
                sceneJson = compiled.json();
            }
            StageFlightAssets.Asset asset = StageFlightAssets.install(
                    server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT),
                    director.stageId, sceneJson);
            long baseTime = StageClock.serverNow(server);
            if (seekMode) {
                long elapsedInClip = Math.max(0L, director.segmentTick - clipStartTick);
                StageSessionManager.applyInstanceFlight(server, director.instanceId, asset,
                        StageClientScene.Transition.INSTANT, 0, Math.max(0L, baseTime - elapsedInClip));
            } else {
                long startDelay = ref.transition() == StageClientScene.Transition.INSTANT
                        ? 0L : Math.max(1L, ref.transitionTicks() / 2L);
                StageSessionManager.applyInstanceFlight(server, director.instanceId, asset,
                        ref.transition(), ref.transitionTicks(), baseTime + startDelay);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Stage director failed to apply flight for stage '{}' segment '{}': {}",
                    director.stageId, segmentId, e.getMessage());
        }
    }

    static void applyBackdropEffectsAtTick(MinecraftServer server, ActiveDirector director,
                                           StageDirectorSpec.Segment segment, int segmentTick,
                                           boolean resetMode) {
        List<StageDirectorSpec.BackdropEffectClip> effects = segment.backdropEffects();
        StageTemplate template = loadTemplateQuietly(server, director.stageId);
        float baseBlur = template != null ? template.clientScene().lodBlurRadius() : 0.0F;
        boolean baseVisible = template == null || template.clientScene().lodVisible();

        if (effects.isEmpty()) {
            if (resetMode && !Float.isNaN(director.lastAppliedEffectBlur)) {
                StageSessionManager.setInstanceLodBlur(server, director.instanceId, baseBlur);
                director.lastAppliedEffectBlur = Float.NaN;
            }
            return;
        }

        // 1. Evaluate additive background blur envelope across all BLUR clips.
        float extraBlur = 0.0F;
        for (StageDirectorSpec.BackdropEffectClip fx : effects) {
            if (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR) {
                extraBlur = Math.max(extraBlur, fx.sampleBlurAt(segmentTick));
            }
        }
        float targetBlur = Math.min(StageClientScene.MAX_BLUR_RADIUS, baseBlur + extraBlur);
        if (resetMode || Float.isNaN(director.lastAppliedEffectBlur)
                || Math.abs(targetBlur - director.lastAppliedEffectBlur) >= 0.15F
                || (extraBlur == 0.0F && Math.abs(director.lastAppliedEffectBlur - baseBlur) >= 0.05F)) {
            StageSessionManager.setInstanceLodBlur(server, director.instanceId, targetBlur);
            director.lastAppliedEffectBlur = targetBlur;
        }

        // 2. Evaluate FADE_OUT / FADE_IN visibility layers (camera cut transitions use FlightRef.transition directly).
        if (resetMode) {
            director.firedVisibilityEffects.clear();
            boolean vis = baseVisible;
            for (StageDirectorSpec.BackdropEffectClip fx : effects) {
                if (fx.atTick() <= segmentTick
                        && (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_OUT
                        || fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN)) {
                    director.firedVisibilityEffects.add(fx.id());
                    vis = (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN);
                }
            }
            StageSessionManager.setInstanceLodVisible(server, director.instanceId, vis,
                    StageClientScene.Transition.INSTANT, 0);
        } else {
            for (StageDirectorSpec.BackdropEffectClip fx : effects) {
                if (segmentTick >= fx.atTick()
                        && (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_OUT
                        || fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN)
                        && director.firedVisibilityEffects.add(fx.id())) {
                    boolean vis = (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN);
                    StageSessionManager.setInstanceLodVisible(server, director.instanceId, vis,
                            fx.transition(), fx.transitionTicks());
                }
            }
        }
    }

    private static void fireEvent(MinecraftServer server, ServerLevel stageLevel,
                                  net.minecraft.world.phys.AABB arenaBounds, ActiveDirector director,
                                  StageDirectorSpec.Segment segment, StageDirectorSpec.EventSpec event,
                                  List<ServerPlayer> players) {
        Vec3 worldPos = Vec3.atLowerCornerOf(director.stageOrigin).add(event.pos());
        String label = switch (event.kind()) {
            case SPAWN_ENTITY -> event.entityType();
            case CUE -> event.cueId();
            case COMMAND -> event.command().length() <= 64 ? event.command() : event.command().substring(0, 64);
        };
        StageDirectorTelemetry.recordEventFired(director.instanceId, segment.id(), director.segmentTick,
                event.id(), event.kind().name().toLowerCase(Locale.ROOT), label, stageLevel.getGameTime());
        switch (event.kind()) {
            case SPAWN_ENTITY -> spawnEntity(stageLevel, arenaBounds, director, event, worldPos);
            case CUE -> StageDirectorEvents.postCue(new StageDirectorEvents.CueEvent(
                    director.instanceId, director.stageId, segment.id(), event.id(),
                    event.cueId(), event.payloadJson(), event.role(), worldPos, event.yaw(), event.pitch(),
                    players, stageLevel.getGameTime()));
            case COMMAND -> runEventCommand(server, stageLevel, director, segment, event, worldPos);
        }
    }

    private static void spawnEntity(ServerLevel stageLevel, net.minecraft.world.phys.AABB arenaBounds,
                                    ActiveDirector director, StageDirectorSpec.EventSpec event, Vec3 worldPos) {
        Optional<EntityType<?>> typeOpt = EntityType.byString(event.entityType());
        if (typeOpt.isEmpty()) {
            LOGGER.warn("Stage director unknown entity_type '{}' in stage '{}'",
                    event.entityType(), director.stageId);
            StageDirectorTelemetry.recordSpawnFailed(director.instanceId, director.currentSegmentId(),
                    director.segmentTick, event.id(), event.entityType(), "unknown_entity_type", stageLevel.getGameTime());
            return;
        }
        Entity entity;
        try {
            if (!event.entityNbt().isEmpty()) {
                CompoundTag tag = TagParser.parseTag(event.entityNbt());
                tag.remove("UUID");
                tag.remove("Pos");
                tag.remove("Dimension");
                tag.putString("id", event.entityType());
                entity = EntityType.loadEntityRecursive(tag, stageLevel, loaded -> {
                    loaded.moveTo(worldPos.x, worldPos.y, worldPos.z, event.yaw(), event.pitch());
                    return loaded;
                });
            } else {
                entity = typeOpt.get().create(stageLevel);
                if (entity != null) {
                    entity.moveTo(worldPos.x, worldPos.y, worldPos.z, event.yaw(), event.pitch());
                    if (entity instanceof Mob mob) {
                        mob.finalizeSpawn(stageLevel, stageLevel.getCurrentDifficultyAt(mob.blockPosition()),
                                MobSpawnType.EVENT, null, null);
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Stage director failed to create entity '{}' in stage '{}': {}",
                    event.entityType(), director.stageId, e.getMessage());
            StageDirectorTelemetry.recordSpawnFailed(director.instanceId, director.currentSegmentId(),
                    director.segmentTick, event.id(), event.entityType(), e.getMessage(), stageLevel.getGameTime());
            return;
        }
        if (entity == null) {
            StageDirectorTelemetry.recordSpawnFailed(director.instanceId, director.currentSegmentId(),
                    director.segmentTick, event.id(), event.entityType(), "create_returned_null", stageLevel.getGameTime());
            return;
        }
        if (entity instanceof Mob mob) {
            mob.setPersistenceRequired();
        }
        if (!stageLevel.tryAddFreshEntityWithPassengers(entity)) {
            StageDirectorTelemetry.recordSpawnFailed(director.instanceId, director.currentSegmentId(),
                    director.segmentTick, event.id(), event.entityType(), "tryAddFreshEntity_rejected", stageLevel.getGameTime());
            return;
        }
        TrackedEntity tracked = new TrackedEntity(entity.getUUID(), event.id(), event.entityType(),
                event.role(), entity.blockPosition());
        director.trackedEntities.put(entity.getUUID(), tracked);
        ENTITY_TO_INSTANCE.put(entity.getUUID(), director.instanceId);
        StageDirectorTelemetry.recordEntitySpawned(director.instanceId, director.currentSegmentId(),
                director.segmentTick, event.id(), event.entityType(), event.role().name().toLowerCase(Locale.ROOT),
                entity.getUUID(), worldPos, arenaBounds, stageLevel.getGameTime());
    }

    private static void runEventCommand(MinecraftServer server, ServerLevel stageLevel, ActiveDirector director,
                                        StageDirectorSpec.Segment segment, StageDirectorSpec.EventSpec event,
                                        Vec3 worldPos) {
        String command = event.command()
                .replace("{x}", formatCoord(worldPos.x))
                .replace("{y}", formatCoord(worldPos.y))
                .replace("{z}", formatCoord(worldPos.z))
                .replace("{origin_x}", String.valueOf(director.stageOrigin.getX()))
                .replace("{origin_y}", String.valueOf(director.stageOrigin.getY()))
                .replace("{origin_z}", String.valueOf(director.stageOrigin.getZ()))
                .replace("{stage}", director.stageId)
                .replace("{segment}", segment.id())
                .replace("{instance}", director.instanceId.toString());
        CommandSourceStack source = new CommandSourceStack(
                CommandSource.NULL, worldPos, new Vec2(event.pitch(), event.yaw()), stageLevel,
                2, "DynamicStageDirector", Component.literal("DynamicStageDirector"), server, null)
                .withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, command);
    }

    public static void onEntityDeath(Entity entity) {
        if (entity != null && !entity.level().isClientSide()) {
            markEntityDefeated(entity.getServer(), entity.getUUID());
        }
    }

    public static void onEntityLeaveLevel(Entity entity) {
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        Entity.RemovalReason reason = entity.getRemovalReason();
        if (reason != Entity.RemovalReason.KILLED && reason != Entity.RemovalReason.DISCARDED) {
            return;
        }
        UUID uuid = entity.getUUID();
        UUID instanceId = ENTITY_TO_INSTANCE.get(uuid);
        ActiveDirector director = instanceId == null ? null : ACTIVE.get(instanceId);
        TrackedEntity tracked = director == null ? null : director.trackedEntities.get(uuid);
        if (director != null && tracked != null) {
            boolean alreadyDefeated = tracked.defeated;
            boolean deadOrDying = !entity.isAlive()
                    || (entity instanceof net.minecraft.world.entity.LivingEntity le && le.isDeadOrDying());
            float hp = entity instanceof net.minecraft.world.entity.LivingEntity le ? le.getHealth() : 0.0F;
            float maxHp = entity instanceof net.minecraft.world.entity.LivingEntity le ? le.getMaxHealth() : 0.0F;
            boolean oob = tracked.reportedOob;
            if (!oob && entity.getServer() != null) {
                StageInstance inst = StageSessionData.get(entity.getServer()).findInstance(instanceId).orElse(null);
                if (inst != null) {
                    oob = StageDirectorTelemetry.isOutOfBounds(inst.boundary().bounds(director.stageOrigin),
                            entity.position(), 4.0D);
                }
            }
            StageDirectorTelemetry.recordEntityRemoved(instanceId, director.currentSegmentId(), director.segmentTick,
                    tracked.eventId, tracked.entityType, tracked.role.name().toLowerCase(Locale.ROOT),
                    uuid, reason.name(), alreadyDefeated, deadOrDying, hp, maxHp, entity.tickCount, oob,
                    entity.level().getGameTime());
        }
        markEntityDefeated(entity.getServer(), uuid);
    }

    public static boolean markEntityDefeated(@Nullable MinecraftServer server, @Nullable UUID entityUuid) {
        if (entityUuid == null) {
            return false;
        }
        UUID instanceId = ENTITY_TO_INSTANCE.remove(entityUuid);
        if (instanceId == null) {
            return false;
        }
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            return false;
        }
        TrackedEntity tracked = director.trackedEntities.get(entityUuid);
        if (tracked == null || tracked.defeated) {
            return false;
        }
        tracked.defeated = true;
        return true;
    }

    public static boolean registerTrackedEntity(@Nullable MinecraftServer server, @Nullable UUID instanceId,
                                                @Nullable UUID entityUuid, @Nullable String eventId,
                                                @Nullable String rawRole) {
        if (server == null || instanceId == null || entityUuid == null) {
            return false;
        }
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            return false;
        }
        StageDirectorSpec.EventSpec.Role role = StageDirectorSpec.EventSpec.Role.MOB;
        if (rawRole != null && !rawRole.isBlank()) {
            try {
                role = StageDirectorSpec.EventSpec.Role.valueOf(rawRole.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        ServerLevel stageLevel = server.getLevel(StageWorlds.STG_STAGE);
        Entity entity = stageLevel != null ? stageLevel.getEntity(entityUuid) : null;
        BlockPos pos = entity != null ? entity.blockPosition() : director.stageOrigin;
        String typeName = entity != null ? EntityType.getKey(entity.getType()).toString() : "external";
        director.trackedEntities.put(entityUuid,
                new TrackedEntity(entityUuid, eventId == null ? "" : eventId, typeName, role, pos));
        ENTITY_TO_INSTANCE.put(entityUuid, instanceId);
        if (entity != null && stageLevel != null) {
            StageInstance inst = StageSessionData.get(server).findInstance(instanceId).orElse(null);
            net.minecraft.world.phys.AABB bounds = inst != null
                    ? inst.boundary().bounds(director.stageOrigin)
                    : new net.minecraft.world.phys.AABB(director.stageOrigin).inflate(64.0D);
            StageDirectorTelemetry.recordEntitySpawned(instanceId, director.currentSegmentId(),
                    director.segmentTick, eventId == null ? "" : eventId, typeName,
                    role.name().toLowerCase(Locale.ROOT), entityUuid, entity.position(), bounds,
                    stageLevel.getGameTime());
        }
        return true;
    }

    public static boolean sendSignal(MinecraftServer server, UUID instanceId, String signal) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null || signal == null || signal.isBlank()) {
            return false;
        }
        director.receivedSignals.add(signal.trim());
        return true;
    }

    public static boolean pause(MinecraftServer server, UUID instanceId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            return false;
        }
        director.paused = true;
        StageDirectorEditorService.broadcastPreview(server, director);
        return true;
    }

    public static boolean resume(MinecraftServer server, UUID instanceId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            return false;
        }
        director.running = true;
        director.paused = false;
        reanchorFlightToSegmentTick(server, director);
        StageDirectorEditorService.broadcastPreview(server, director);
        return true;
    }

    public static boolean restart(MinecraftServer server, UUID instanceId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (server == null || director == null) {
            return false;
        }
        StageInstance instance = StageSessionData.get(server).findInstance(instanceId).orElse(null);
        if (instance == null) {
            return false;
        }
        StageTemplate latest = loadTemplateQuietly(server, instance.stageId());
        StageDirectorSpec spec = latest != null && latest.hasDirector() ? latest.director() : director.spec;
        return start(server, instance, spec, 0);
    }

    public static boolean jumpToSegment(MinecraftServer server, UUID instanceId, String segmentId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (server == null || director == null) {
            return false;
        }
        int targetIndex = director.spec.indexOfSegment(segmentId);
        if (targetIndex < 0) {
            return false;
        }
        String previous = director.currentSegmentId();
        cleanupTrackedEntities(server, director, true);
        enterSegment(server, director, targetIndex, previous);
        return true;
    }

    public static boolean seek(MinecraftServer server, UUID instanceId, int targetTick) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (server == null || director == null) {
            return false;
        }
        StageDirectorSpec.Segment segment = director.currentSegment();
        if (segment == null) {
            return false;
        }
        int clamped = Math.max(0, Math.min(Math.max(segment.durationTicks(), StageDirectorSpec.MAX_DURATION_TICKS),
                targetTick));
        cleanupTrackedEntities(server, director, true);
        director.firedTriggers.clear();
        director.eventFireCounts.clear();
        director.receivedSignals.clear();
        // Skip events strictly before targetTick so scrubbing doesn't dump prior waves on top of the player.
        for (StageDirectorSpec.EventSpec event : segment.events()) {
            int skipped = 0;
            while (skipped < event.repeatCount()
                    && event.atTick() + skipped * event.repeatIntervalTicks() < clamped) {
                skipped++;
            }
            if (skipped > 0) {
                director.eventFireCounts.put(event.id(), skipped);
            }
        }
        director.segmentTick = clamped;
        director.running = true;
        applySegmentFlightAtTick(server, director, segment, clamped, true);
        applyBackdropEffectsAtTick(server, director, segment, clamped, true);
        applyAutomationCurvesAtTick(server, director, segment, clamped, true);
        StageDirectorEditorService.broadcastPreview(server, director);
        return true;
    }

    public static String statusJson(MinecraftServer server, UUID instanceId) {
        JsonObject json = new JsonObject();
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            json.addProperty("active", false);
            return json.toString();
        }
        StageDirectorSpec.Segment segment = director.currentSegment();
        json.addProperty("active", true);
        json.addProperty("stage_id", director.stageId);
        json.addProperty("running", director.running);
        json.addProperty("paused", director.paused);
        json.addProperty("segment_index", director.segmentIndex);
        json.addProperty("segment_count", director.spec.segments().size());
        json.addProperty("segment_id", segment == null ? "" : segment.id());
        json.addProperty("segment_name", segment == null ? "" : segment.name());
        json.addProperty("segment_tick", director.segmentTick);
        json.addProperty("duration_ticks", segment == null ? 0 : segment.durationTicks());
        json.addProperty("advance", segment == null ? "" : segment.advance().name().toLowerCase(Locale.ROOT));
        json.addProperty("alive_entities", countAlive(director, null));
        json.addProperty("alive_objectives", countAlive(director, StageDirectorSpec.EventSpec.Role.OBJECTIVE));
        return json.toString();
    }

    public static List<String> segmentIds(MinecraftServer server, UUID instanceId, String stageId) {
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director != null) {
            return director.spec.segments().stream().map(StageDirectorSpec.Segment::id).toList();
        }
        StageTemplate template = loadTemplateQuietly(server, stageId);
        if (template != null && template.hasDirector()) {
            return template.director().segments().stream().map(StageDirectorSpec.Segment::id).toList();
        }
        return List.of();
    }

    private static void reanchorFlightToSegmentTick(MinecraftServer server, ActiveDirector director) {
        StageDirectorSpec.Segment seg = director.currentSegment();
        int clipStart = 0;
        if (seg != null) {
            StageDirectorSpec.FlightClip activeClip = seg.activeFlightClipAt(director.segmentTick);
            if (activeClip != null) {
                clipStart = activeClip.atTick();
            }
        }
        long now = StageClock.serverNow(server);
        long elapsedInClip = Math.max(0L, director.segmentTick - clipStart);
        long newStart = Math.max(0L, now - elapsedInClip);
        StageSessionManager.reanchorInstanceFlightStart(server, director.instanceId, newStart);
    }

    public static java.util.concurrent.CompletableFuture<String> registerWaiter(
            UUID instanceId, int deltaTicks, @Nullable String untilSegment, int untilTick, boolean pauseOnReach) {
        java.util.concurrent.CompletableFuture<String> future = new java.util.concurrent.CompletableFuture<>();
        ActiveDirector director = ACTIVE.get(instanceId);
        if (director == null) {
            future.complete("no_active_director");
            return future;
        }
        int targetTotalTicks = deltaTicks > 0 ? director.totalRunTicks + deltaTicks : -1;
        WAITERS.add(new WaitCondition(instanceId, targetTotalTicks,
                untilSegment == null ? "" : untilSegment.trim(), untilTick, pauseOnReach, future));
        return future;
    }

    private static void evaluateWaiters(MinecraftServer server, ActiveDirector director) {
        if (WAITERS.isEmpty()) return;
        for (WaitCondition w : List.copyOf(WAITERS)) {
            if (!w.instanceId.equals(director.instanceId)) continue;
            if (w.future.isDone()) {
                WAITERS.remove(w);
                continue;
            }
            if (!director.running) {
                WAITERS.remove(w);
                w.future.complete("stage_completed");
                continue;
            }
            boolean matched = false;
            String reason = "reached";
            if (!w.untilSegment.isEmpty() && w.untilSegment.equals(director.currentSegmentId())
                    && (w.untilTick < 0 || director.segmentTick >= w.untilTick)) {
                matched = true;
                reason = "reached_segment";
            } else if (w.untilSegment.isEmpty() && w.untilTick >= 0 && director.segmentTick >= w.untilTick) {
                matched = true;
                reason = "reached_tick";
            } else if (w.targetTotalTicks >= 0 && director.totalRunTicks >= w.targetTotalTicks) {
                matched = true;
                reason = "elapsed_ticks";
            }
            if (matched) {
                WAITERS.remove(w);
                if (w.pauseOnReach && !director.paused) {
                    director.paused = true;
                    StageDirectorEditorService.broadcastPreview(server, director);
                }
                w.future.complete(reason);
            }
        }
    }

    private static void failWaitersFor(UUID instanceId, String reason) {
        for (WaitCondition w : List.copyOf(WAITERS)) {
            if (w.instanceId.equals(instanceId)) {
                WAITERS.remove(w);
                w.future.complete(reason);
            }
        }
    }

    private static void confineTrackedEntities(ServerLevel stageLevel, StageInstance instance,
                                               ActiveDirector director) {
        for (TrackedEntity tracked : director.trackedEntities.values()) {
            if (tracked.defeated) {
                continue;
            }
            Entity entity = stageLevel.getEntity(tracked.uuid);
            if (entity != null) {
                StageSessionManager.confineEntityToBoundary(instance, entity);
            }
        }
    }

    private static void reconcileTrackedEntities(ServerLevel stageLevel, StageInstance instance,
                                                 net.minecraft.world.phys.AABB arenaBounds,
                                                 ActiveDirector director) {
        for (TrackedEntity tracked : director.trackedEntities.values()) {
            if (tracked.defeated) {
                continue;
            }
            Entity entity = stageLevel.getEntity(tracked.uuid);
            if (entity != null) {
                StageSessionManager.confineEntityToBoundary(instance, entity);
                tracked.lastPos = entity.blockPosition();
                if (!tracked.reportedOob && StageDirectorTelemetry.isOutOfBounds(arenaBounds, entity.position(), 4.0D)) {
                    tracked.reportedOob = true;
                    StageDirectorTelemetry.recordEntityOutOfBounds(director.instanceId, director.currentSegmentId(),
                            director.segmentTick, tracked.eventId, tracked.entityType,
                            tracked.role.name().toLowerCase(Locale.ROOT), tracked.uuid, entity.position(),
                            stageLevel.getGameTime());
                }
                if (!entity.isAlive() && entity.isRemoved()) {
                    tracked.defeated = true;
                    ENTITY_TO_INSTANCE.remove(tracked.uuid);
                }
            } else if (stageLevel.isLoaded(tracked.lastPos)) {
                tracked.defeated = true;
                ENTITY_TO_INSTANCE.remove(tracked.uuid);
                StageDirectorTelemetry.recordSilentVanish(director.instanceId, director.currentSegmentId(),
                        director.segmentTick, tracked.eventId, tracked.role.name().toLowerCase(Locale.ROOT),
                        tracked.uuid, stageLevel.getGameTime());
            }
        }
    }

    private static void cleanupTrackedEntities(@Nullable MinecraftServer server, ActiveDirector director,
                                               boolean discard) {
        ServerLevel stageLevel = server != null ? server.getLevel(StageWorlds.STG_STAGE) : null;
        for (UUID uuid : List.copyOf(director.trackedEntities.keySet())) {
            ENTITY_TO_INSTANCE.remove(uuid);
            if (discard && stageLevel != null) {
                Entity entity = stageLevel.getEntity(uuid);
                if (entity != null) {
                    entity.discard();
                }
            }
        }
        director.trackedEntities.clear();
    }

    private static void clearTrackingReferencesOnly(ActiveDirector director) {
        for (UUID uuid : List.copyOf(director.trackedEntities.keySet())) {
            ENTITY_TO_INSTANCE.remove(uuid);
        }
        director.trackedEntities.clear();
    }

    private static boolean matchesAnyPlayer(StageDirectorSpec.TriggerSpec trigger, BlockPos stageOrigin,
                                            List<ServerPlayer> players) {
        Vec3 origin = Vec3.atLowerCornerOf(stageOrigin);
        for (ServerPlayer player : players) {
            if (trigger.matchesLocal(player.position().subtract(origin))) {
                return true;
            }
        }
        return false;
    }

    static List<ServerPlayer> onlineMembersInStage(MinecraftServer server, UUID instanceId,
                                                   boolean includeSpectators) {
        List<ServerPlayer> players = new ArrayList<>();
        for (StageSession member : StageSessionData.get(server).members(instanceId)) {
            ServerPlayer player = server.getPlayerList().getPlayer(member.playerId());
            if (player == null || !StageWorlds.isStageLevel(player.level())) {
                continue;
            }
            if (!includeSpectators && (!player.isAlive() || player.isSpectator())) {
                continue;
            }
            players.add(player);
        }
        return players;
    }

    private static void emitActiveMusicToPlayer(MinecraftServer server, ActiveDirector director, ServerPlayer player) {
        StageDirectorSpec.Segment segment = director.currentSegment();
        if (segment != null && segment.music() != null && director.running) {
            StageDirectorEvents.postMusic(new StageDirectorEvents.MusicEvent(
                    director.instanceId, director.stageId, segment.id(), segment.music(),
                    false, List.of(player), server.overworld().getGameTime()));
        }
    }

    @Nullable
    static StageTemplate loadTemplateQuietly(MinecraftServer server, String stageId) {
        try {
            return StageTemplateStore.load(server, stageId);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String formatCoord(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    static final class ActiveDirector {
        final UUID instanceId;
        final String stageId;
        final BlockPos stageOrigin;
        StageDirectorSpec spec;
        int segmentIndex;
        int segmentTick;
        int totalRunTicks;
        boolean running;
        boolean paused;
        final Set<String> firedTriggers = new HashSet<>();
        final Map<String, Integer> eventFireCounts = new HashMap<>();
        final Set<String> receivedSignals = new HashSet<>();
        final Set<String> firedFlightClips = new HashSet<>();
        final Set<String> firedVisibilityEffects = new HashSet<>();
        String activeFlightClipId = "";
        float lastAppliedEffectBlur = Float.NaN;
        float lastAppliedAnimatedScale = Float.NaN;
        boolean clearedBarrierForAnimation;
        final Map<UUID, TrackedEntity> trackedEntities = new HashMap<>();

        ActiveDirector(UUID instanceId, String stageId, BlockPos stageOrigin, StageDirectorSpec spec) {
            this.instanceId = instanceId;
            this.stageId = stageId;
            this.stageOrigin = stageOrigin;
            this.spec = spec;
        }

        @Nullable
        StageDirectorSpec.Segment currentSegment() {
            if (segmentIndex < 0 || segmentIndex >= spec.segments().size()) {
                return null;
            }
            return spec.segments().get(segmentIndex);
        }

        String currentSegmentId() {
            StageDirectorSpec.Segment seg = currentSegment();
            return seg == null ? "" : seg.id();
        }
    }

    private static final class TrackedEntity {
        private final UUID uuid;
        private final String eventId;
        private final String entityType;
        private final StageDirectorSpec.EventSpec.Role role;
        private BlockPos lastPos;
        private boolean defeated;
        private boolean reportedOob;

        private TrackedEntity(UUID uuid, String eventId, String entityType,
                              StageDirectorSpec.EventSpec.Role role, BlockPos lastPos) {
            this.uuid = uuid;
            this.eventId = eventId;
            this.entityType = entityType;
            this.role = role;
            this.lastPos = lastPos;
        }
    }

    private record WaitCondition(
            UUID instanceId,
            int targetTotalTicks,
            String untilSegment,
            int untilTick,
            boolean pauseOnReach,
            java.util.concurrent.CompletableFuture<String> future
    ) {
    }
}
