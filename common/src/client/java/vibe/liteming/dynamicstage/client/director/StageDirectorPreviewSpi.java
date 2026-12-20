package vibe.liteming.dynamicstage.client.director;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Mod-agnostic client SPI allowing external mods (e.g. danmaku/spell mods) to render
 * in-world 3D trajectory & bullet previews for CUE events on the Stage Director timeline
 * and optionally register quick-add cue presets for the Studio UI.
 *
 * <p>Uses flat vanilla/JDK data records so external providers can bind via reflection or
 * dynamic Proxy without coupling to internal StageDirectorSpec types.</p>
 */
public final class StageDirectorPreviewSpi {

    private static final Logger LOGGER = LoggerFactory.getLogger(StageDirectorPreviewSpi.class);
    private static final CopyOnWriteArrayList<Provider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<CuePreset> CUE_PRESETS = new CopyOnWriteArrayList<>();

    private StageDirectorPreviewSpi() {
    }

    public static Registration register(Provider provider) {
        Provider checked = Objects.requireNonNull(provider, "provider");
        PROVIDERS.add(checked);
        return () -> PROVIDERS.remove(checked);
    }

    public static Registration registerCuePreset(String id, String label, String cueId,
                                                 String defaultPayloadJson, String defaultRole) {
        CuePreset preset = new CuePreset(id, label, cueId, defaultPayloadJson, defaultRole);
        CUE_PRESETS.add(preset);
        return () -> CUE_PRESETS.remove(preset);
    }

    public static List<CuePreset> cuePresets() {
        return List.copyOf(CUE_PRESETS);
    }

    public static void renderAll(PoseStack poseStack, Camera camera, float partialTick,
                                 UUID instanceId, BlockPos stageOrigin,
                                 StageDirectorSpec.Segment segment, int displayTick,
                                 boolean paused, @Nullable String selectedEventId) {
        if (PROVIDERS.isEmpty() || segment == null) {
            return;
        }
        List<CuePoint> cuePoints = new ArrayList<>();
        Vec3 origin = Vec3.atLowerCornerOf(stageOrigin);
        for (StageDirectorSpec.EventSpec ev : segment.events()) {
            if (ev.kind() == StageDirectorSpec.EventSpec.Kind.CUE) {
                Vec3 local = ClientDirectorPreview.effectiveEventPos(ev);
                cuePoints.add(new CuePoint(
                        ev.id(), ev.atTick(), ev.endTick(), ev.repeatCount(), ev.repeatIntervalTicks(),
                        origin.add(local), ev.yaw(), ev.pitch(), ev.cueId(), ev.payloadJson(),
                        ev.role().name().toLowerCase(java.util.Locale.ROOT)));
            }
        }
        if (cuePoints.isEmpty()) {
            return;
        }
        PreviewFrame frame = new PreviewFrame(
                instanceId, segment.id(), stageOrigin, displayTick, paused,
                selectedEventId == null ? "" : selectedEventId, List.copyOf(cuePoints));
        for (Provider provider : PROVIDERS) {
            poseStack.pushPose();
            try {
                provider.render(poseStack, camera, partialTick, frame);
            } catch (RuntimeException e) {
                LOGGER.warn("StageDirectorPreviewSpi provider failed", e);
            } finally {
                poseStack.popPose();
            }
        }
    }

    public static void clearAll() {
        for (Provider provider : PROVIDERS) {
            try {
                provider.clear();
            } catch (RuntimeException e) {
                LOGGER.warn("StageDirectorPreviewSpi provider clear failed", e);
            }
        }
    }

    public interface Provider {
        void render(PoseStack poseStack, Camera camera, float partialTick, PreviewFrame frame);

        default void clear() {
        }
    }

    public record PreviewFrame(
            UUID instanceId,
            String segmentId,
            BlockPos stageOrigin,
            int displayTick,
            boolean paused,
            String selectedEventId,
            List<CuePoint> cues
    ) {
    }

    public record CuePoint(
            String eventId,
            int atTick,
            int endTick,
            int repeatCount,
            int repeatIntervalTicks,
            Vec3 worldPos,
            float yaw,
            float pitch,
            String cueId,
            String payloadJson,
            String role
    ) {
    }

    public record CuePreset(
            String id,
            String label,
            String cueId,
            String defaultPayloadJson,
            String defaultRole
    ) {
    }

    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }
}
