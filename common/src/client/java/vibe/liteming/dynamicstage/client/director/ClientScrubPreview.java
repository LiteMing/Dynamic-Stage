package vibe.liteming.dynamicstage.client.director;

import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.client.flight.StageFlightPath;
import vibe.liteming.dynamicstage.client.flight.StageFlightPose;
import vibe.liteming.dynamicstage.client.lod.StageBackdropEffects;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightCodec;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.stage.StageBoundary;
import vibe.liteming.dynamicstage.stage.StageClientScene;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Real-time, zero-packet client scrub preview across all timeline tracks while the user drags
 * the playhead: cross-clip {@link StageFlightPath} switching, {@link StageBackdropEffects}
 * blur/fade envelopes, and smooth {@link StageBoundary} keyframe sampling.
 */
public final class ClientScrubPreview {

    private static final StageFlightPose ZERO_POSE =
            new StageFlightPose(net.minecraft.world.phys.Vec3.ZERO, 0.0F, 0.0F, 0.0F, 70.0F, 70.0F);
    private static final int MAX_CACHED_PATHS = 24;
    private static final Map<StageDirectorSpec.FlightRef, StageFlightPath> PATH_CACHE =
            new LinkedHashMap<>(MAX_CACHED_PATHS + 1, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<StageDirectorSpec.FlightRef, StageFlightPath> eldest) {
                    return size() > MAX_CACHED_PATHS;
                }
            };

    private ClientScrubPreview() {
    }

    /** Samples the active FlightClip's compiled path at the scrubbed tick, supporting seamless cross-clip scrub. */
    @Nullable
    public static StageFlightPose previewFlightPose() {
        if (!ClientDirectorPreview.isEnabled() || !ClientDirectorPreview.isScrubbingLocally()) {
            return null;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) {
            return null;
        }
        int tick = ClientDirectorPreview.displayTick();
        StageDirectorSpec.FlightClip clip = seg.activeFlightClipAt(tick);
        if (clip == null) {
            return ZERO_POSE;
        }
        StageDirectorSpec.FlightRef ref = clip.flight();
        if (ref.kind() == StageDirectorSpec.FlightRef.Kind.CLEAR) {
            return ZERO_POSE;
        }
        if (ref.kind() == StageDirectorSpec.FlightRef.Kind.LIBRARY) {
            // Library scenes live on the server; fall back to server-synced active flight pose.
            return null;
        }
        StageFlightPath path = compileCached(ref);
        if (path == null) {
            return null;
        }
        double elapsedMillis = Math.max(0.0D, (tick - clip.atTick()) * 50.0D);
        return path.sample(elapsedMillis);
    }

    /** Samples backdrop BLUR / FADE_OUT / FADE_IN envelopes at the scrubbed tick. */
    @Nullable
    public static StageBackdropEffects.State previewBackdropEffects(StageClientScene scene) {
        if (!ClientDirectorPreview.isEnabled() || !ClientDirectorPreview.isScrubbingLocally()) {
            return null;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null || seg.backdropEffects().isEmpty()) {
            return null;
        }
        int tick = ClientDirectorPreview.displayTick();
        float extraBlur = 0.0F;
        float fadeOpacity = scene.lodVisible() ? 1.0F : 0.0F;
        boolean hasFadeOverride = false;
        for (StageDirectorSpec.BackdropEffectClip fx : seg.backdropEffects()) {
            if (fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR) {
                extraBlur = Math.max(extraBlur, fx.sampleBlurAt(tick));
            } else if ((fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_OUT
                    || fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN)
                    && tick >= fx.atTick()) {
                hasFadeOverride = true;
                int dur = Math.max(1, fx.transitionTicks());
                float p = Math.max(0.0F, Math.min(1.0F, (tick - fx.atTick()) / (float) dur));
                float s = p * p * (3.0F - 2.0F * p);
                boolean fadeIn = fx.kind() == StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN;
                fadeOpacity = fadeIn ? s : (1.0F - s);
                if (fx.transition() == StageClientScene.Transition.BLUR && p < 1.0F) {
                    extraBlur = Math.max(extraBlur, 16.0F * (fadeIn ? (1.0F - s) : s));
                }
            }
        }
        if (extraBlur <= 0.0F && !hasFadeOverride) {
            return null;
        }
        float totalBlur = Math.min(StageClientScene.MAX_BLUR_RADIUS, scene.lodBlurRadius() + extraBlur);
        return new StageBackdropEffects.State(fadeOpacity, totalBlur);
    }

    /** Samples BoundaryKeyframe curves smoothly at the scrubbed tick for real-time 3D wireframe preview. */
    public static StageBoundary previewBoundary(StageBoundary sessionBoundary) {
        if (!ClientDirectorPreview.isEnabled() || !ClientDirectorPreview.isScrubbingLocally()) {
            return sessionBoundary;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null || seg.boundaryKeys().isEmpty()) {
            return sessionBoundary;
        }
        return StageDirectorSpec.BoundaryKeyframe.sampleAt(
                seg.boundaryKeys(), ClientDirectorPreview.displayTick(), sessionBoundary);
    }

    public static void clearCache() {
        PATH_CACHE.clear();
    }

    @Nullable
    private static StageFlightPath compileCached(StageDirectorSpec.FlightRef ref) {
        StageFlightPath cached = PATH_CACHE.get(ref);
        if (cached != null) {
            return cached;
        }
        try {
            StageFlightCodec.Scene compiled;
            if (ref.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && ref.keyframes() != null) {
                compiled = StageFlightKeyframes.compile(ref.keyframes());
            } else if (ref.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && ref.preset() != null) {
                compiled = StageFlightPresets.compile(ref.preset());
            } else {
                return null;
            }
            StageFlightPath parsed = StageFlightPath.parse(compiled.json());
            PATH_CACHE.put(ref, parsed);
            return parsed;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }
}
