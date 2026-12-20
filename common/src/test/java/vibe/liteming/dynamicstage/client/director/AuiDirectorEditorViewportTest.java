package vibe.liteming.dynamicstage.client.director;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuiDirectorEditorViewportTest {

    @Test
    void rawToGuiCoordMatchesMinecraftGuiScaling() {
        // 1920x1080 window at GUI scale 3 -> 640x360 GUI space.
        // Clicking "+ 新增幕" at raw (220, 24) must convert to GUI (73.33, 8.0), so AUI's
        // screenToDocumentPosition (which divides by gui/doc scale = 1/3) recovers doc (220, 24).
        double guiX = AuiDirectorEditorBridge.rawToGuiCoord(220.0D, 1920, 640);
        double guiY = AuiDirectorEditorBridge.rawToGuiCoord(24.0D, 1080, 360);
        assertEquals(220.0D / 3.0D, guiX, 1e-6);
        assertEquals(8.0D, guiY, 1e-6);

        double docX = guiX / (640.0D / 1920.0D);
        double docY = guiY / (360.0D / 1080.0D);
        assertFalse(AuiDirectorEditorBridge.isDocPosInOpenViewport(docX, docY, 1920.0D, 1080.0D),
                "TopBar '+ 新增幕' button must NEVER be treated as open 3D viewport");
    }

    @Test
    void viewportBoxExcludesTopBarInspectorAndTimeline() {
        double w = 1440.0D;
        double h = 810.0D;
        // Center open viewport
        assertTrue(AuiDirectorEditorBridge.isDocPosInOpenViewport(540.0D, 360.0D, w, h));
        // TopBar
        assertFalse(AuiDirectorEditorBridge.isDocPosInOpenViewport(240.0D, 24.0D, w, h));
        // Right Inspector (352px + 10px margin)
        assertFalse(AuiDirectorEditorBridge.isDocPosInOpenViewport(1120.0D, 300.0D, w, h));
        // Bottom Timeline (174px + 10px margin)
        assertFalse(AuiDirectorEditorBridge.isDocPosInOpenViewport(500.0D, 700.0D, w, h));
    }

    @Test
    void undoRedoAndClipboardWorkForEventsAndKeyframes() {
        AuiDirectorHistory.clear();
        StageDirectorSpec.EventSpec ev1 = new StageDirectorSpec.EventSpec(
                "wave_1", 40, 1, 0, "", new Vec3(0, 6, 12), 180.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.CUE, "", "", StageDirectorSpec.EventSpec.Role.MOB,
                "yh:wave_spell", "{}", "");
        StageDirectorSpec.Segment seg1 = new StageDirectorSpec.Segment(
                "seg_1", "幕 1", 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(), null, List.of(), List.of(ev1)).withLodMovementScale(3.5F);
        StageDirectorSpec spec1 = StageDirectorSpec.EMPTY.withSegment(seg1);
        StageDirectorSpec spec2 = StageDirectorSpec.EMPTY.withSegment(seg1.withLodMovementScale(6.0F));

        // Round-trip per-segment lod_movement_scale
        StageDirectorSpec decoded = StageDirectorSpec.fromJson(spec2.toJson());
        assertEquals(6.0F, decoded.segments().get(0).lodMovementScale());

        // Undo & Redo
        AuiDirectorHistory.recordUndo(spec1);
        assertTrue(AuiDirectorHistory.canUndo());
        assertFalse(AuiDirectorHistory.canRedo());
        assertEquals(spec1, AuiDirectorHistory.undo(spec2));
        assertTrue(AuiDirectorHistory.canRedo());
        assertEquals(spec2, AuiDirectorHistory.redo(spec1));
        assertNull(AuiDirectorHistory.redo(spec2));

        // Copy & Paste Event with unique ID at playhead tick
        AuiDirectorHistory.copyEvent(ev1);
        assertEquals(AuiDirectorHistory.ClipboardKind.TIMELINE_BUNDLE, AuiDirectorHistory.clipboardKind());
        StageDirectorSpec.EventSpec pasted1 = AuiDirectorHistory.buildPastedEvent(seg1, 120);
        assertNotNull(pasted1);
        assertEquals("wave_1_copy_1", pasted1.id());
        assertEquals(120, pasted1.atTick());
        StageDirectorSpec.Segment withCopy = seg1.withEvent(pasted1);
        StageDirectorSpec.EventSpec pasted2 = AuiDirectorHistory.buildPastedEvent(withCopy, 200);
        assertNotNull(pasted2);
        assertEquals("wave_1_copy_2", pasted2.id());

        // Copy Keyframe switches clipboard kind
        var kf = new StageFlightKeyframes.Keyframe(1, 2, 3, 4, 5, 6, 70);
        AuiDirectorHistory.copyKeyframe(kf);
        assertEquals(AuiDirectorHistory.ClipboardKind.KEYFRAMES, AuiDirectorHistory.clipboardKind());
        assertEquals(kf, AuiDirectorHistory.clipboardKeyframe());
        AuiDirectorHistory.clear();
    }

    @Test
    void crossTrackMultiSelectCopyPasteNudgeAndDeletePreservesRelativeTiming() {
        AuiDirectorHistory.clear();
        var f1 = StageDirectorSpec.FlightRef.preset(
                vibe.liteming.dynamicstage.flight.StageFlightPresets.PresetSpec.defaults(
                        vibe.liteming.dynamicstage.flight.StageFlightPresets.Preset.FORWARD),
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 16);
        var c1 = new StageDirectorSpec.FlightClip("cam_1", 40, f1);
        var fx1 = new StageDirectorSpec.BackdropEffectClip("blur_1", 60, 40,
                StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR, 10.0F,
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 10);
        var ev1 = new StageDirectorSpec.EventSpec(
                "wave_1", 90, 1, 0, "", new Vec3(0, 6, 12), 180.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.CUE, "", "", StageDirectorSpec.EventSpec.Role.MOB,
                "yh:wave_spell", "{}", "");
        StageDirectorSpec.Segment seg = new StageDirectorSpec.Segment(
                "seg_1", "幕 1", 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(), null, List.of(), List.of(ev1))
                .withFlightClip(c1)
                .withBackdropEffect(fx1);

        // Select across all 3 tracks simultaneously
        AuiDirectorHistory.toggleFlightClip("cam_1");
        AuiDirectorHistory.toggleEffect("blur_1");
        AuiDirectorHistory.toggleEvent("wave_1");
        assertEquals(3, AuiDirectorHistory.timelineSelectionCount());

        var bundle = AuiDirectorHistory.copySelectedTimelineBundle(seg);
        assertNotNull(bundle);
        assertEquals(40, bundle.anchorTick());
        assertEquals(3, bundle.totalCount());

        // Paste entire cross-track choreography at playhead tick 200 -> exact relative offsets (0, +20, +50)
        var pasted = AuiDirectorHistory.pasteTimelineBundle(seg, 200);
        assertNotNull(pasted);
        assertEquals(3, pasted.totalCount());
        StageDirectorSpec.Segment afterPaste = pasted.segment();
        assertEquals(200, afterPaste.findFlightClip(pasted.pastedFlightIds().get(0)).atTick());
        assertEquals(220, afterPaste.findBackdropEffect(pasted.pastedEffectIds().get(0)).atTick());
        assertEquals(250, afterPaste.events().stream()
                .filter(e -> e.id().equals(pasted.pastedEventIds().get(0))).findFirst().orElseThrow().atTick());

        // Nudge all 3 pasted items together by +15t
        AuiDirectorHistory.setTimelineSelection(pasted.pastedFlightIds(), pasted.pastedEffectIds(), pasted.pastedEventIds());
        StageDirectorSpec.Segment nudged = AuiDirectorHistory.nudgeSelectedTimeline(afterPaste, 15);
        assertNotNull(nudged);
        assertEquals(215, nudged.findFlightClip(pasted.pastedFlightIds().get(0)).atTick());
        assertEquals(235, nudged.findBackdropEffect(pasted.pastedEffectIds().get(0)).atTick());
        assertEquals(265, nudged.events().stream()
                .filter(e -> e.id().equals(pasted.pastedEventIds().get(0))).findFirst().orElseThrow().atTick());

        // Bulk delete removes all 3 pasted items atomically while keeping originals intact
        var del = AuiDirectorHistory.deleteSelectedTimeline(nudged);
        assertEquals(3, del.removedCount());
        assertEquals(1, del.segment().flightClips().size());
        assertEquals(1, del.segment().backdropEffects().size());
        assertEquals(1, del.segment().events().size());
        AuiDirectorHistory.clear();
    }

    @Test
    void boundaryPacketAndColorParsingRoundTrip() {
        assertEquals(-1, AuiDirectorEditorBridge.parseBoundaryColor("client"));
        assertEquals(-1, AuiDirectorEditorBridge.parseBoundaryColor(""));
        assertEquals(0xFF4858, AuiDirectorEditorBridge.parseBoundaryColor("#ff4858"));

        var pkt = vibe.liteming.dynamicstage.network.StageDirectorActionPacket.updateBoundary(
                32, 96, 24, 0x33CCFF, false, true);
        io.netty.buffer.ByteBuf raw = io.netty.buffer.Unpooled.buffer();
        try {
            net.minecraft.network.FriendlyByteBuf buf = new net.minecraft.network.FriendlyByteBuf(raw);
            vibe.liteming.dynamicstage.network.StageDirectorActionPacket.encode(pkt, buf);
            var decoded = vibe.liteming.dynamicstage.network.StageDirectorActionPacket.decode(buf);
            assertEquals(vibe.liteming.dynamicstage.network.StageDirectorActionPacket.Action.UPDATE_BOUNDARY, decoded.action());
            var ub = (vibe.liteming.dynamicstage.network.StageDirectorActionPacket.UpdateBoundary) decoded.payload();
            assertEquals(32, ub.width());
            assertEquals(96, ub.depth());
            assertEquals(24, ub.height());
            assertEquals(0x33CCFF, ub.color());
            assertFalse(ub.boundaryBarrier());
            assertTrue(ub.confineEntities());
        } finally {
            raw.release();
        }
    }

    @Test
    void multiClipFlightAndBackdropBlurEffectRoundTripAndSample() {
        var f1 = StageDirectorSpec.FlightRef.preset(
                vibe.liteming.dynamicstage.flight.StageFlightPresets.PresetSpec.defaults(
                        vibe.liteming.dynamicstage.flight.StageFlightPresets.Preset.FORWARD),
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 16);
        var f2 = StageDirectorSpec.FlightRef.preset(
                vibe.liteming.dynamicstage.flight.StageFlightPresets.PresetSpec.defaults(
                        vibe.liteming.dynamicstage.flight.StageFlightPresets.Preset.DIVE),
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.BLUR, 20);
        var c1 = new StageDirectorSpec.FlightClip("cam_1", 60, f1);
        var c2 = new StageDirectorSpec.FlightClip("cam_2", 300, f2);
        var blur = new StageDirectorSpec.BackdropEffectClip("blur_1", 100, 80,
                StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR, 12.0F,
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 20);
        var fadeOut = new StageDirectorSpec.BackdropEffectClip("fade_1", 400, 40,
                StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_OUT, 0.0F,
                vibe.liteming.dynamicstage.stage.StageClientScene.Transition.FADE, 16);

        StageDirectorSpec.Segment seg = new StageDirectorSpec.Segment(
                "seg_1", "幕 1", 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(), null, List.of(), List.of())
                .withFlightClip(c1)
                .withFlightClip(c2)
                .withBackdropEffect(blur)
                .withBackdropEffect(fadeOut);

        StageDirectorSpec spec = StageDirectorSpec.EMPTY.withSegment(seg);
        StageDirectorSpec decoded = StageDirectorSpec.fromJson(spec.toJson());
        StageDirectorSpec.Segment restored = decoded.segments().get(0);
        assertEquals(2, restored.flightClips().size());
        assertNull(restored.activeFlightClipAt(30));
        assertEquals("cam_1", restored.activeFlightClipAt(60).id());
        assertEquals("cam_1", restored.activeFlightClipAt(299).id());
        assertEquals("cam_2", restored.activeFlightClipAt(300).id());

        assertEquals(2, restored.backdropEffects().size());
        StageDirectorSpec.BackdropEffectClip rBlur = restored.findBackdropEffect("blur_1");
        assertNotNull(rBlur);
        assertEquals(0.0F, rBlur.sampleBlurAt(99), 1e-4F);
        assertEquals(6.0F, rBlur.sampleBlurAt(110), 1e-3F);
        assertEquals(12.0F, rBlur.sampleBlurAt(140), 1e-4F);
        assertEquals(6.0F, rBlur.sampleBlurAt(170), 1e-3F);
        assertEquals(0.0F, rBlur.sampleBlurAt(180), 1e-4F);

        // Left-edge trim keeps right end (180t) fixed while shortening duration cleanly
        var trimmedBlur = rBlur.withTrimmedStart(120);
        assertEquals(120, trimmedBlur.atTick());
        assertEquals(60, trimmedBlur.durationTicks());
        assertEquals(180, trimmedBlur.endTick());

        // ScaleKeyframe and BoundaryKeyframe round-trip & sample smoothly
        StageDirectorSpec.Segment autoSeg = restored
                .withScaleKey(new StageDirectorSpec.ScaleKeyframe("sk_1", 0, 6.0F, StageDirectorSpec.Easing.SMOOTH))
                .withScaleKey(new StageDirectorSpec.ScaleKeyframe("sk_2", 100, 1.0F, StageDirectorSpec.Easing.LINEAR))
                .withBoundaryKey(new StageDirectorSpec.BoundaryKeyframe("bk_1", 0, 60, 60, 18, StageDirectorSpec.Easing.LINEAR))
                .withBoundaryKey(new StageDirectorSpec.BoundaryKeyframe("bk_2", 100, 100, 80, 38, StageDirectorSpec.Easing.SMOOTH));

        StageDirectorSpec autoDecoded = StageDirectorSpec.fromJson(StageDirectorSpec.EMPTY.withSegment(autoSeg).toJson());
        StageDirectorSpec.Segment rAuto = autoDecoded.segments().get(0);
        assertEquals(2, rAuto.scaleKeys().size());
        assertEquals(3.5F, StageDirectorSpec.ScaleKeyframe.sampleAt(rAuto.scaleKeys(), 50, 1.0F), 1e-3F);
        assertEquals(2, rAuto.boundaryKeys().size());
        var midBd = StageDirectorSpec.BoundaryKeyframe.sampleAt(
                rAuto.boundaryKeys(), 50, vibe.liteming.dynamicstage.stage.StageBoundary.defaults());
        assertEquals(80, midBd.width());
        assertEquals(70, midBd.depth());
        assertEquals(28, midBd.height());
    }

    @Test
    void timelineViewportZoomPanRulerAndFiveTrackMultiSelection() {
        TimelineViewport vp = new TimelineViewport();
        vp.setTotalTicks(3000);
        assertFalse(vp.isZoomed());
        assertEquals(1.0D, vp.zoomLevel(), 1e-6);
        assertEquals(0.0D, vp.tickToPercent(0), 1e-6);
        assertEquals(100.0D, vp.tickToPercent(3000), 1e-6);

        // Anchor zoom at 25% of viewport (tick 750) -> tick 750 must remain at exact 25% after zooming in 2x!
        vp.zoomAroundFraction(0.25D, 0.5D);
        assertTrue(vp.isZoomed());
        assertEquals(2.0D, vp.zoomLevel(), 1e-6);
        assertEquals(25.0D, vp.tickToPercent(750), 1e-6);
        assertEquals(1500.0D, vp.viewSpanTicks(), 1e-6);
        assertEquals(375.0D, vp.viewStartTick(), 1e-6);

        // Proportional width without fake 6% clamping: 100t clip inside 1500t window is exact 6.6667%
        assertEquals(100.0D / 1500.0D * 100.0D, vp.spanToPercent(100), 1e-4);
        assertTrue(vp.isRangeVisible(400, 500));
        assertFalse(vp.isRangeVisible(0, 200));

        // Panning clamps safely within [0, totalTicks - viewSpanTicks]
        vp.setPanFraction(1.0D);
        assertEquals(1500.0D, vp.viewStartTick(), 1e-6);
        assertEquals(3000.0D, vp.viewEndTick(), 1e-6);
        assertEquals(1500, vp.fractionToTick(0.0D));
        assertEquals(3000, vp.fractionToTick(1.0D));

        // Adaptive ruler step shrinks as we zoom in tightly
        int wideStep = vp.chooseRulerStep(8);
        vp.zoomAroundFraction(0.5D, 0.05D); // zoom down to 75t window
        int fineStep = vp.chooseRulerStep(8);
        assertTrue(fineStep < wideStep, "Zooming in must refine ruler step");

        // Fit all resets cleanly
        vp.fitAll();
        assertFalse(vp.isZoomed());
        assertEquals(0.0D, vp.viewStartTick(), 1e-6);
        assertEquals(3000.0D, vp.viewSpanTicks(), 1e-6);

        // 5-track cross-track selection, copy, paste & nudge including ScaleKeyframe and BoundaryKeyframe
        AuiDirectorHistory.clear();
        var seg = new StageDirectorSpec.Segment(
                "seg_1", "幕 1", 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(), null, List.of(), List.of())
                .withScaleKey(new StageDirectorSpec.ScaleKeyframe("sk_1", 40, 2.5F, StageDirectorSpec.Easing.SMOOTH))
                .withBoundaryKey(new StageDirectorSpec.BoundaryKeyframe("bk_1", 80, 90, 90, 24, StageDirectorSpec.Easing.LINEAR));
        AuiDirectorHistory.selectAllTimeline(seg);
        assertEquals(2, AuiDirectorHistory.timelineSelectionCount());
        var bundle = AuiDirectorHistory.copySelectedTimelineBundle(seg);
        assertNotNull(bundle);
        assertEquals(40, bundle.anchorTick());
        assertEquals(2, bundle.totalCount());

        var pasted = AuiDirectorHistory.pasteTimelineBundle(seg, 200);
        assertNotNull(pasted);
        assertEquals(1, pasted.pastedScaleKeyIds().size());
        assertEquals(1, pasted.pastedBoundaryKeyIds().size());
        assertEquals(200, pasted.segment().findScaleKey(pasted.pastedScaleKeyIds().get(0)).atTick());
        assertEquals(240, pasted.segment().findBoundaryKey(pasted.pastedBoundaryKeyIds().get(0)).atTick());

        // Geometric 3-zone clip hit-testing: strict bounds, tight 7px edge zone, narrow (<28px) clips body-only
        assertEquals(-1, AuiDirectorEditorBridge.classifyClipZone(103.0D, 100.0D, 120.0D, true, true));
        assertEquals(0, AuiDirectorEditorBridge.classifyClipZone(112.0D, 100.0D, 120.0D, true, true));
        assertEquals(0, AuiDirectorEditorBridge.classifyClipZone(160.0D, 100.0D, 120.0D, true, true));
        assertEquals(1, AuiDirectorEditorBridge.classifyClipZone(216.0D, 100.0D, 120.0D, true, true));
        // Out-of-bounds click in blank space to the right MUST NOT trigger right-edge shrink!
        assertEquals(0, AuiDirectorEditorBridge.classifyClipZone(235.0D, 100.0D, 120.0D, true, true));
        // Narrow (<28px) zoomed-out clip stays body-only to prevent accidental edge misclicks
        assertEquals(0, AuiDirectorEditorBridge.classifyClipZone(102.0D, 100.0D, 20.0D, true, true));
        assertEquals(0, AuiDirectorEditorBridge.classifyClipZone(118.0D, 100.0D, 20.0D, true, true));
    }
}
