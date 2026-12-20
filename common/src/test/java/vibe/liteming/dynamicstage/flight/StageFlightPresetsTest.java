package vibe.liteming.dynamicstage.flight;

import org.junit.jupiter.api.Test;
import vibe.liteming.dynamicstage.client.flight.StageFlightPose;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StageFlightPresetsTest {

    @Test
    void everyDefaultPresetCompilesToValidCanonicalScene() throws Exception {
        for (StageFlightPresets.Preset preset : StageFlightPresets.Preset.values()) {
            StageFlightPresets.PresetSpec spec = StageFlightPresets.PresetSpec.defaults(preset);
            assertEquals(spec, StageFlightPresets.PresetSpec.fromJson(spec.toJson()));

            StageFlightCodec.Scene compiled = StageFlightPresets.compile(spec);
            StageFlightCodec.Scene reread = StageFlightCodec.readSingle(compiled.json());
            assertEquals(compiled.durationMillis(), reread.durationMillis());
            assertTrue(reread.pointCount() >= 2);
        }
    }

    @Test
    void diveAndRollPresetsPreserveAnglesAcrossReferenceSubtraction() throws Exception {
        // StageFlightPath lives in client package, so verify via compiled JSON point 0 vs midpoint.
        StageFlightCodec.Scene dive = StageFlightPresets.compile(
                StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.DIVE));
        com.google.gson.JsonArray divePoints = com.google.gson.JsonParser.parseString(
                new String(dive.json(), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("points");
        com.google.gson.JsonObject p0 = divePoints.get(0).getAsJsonObject();
        com.google.gson.JsonObject mid = divePoints.get(divePoints.size() / 2).getAsJsonObject();
        assertEquals(0.0D, p0.get("rotationPitch").getAsDouble(), 1e-6);
        assertTrue(Math.abs(mid.get("rotationPitch").getAsDouble()) > 5.0D,
                "Dive midpoint pitch should ramp away from point 0 so StageFlightPath does not cancel it");
        assertTrue(mid.get("y").getAsDouble() < -1.0D, "Dive should descend");

        StageFlightCodec.Scene rollCruise = StageFlightPresets.compile(
                StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.ROLL_CRUISE));
        com.google.gson.JsonArray rollPoints = com.google.gson.JsonParser.parseString(
                new String(rollCruise.json(), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("points");
        boolean hasNonZeroRoll = false;
        for (var el : rollPoints) {
            if (Math.abs(el.getAsJsonObject().get("roll").getAsDouble()) > 5.0D) {
                hasNonZeroRoll = true;
                break;
            }
        }
        assertTrue(hasNonZeroRoll, "Roll cruise should bank along path");
    }

    @Test
    void orbitLoopsCleanlyWithoutYawSeamWhip() throws Exception {
        StageFlightCodec.Scene orbit = StageFlightPresets.compile(
                StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.ORBIT));
        com.google.gson.JsonObject json = com.google.gson.JsonParser.parseString(
                new String(orbit.json(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(-1, json.get("loop").getAsInt());
        for (var el : json.getAsJsonArray("points")) {
            assertEquals(0.0D, el.getAsJsonObject().get("rotationYaw").getAsDouble(), 1e-6,
                    "Closed orbit keeps yaw 0 to avoid closePath 360-degree reverse whip-spin");
        }
        assertNotNull(StageFlightPose.class);
    }

    @Test
    void cmdCamKeyframesCompileFromPresetAndRoundTripInFlightRef() throws Exception {
        StageFlightKeyframes.PathSpec fromPreset = StageFlightKeyframes.fromPreset(
                StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.ROLL_CRUISE));
        assertTrue(fromPreset.points().size() >= 2 && fromPreset.points().size() <= 16);

        StageFlightCodec.Scene compiled = StageFlightKeyframes.compile(fromPreset);
        StageFlightCodec.Scene reread = StageFlightCodec.readSingle(compiled.json());
        assertEquals(fromPreset.points().size(), reread.pointCount());

        var ref = vibe.liteming.dynamicstage.director.StageDirectorSpec.FlightRef.keyframes(
                fromPreset, vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 16);
        var restored = vibe.liteming.dynamicstage.director.StageDirectorSpec.FlightRef.fromJson(ref.toJson());
        assertEquals(ref, restored);
    }

    @Test
    void keyframePathSpecOperationsAndExternalNormalization() throws Exception {
        var k0 = new StageFlightKeyframes.Keyframe(4.0D, 12.0D, -6.0D, 0.0D, -10.0D, 5.0D, 68.0D);
        var starter = StageFlightKeyframes.PathSpec.starterFrom(k0, 0.0D, 0.0D, 24.0D, 20.0D, 0, "hermite", false);
        assertEquals(2, starter.points().size());
        assertEquals(0, starter.tickForKeyframe(0));
        assertEquals(400, starter.tickForKeyframe(1));

        var mid = new StageFlightKeyframes.Keyframe(6.0D, 14.0D, 8.0D, 0.0D, -5.0D, -4.0D, 70.0D);
        var inserted = starter.withInsertedAfter(0, mid);
        assertEquals(3, inserted.points().size());
        assertEquals(mid, inserted.points().get(1));
        assertEquals(200, inserted.tickForKeyframe(1));

        var moved = inserted.withMoved(1, 1);
        assertEquals(mid, moved.points().get(2));
        var removed = moved.withRemoved(2);
        assertEquals(2, removed.points().size());

        // Compiled keyframe JSON preserves anchor_relative=true verbatim through re-import.
        StageFlightCodec.Scene compiled = StageFlightKeyframes.compile(starter);
        StageFlightKeyframes.PathSpec reimported = StageFlightKeyframes.fromCanonicalJson(compiled.json());
        assertEquals(4.0D, reimported.points().get(0).x(), 1e-6);
        assertEquals(12.0D, reimported.points().get(0).y(), 1e-6);

        // External world-space CMDCam JSON (without anchor_relative) normalizes point 0 to origin.
        String external = "{\"duration\":10000,\"loop\":0,\"mode\":\"outside\",\"inter\":\"linear\","
                + "\"smooth_start\":false,\"pitch_mode\":0,\"d_timing\":false,\"points\":["
                + "{\"x\":690,\"y\":-43,\"z\":608,\"rotationYaw\":30,\"rotationPitch\":5,\"roll\":0,\"zoom\":70},"
                + "{\"x\":710,\"y\":-33,\"z\":628,\"rotationYaw\":40,\"rotationPitch\":-5,\"roll\":10,\"zoom\":65}]}";
        StageFlightKeyframes.PathSpec normalized = StageFlightKeyframes.fromCanonicalJson(
                external.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(0.0D, normalized.points().get(0).x(), 1e-6);
        assertEquals(20.0D, normalized.points().get(1).x(), 1e-6);
        assertEquals(10.0D, normalized.points().get(1).y(), 1e-6);
        assertEquals(10.0D, normalized.points().get(1).yaw(), 1e-6);
        assertEquals(65.0D, normalized.points().get(1).fov(), 1e-6);

        // Custom per-keyframe timing ratios round-trip through JSON & compiled CMDCam scenes.
        var retimed = inserted.withKeyframeTime(1, 0.25D);
        assertTrue(retimed.hasCustomTiming());
        assertEquals(0.25D, retimed.resolvedTimes()[1], 1e-6);
        assertEquals(100, retimed.tickForKeyframe(1));
        var restoredRetimed = StageFlightKeyframes.PathSpec.fromJson(retimed.toJson());
        assertEquals(retimed, restoredRetimed);
        StageFlightCodec.Scene compiledRetimed = StageFlightKeyframes.compile(retimed);
        StageFlightKeyframes.PathSpec reimportedRetimed = StageFlightKeyframes.fromCanonicalJson(compiledRetimed.json());
        assertEquals(0.25D, reimportedRetimed.resolvedTimes()[1], 1e-6);

        // Clamping prevents keyframe #2 from crossing past #3 (1.0 - MIN_TIME_GAP).
        var clamped = retimed.withKeyframeTime(1, 1.5D);
        assertTrue(clamped.resolvedTimes()[1] <= 0.99D + 1e-6);

        // First (#1) and last (#N) keyframes can also be dragged inward for start/end holds!
        var delayedStart = retimed.withKeyframeTime(0, 0.15D).withKeyframeTime(2, 0.85D);
        assertEquals(0.15D, delayedStart.resolvedTimes()[0], 1e-6);
        assertEquals(0.85D, delayedStart.resolvedTimes()[2], 1e-6);
        assertEquals(60, delayedStart.tickForKeyframe(0));
        assertEquals(340, delayedStart.tickForKeyframe(2));

        var equalAgain = delayedStart.withEqualTiming();
        assertEquals(0.0D, equalAgain.resolvedTimes()[0], 1e-6);
        assertEquals(0.5D, equalAgain.resolvedTimes()[1], 1e-6);
        assertEquals(1.0D, equalAgain.resolvedTimes()[2], 1e-6);

        // Dragging keyframe #1 past #2 (to t=0.80) automatically reorders it into index 1 (between old #2 and #3)!
        var reordered = equalAgain.withKeyframeTimeReordered(0, 0.80D);
        assertEquals(1, reordered.newIndex());
        assertEquals(equalAgain.points().get(0).x(), reordered.path().points().get(1).x(), 1e-6);
        assertTrue(reordered.path().resolvedTimes()[0] < reordered.path().resolvedTimes()[1]);
        assertTrue(reordered.path().resolvedTimes()[1] < reordered.path().resolvedTimes()[2]);

        // Dragging last keyframe (#3) all the way before #1 (to t=0.05) moves it to index 0!
        var movedToFront = reordered.path().withKeyframeTimeReordered(2, 0.05D);
        assertEquals(0, movedToFront.newIndex());
        assertEquals(reordered.path().points().get(2).z(), movedToFront.path().points().get(0).z(), 1e-6);

        // Batch insert & batch remove keyframes
        var multiInserted = movedToFront.path().withInsertedAllAfter(0, java.util.List.of(k0, mid));
        assertEquals(5, multiInserted.points().size());
        var multiRemoved = multiInserted.withRemovedIndices(java.util.Set.of(1, 2));
        assertEquals(3, multiRemoved.points().size());

        // Zero-pollution insert at playhead: equal-spaced 20s path [0s, 10s, 20s] -> insert at 5s
        // Old nodes MUST stay pinned at 0t (0s), 200t (10s), 400t (20s); new node lands at 100t (5s)!
        var base3 = new StageFlightKeyframes.PathSpec(20.0D, 0, "hermite", false, java.util.List.of(
                new StageFlightKeyframes.Keyframe(0, 0, 0, 0, 0, 0, 70),
                new StageFlightKeyframes.Keyframe(10, 0, 0, 0, 0, 0, 70),
                new StageFlightKeyframes.Keyframe(20, 0, 0, 0, 0, 0, 70)));
        var ins5s = base3.withInsertedAtSec(5.0D, new StageFlightKeyframes.Keyframe(5, 2, 0, 0, 0, 0, 70));
        assertEquals(4, ins5s.path().points().size());
        assertEquals(java.util.List.of(1), ins5s.insertedIndices());
        assertEquals(0, ins5s.path().tickForKeyframe(0));
        assertEquals(100, ins5s.path().tickForKeyframe(1));
        assertEquals(200, ins5s.path().tickForKeyframe(2));
        assertEquals(400, ins5s.path().tickForKeyframe(3));

        // Multi-keyframe paste at playhead 15s preserving exact +2s and +6s relative gaps (extends duration to 21s,
        // while keeping ALL 4 old keyframes frozen at 0t, 100t, 200t, 400t!)
        var pasteItems = java.util.List.of(
                new StageFlightKeyframes.PathSpec.TimedKeyframe(new StageFlightKeyframes.Keyframe(30, 0, 0, 0, 0, 0, 70), 0.0D),
                new StageFlightKeyframes.PathSpec.TimedKeyframe(new StageFlightKeyframes.Keyframe(32, 0, 0, 0, 0, 0, 70), 2.0D),
                new StageFlightKeyframes.PathSpec.TimedKeyframe(new StageFlightKeyframes.Keyframe(36, 0, 0, 0, 0, 0, 70), 6.0D));
        var pastedRes = ins5s.path().withPastedAtSec(15.0D, pasteItems);
        var pPath = pastedRes.path();
        assertEquals(21.0D, pPath.durationSec(), 1e-6);
        assertEquals(7, pPath.points().size());
        // Old nodes untouched at 0t, 100t, 200t, 400t
        assertEquals(0, pPath.tickForKeyframe(0));
        assertEquals(100, pPath.tickForKeyframe(1));
        assertEquals(200, pPath.tickForKeyframe(2));
        assertEquals(400, pPath.tickForKeyframe(5));
        // Pasted nodes at exact 15s (300t), 17s (340t), 21s (420t)!
        assertEquals(java.util.List.of(3, 4, 6), pastedRes.insertedIndices());
        assertEquals(300, pPath.tickForKeyframe(3));
        assertEquals(340, pPath.tickForKeyframe(4));
        assertEquals(420, pPath.tickForKeyframe(6));

        // Exact-tick editing on a single keyframe: move #1 (0t) -> 25s (500t) extends duration to 25s
        // and reorders it to the end while keeping the other keyframes frozen at their exact ticks!
        var exactMoved = base3.withKeyframeAtSecReordered(0, 25.0D);
        assertEquals(25.0D, exactMoved.path().durationSec(), 1e-6);
        assertEquals(2, exactMoved.newIndex());
        assertEquals(200, exactMoved.path().tickForKeyframe(0)); // old #2 stays at 10s (200t)
        assertEquals(400, exactMoved.path().tickForKeyframe(1)); // old #3 stays at 20s (400t)
        assertEquals(500, exactMoved.path().tickForKeyframe(2)); // moved #1 now at 25s (500t)

        // Orthogonal right-edge duration trim: stretching 20s -> 30s and trimming back -> 25s
        // MUST keep existing keyframes pinned at their exact absolute ticks (0t, 100t, 200t, 400t)!
        var extended = ins5s.path().withDurationPreservingKeyframeTimes(30.0D);
        assertEquals(30.0D, extended.durationSec(), 1e-6);
        assertEquals(0, extended.tickForKeyframe(0));
        assertEquals(100, extended.tickForKeyframe(1));
        assertEquals(200, extended.tickForKeyframe(2));
        assertEquals(400, extended.tickForKeyframe(3));

        var trimmed = extended.withDurationPreservingKeyframeTimes(25.0D);
        assertEquals(25.0D, trimmed.durationSec(), 1e-6);
        assertEquals(0, trimmed.tickForKeyframe(0));
        assertEquals(100, trimmed.tickForKeyframe(1));
        assertEquals(200, trimmed.tickForKeyframe(2));
        assertEquals(400, trimmed.tickForKeyframe(3));

        // Orthogonal left-edge trim: trimming 5s off the start of a 25s clip -> 20s clip;
        // absolute segment tick = (clipStart + 100t) + newLocalTick MUST stay at 100t, 200t, 400t!
        var leftTrimmed = trimmed.withLeftTrimPreservingKeyframeTimes(5.0D);
        assertEquals(20.0D, leftTrimmed.durationSec(), 1e-6);
        assertEquals(0, leftTrimmed.tickForKeyframe(0));     // clamped to new start (100t)
        assertEquals(0, leftTrimmed.tickForKeyframe(1));     // was 5s -> now 0s local (=100t abs)
        assertEquals(100, leftTrimmed.tickForKeyframe(2));   // was 10s -> now 5s local (=200t abs)
        assertEquals(300, leftTrimmed.tickForKeyframe(3));   // was 20s -> now 15s local (=400t abs)
    }
}
