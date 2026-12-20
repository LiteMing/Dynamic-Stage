package vibe.liteming.dynamicstage.client.director;

import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.client.StageClientClock;
import vibe.liteming.dynamicstage.client.flight.StageFlightController;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.network.StageDirectorStatePacket;

import java.util.List;

/**
 * Shared client-side state for both Phase 2 (3D Gizmo) and Phase 3 (AUI Director Studio).
 * Holds the latest authoritative server director snapshot plus transient client selection/drag/scrub state.
 */
public final class ClientDirectorPreview {

    @Nullable private static StageDirectorStatePacket state;
    private static StageDirectorSpec parsedSpec = StageDirectorSpec.EMPTY;
    private static long revision;
    private static long snapshotClientTick;

    @Nullable private static String selectedEventId;
    @Nullable private static String selectedFlightClipId;
    @Nullable private static String selectedEffectId;
    @Nullable private static String selectedScaleKeyId;
    @Nullable private static String selectedBoundaryKeyId;
    private static int selectedKeyframeIndex;
    @Nullable private static Integer localScrubTick;
    @Nullable private static String liveDragEventId;
    @Nullable private static Vec3 liveDragLocalPos;
    private static boolean gizmoActive;

    private ClientDirectorPreview() {
    }

    public static void accept(StageDirectorStatePacket packet) {
        if (packet == null || !packet.enabled()) {
            clear();
            return;
        }
        state = packet;
        snapshotClientTick = StageClientClock.ticks();
        if (packet.directorJson().isBlank()) {
            parsedSpec = StageDirectorSpec.EMPTY;
        } else {
            try {
                parsedSpec = StageDirectorSpec.fromJson(JsonParser.parseString(packet.directorJson()).getAsJsonObject());
            } catch (RuntimeException e) {
                parsedSpec = StageDirectorSpec.EMPTY;
            }
        }
        revision++;
        // Clear stale selections if selected items no longer exist in current segment.
        StageDirectorSpec.Segment seg = currentSegment();
        if (selectedEventId != null && (seg == null || seg.events().stream().noneMatch(e -> e.id().equals(selectedEventId)))) {
            selectedEventId = null;
        }
        if (selectedFlightClipId != null && (seg == null || seg.findFlightClip(selectedFlightClipId) == null)) {
            selectedFlightClipId = null;
        }
        if (selectedEffectId != null && (seg == null || seg.findBackdropEffect(selectedEffectId) == null)) {
            selectedEffectId = null;
        }
        if (selectedScaleKeyId != null && (seg == null || seg.findScaleKey(selectedScaleKeyId) == null)) {
            selectedScaleKeyId = null;
        }
        if (selectedBoundaryKeyId != null && (seg == null || seg.findBoundaryKey(selectedBoundaryKeyId) == null)) {
            selectedBoundaryKeyId = null;
        }
        // Authoritative server snapshot supersedes any pending seek scrub once it arrives.
        localScrubTick = null;
        if (packet.paused()) {
            StageFlightController.setPreviewPauseMillis(flightElapsedMillisAt(packet.segmentTick()));
        } else {
            StageFlightController.setPreviewPauseMillis(null);
        }
    }

    public static void clear() {
        state = null;
        parsedSpec = StageDirectorSpec.EMPTY;
        selectedEventId = null;
        selectedFlightClipId = null;
        selectedEffectId = null;
        selectedScaleKeyId = null;
        selectedBoundaryKeyId = null;
        selectedKeyframeIndex = 0;
        localScrubTick = null;
        liveDragEventId = null;
        liveDragLocalPos = null;
        gizmoActive = false;
        revision++;
        StageFlightController.setPreviewPauseMillis(null);
        StageDirectorPreviewSpi.clearAll();
        DirectorGizmoController.clearTransient();
        StudioCameraController.deactivate();
        AuiDirectorHistory.clear();
        ClientScrubPreview.clearCache();
    }

    @Nullable
    public static StageDirectorStatePacket current() {
        return state;
    }

    public static StageDirectorSpec spec() {
        return parsedSpec;
    }

    public static long revision() {
        return revision;
    }

    public static void bumpRevision() {
        revision++;
    }

    public static int selectedKeyframeIndex() {
        return selectedKeyframeIndex;
    }

    public static void setSelectedKeyframeIndex(int index) {
        selectedKeyframeIndex = Math.max(0, index);
    }

    public static boolean isEnabled() {
        return state != null && state.enabled();
    }

    @Nullable
    public static StageDirectorSpec.Segment currentSegment() {
        StageDirectorStatePacket snapshot = state;
        if (snapshot == null || parsedSpec.isEmpty()) {
            return null;
        }
        StageDirectorSpec.Segment seg = parsedSpec.findSegment(snapshot.segmentId());
        return seg != null ? seg : parsedSpec.segments().get(0);
    }

    @Nullable
    public static String selectedEventId() {
        return selectedEventId;
    }

    public static void selectEvent(@Nullable String eventId) {
        if (java.util.Objects.equals(selectedEventId, eventId)) {
            return;
        }
        selectedEventId = eventId;
        revision++;
    }

    @Nullable
    public static StageDirectorSpec.EventSpec selectedEvent() {
        StageDirectorSpec.Segment seg = currentSegment();
        if (seg == null || selectedEventId == null) {
            return null;
        }
        return seg.events().stream().filter(e -> e.id().equals(selectedEventId)).findFirst().orElse(null);
    }

    public static Vec3 effectiveEventPos(StageDirectorSpec.EventSpec event) {
        if (liveDragEventId != null && liveDragLocalPos != null && liveDragEventId.equals(event.id())) {
            return liveDragLocalPos;
        }
        return event.pos();
    }

    public static void setLiveDrag(@Nullable String eventId, @Nullable Vec3 localPos) {
        liveDragEventId = eventId;
        liveDragLocalPos = localPos;
    }

    @Nullable
    public static String selectedFlightClipId() {
        return selectedFlightClipId;
    }

    public static void selectFlightClip(@Nullable String clipId) {
        if (java.util.Objects.equals(selectedFlightClipId, clipId)) {
            return;
        }
        selectedFlightClipId = clipId;
        selectedKeyframeIndex = 0;
        revision++;
    }

    @Nullable
    public static StageDirectorSpec.FlightClip selectedFlightClip() {
        StageDirectorSpec.Segment seg = currentSegment();
        if (seg == null) {
            return null;
        }
        List<StageDirectorSpec.FlightClip> clips = seg.flightClips();
        if (clips.isEmpty()) {
            return null;
        }
        if (selectedFlightClipId != null) {
            StageDirectorSpec.FlightClip found = seg.findFlightClip(selectedFlightClipId);
            if (found != null) {
                return found;
            }
        }
        return clips.get(0);
    }

    @Nullable
    public static String selectedEffectId() {
        return selectedEffectId;
    }

    public static void selectEffect(@Nullable String effectId) {
        if (java.util.Objects.equals(selectedEffectId, effectId)) {
            return;
        }
        selectedEffectId = effectId;
        revision++;
    }

    @Nullable
    public static StageDirectorSpec.BackdropEffectClip selectedEffect() {
        StageDirectorSpec.Segment seg = currentSegment();
        if (seg == null || seg.backdropEffects().isEmpty()) {
            return null;
        }
        if (selectedEffectId != null) {
            StageDirectorSpec.BackdropEffectClip found = seg.findBackdropEffect(selectedEffectId);
            if (found != null) {
                return found;
            }
        }
        return seg.backdropEffects().get(0);
    }

    @Nullable
    public static String selectedScaleKeyId() {
        return selectedScaleKeyId;
    }

    public static void selectScaleKey(@Nullable String id) {
        if (java.util.Objects.equals(selectedScaleKeyId, id)) return;
        selectedScaleKeyId = id;
        revision++;
    }

    @Nullable
    public static StageDirectorSpec.ScaleKeyframe selectedScaleKey() {
        StageDirectorSpec.Segment seg = currentSegment();
        if (seg == null || seg.scaleKeys().isEmpty()) return null;
        if (selectedScaleKeyId != null) {
            StageDirectorSpec.ScaleKeyframe found = seg.findScaleKey(selectedScaleKeyId);
            if (found != null) return found;
        }
        return seg.scaleKeys().get(0);
    }

    @Nullable
    public static String selectedBoundaryKeyId() {
        return selectedBoundaryKeyId;
    }

    public static void selectBoundaryKey(@Nullable String id) {
        if (java.util.Objects.equals(selectedBoundaryKeyId, id)) return;
        selectedBoundaryKeyId = id;
        revision++;
    }

    @Nullable
    public static StageDirectorSpec.BoundaryKeyframe selectedBoundaryKey() {
        StageDirectorSpec.Segment seg = currentSegment();
        if (seg == null || seg.boundaryKeys().isEmpty()) return null;
        if (selectedBoundaryKeyId != null) {
            StageDirectorSpec.BoundaryKeyframe found = seg.findBoundaryKey(selectedBoundaryKeyId);
            if (found != null) return found;
        }
        return seg.boundaryKeys().get(0);
    }

    public static long flightElapsedMillisAt(int segmentTick) {
        StageDirectorSpec.Segment seg = currentSegment();
        int clipStart = 0;
        if (seg != null) {
            StageDirectorSpec.FlightClip clip = seg.activeFlightClipAt(segmentTick);
            if (clip != null) {
                clipStart = clip.atTick();
            }
        }
        return Math.max(0, segmentTick - clipStart) * 50L;
    }

    public static void setLocalScrubTick(@Nullable Integer tick) {
        localScrubTick = tick;
        if (tick != null) {
            StageFlightController.setPreviewPauseMillis(flightElapsedMillisAt(tick));
        } else {
            StageDirectorStatePacket snapshot = state;
            if (snapshot != null && snapshot.paused()) {
                StageFlightController.setPreviewPauseMillis(flightElapsedMillisAt(snapshot.segmentTick()));
            } else {
                StageFlightController.setPreviewPauseMillis(null);
            }
        }
    }

    public static boolean isScrubbingLocally() {
        return localScrubTick != null;
    }

    public static boolean isGizmoActive() {
        return gizmoActive && isEnabled();
    }

    public static void setGizmoActive(boolean active) {
        gizmoActive = active;
    }

    public static boolean toggleGizmo() {
        if (!isEnabled()) {
            gizmoActive = false;
            return false;
        }
        gizmoActive = !gizmoActive;
        return gizmoActive;
    }

    public static int displayTick() {
        if (localScrubTick != null) {
            return localScrubTick;
        }
        StageDirectorStatePacket snapshot = state;
        if (snapshot == null || !snapshot.enabled()) {
            return 0;
        }
        if (snapshot.paused() || !snapshot.running()) {
            return snapshot.segmentTick();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return snapshot.segmentTick();
        }
        StageDirectorSpec.Segment seg = currentSegment();
        int duration = seg == null ? 0 : seg.durationTicks();
        long elapsed = Math.max(0L, StageClientClock.ticks() - snapshotClientTick);
        long tick = snapshot.segmentTick() + elapsed;
        if (duration > 0) {
            tick = Math.min(tick, duration);
        }
        return (int) Math.min(Integer.MAX_VALUE, tick);
    }
}
