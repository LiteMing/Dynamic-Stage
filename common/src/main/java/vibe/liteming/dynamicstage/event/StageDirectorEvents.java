package vibe.liteming.dynamicstage.event;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Loader-independent public server event bus for Stage Director cues, music transitions,
 * and segment lifecycle. External mods (e.g. YH, MBM) and KubeJS scripts subscribe here
 * without coupling Dynamic Stage to any third-party mod internals.
 */
public final class StageDirectorEvents {

    private static final Logger LOGGER = LoggerFactory.getLogger(StageDirectorEvents.class);
    private static final CopyOnWriteArrayList<Consumer<CueEvent>> CUE_LISTENERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Consumer<MusicEvent>> MUSIC_LISTENERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Consumer<SegmentEvent>> SEGMENT_LISTENERS = new CopyOnWriteArrayList<>();

    private StageDirectorEvents() {
    }

    public static Registration registerCue(Consumer<CueEvent> listener) {
        Consumer<CueEvent> checked = Objects.requireNonNull(listener, "listener");
        CUE_LISTENERS.add(checked);
        return () -> CUE_LISTENERS.remove(checked);
    }

    public static Registration registerMusic(Consumer<MusicEvent> listener) {
        Consumer<MusicEvent> checked = Objects.requireNonNull(listener, "listener");
        MUSIC_LISTENERS.add(checked);
        return () -> MUSIC_LISTENERS.remove(checked);
    }

    public static Registration registerSegment(Consumer<SegmentEvent> listener) {
        Consumer<SegmentEvent> checked = Objects.requireNonNull(listener, "listener");
        SEGMENT_LISTENERS.add(checked);
        return () -> SEGMENT_LISTENERS.remove(checked);
    }

    public static void postCue(CueEvent event) {
        for (Consumer<CueEvent> listener : CUE_LISTENERS) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                LOGGER.error("StageDirector cue listener failed for cue '{}'", event.cueId(), e);
            }
        }
    }

    public static void postMusic(MusicEvent event) {
        for (Consumer<MusicEvent> listener : MUSIC_LISTENERS) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                LOGGER.error("StageDirector music listener failed for stage '{}'", event.stageId(), e);
            }
        }
    }

    public static void postSegment(SegmentEvent event) {
        for (Consumer<SegmentEvent> listener : SEGMENT_LISTENERS) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                LOGGER.error("StageDirector segment listener failed for stage '{}'", event.stageId(), e);
            }
        }
    }

    public record CueEvent(
            UUID instanceId,
            String stageId,
            String segmentId,
            String eventId,
            String cueId,
            String payloadJson,
            StageDirectorSpec.EventSpec.Role role,
            Vec3 worldPos,
            float yaw,
            float pitch,
            List<ServerPlayer> players,
            long gameTime
    ) {
        public CueEvent {
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(stageId, "stageId");
            Objects.requireNonNull(segmentId, "segmentId");
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(cueId, "cueId");
            Objects.requireNonNull(payloadJson, "payloadJson");
            role = role == null ? StageDirectorSpec.EventSpec.Role.MOB : role;
            Objects.requireNonNull(worldPos, "worldPos");
            players = List.copyOf(Objects.requireNonNull(players, "players"));
        }
    }

    public record MusicEvent(
            UUID instanceId,
            String stageId,
            String segmentId,
            @Nullable StageDirectorSpec.MusicSpec music,
            boolean clear,
            List<ServerPlayer> players,
            long gameTime
    ) {
        public MusicEvent {
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(stageId, "stageId");
            Objects.requireNonNull(segmentId, "segmentId");
            players = List.copyOf(Objects.requireNonNull(players, "players"));
        }
    }

    public record SegmentEvent(
            UUID instanceId,
            String stageId,
            String segmentId,
            String previousSegmentId,
            int segmentIndex,
            boolean completedStage,
            List<ServerPlayer> players,
            long gameTime
    ) {
        public SegmentEvent {
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(stageId, "stageId");
            Objects.requireNonNull(segmentId, "segmentId");
            Objects.requireNonNull(previousSegmentId, "previousSegmentId");
            players = List.copyOf(Objects.requireNonNull(players, "players"));
        }
    }

    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }
}
