package vibe.liteming.dynamicstage.client.director;

import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Client-side bounded Undo/Redo history, unified cross-track timeline multi-selection, and bulk
 * copy/cut/paste/nudge/delete clipboard for the AUI Director Studio.
 *
 * <p>Covers all 5 timeline item types uniformly across tracks and segments while preserving exact
 * relative tick offsets: Flight Clips, Backdrop Effects, Event Points, Scale Keyframes, and
 * Boundary Keyframes — plus multi-keyframe selection inside a CMDCam flight clip.</p>
 */
final class AuiDirectorHistory {

    static final int MAX_HISTORY = 40;

    enum ClipboardKind { NONE, TIMELINE_BUNDLE, KEYFRAMES }

    record TimelineBundle(
            int anchorTick,
            List<StageDirectorSpec.FlightClip> flightClips,
            List<StageDirectorSpec.BackdropEffectClip> effects,
            List<StageDirectorSpec.EventSpec> events,
            List<StageDirectorSpec.ScaleKeyframe> scaleKeys,
            List<StageDirectorSpec.BoundaryKeyframe> boundaryKeys
    ) {
        int totalCount() {
            return flightClips.size() + effects.size() + events.size() + scaleKeys.size() + boundaryKeys.size();
        }

        boolean isEmpty() {
            return totalCount() == 0;
        }

        String describe() {
            List<String> parts = new ArrayList<>();
            if (!flightClips.isEmpty()) parts.add("镜头 " + flightClips.size());
            if (!effects.isEmpty()) parts.add("模糊/过渡 " + effects.size());
            if (!events.isEmpty()) parts.add("点位 " + events.size());
            if (!scaleKeys.isEmpty()) parts.add("倍率帧 " + scaleKeys.size());
            if (!boundaryKeys.isEmpty()) parts.add("边界帧 " + boundaryKeys.size());
            return totalCount() + " 项" + (parts.isEmpty() ? "" : "（" + String.join(" · ", parts) + "）");
        }
    }

    record PasteResult(
            StageDirectorSpec.Segment segment,
            List<String> pastedFlightIds,
            List<String> pastedEffectIds,
            List<String> pastedEventIds,
            List<String> pastedScaleKeyIds,
            List<String> pastedBoundaryKeyIds
    ) {
        int totalCount() {
            return pastedFlightIds.size() + pastedEffectIds.size() + pastedEventIds.size()
                    + pastedScaleKeyIds.size() + pastedBoundaryKeyIds.size();
        }
    }

    record DeleteResult(StageDirectorSpec.Segment segment, int removedCount) {
    }

    private static final Deque<StageDirectorSpec> UNDO = new ArrayDeque<>();
    private static final Deque<StageDirectorSpec> REDO = new ArrayDeque<>();

    // Unified cross-track timeline selection sets (all 5 timeline item types)
    private static final Set<String> SEL_FLIGHT_CLIPS = new LinkedHashSet<>();
    private static final Set<String> SEL_EFFECTS = new LinkedHashSet<>();
    private static final Set<String> SEL_EVENTS = new LinkedHashSet<>();
    private static final Set<String> SEL_SCALE_KEYS = new LinkedHashSet<>();
    private static final Set<String> SEL_BOUNDARY_KEYS = new LinkedHashSet<>();
    // Multi-keyframe selection inside the currently selected CMDCam flight clip
    private static final TreeSet<Integer> SEL_KEYFRAMES = new TreeSet<>();

    @Nullable private static TimelineBundle copiedBundle;
    private static List<StageFlightKeyframes.PathSpec.TimedKeyframe> copiedKeyframes = List.of();
    private static ClipboardKind clipboardKind = ClipboardKind.NONE;

    private AuiDirectorHistory() {
    }

    // ---- Undo / Redo ----

    static void recordUndo(@Nullable StageDirectorSpec previous) {
        if (previous == null) return;
        if (!UNDO.isEmpty() && UNDO.peekLast().equals(previous)) return;
        UNDO.addLast(previous);
        while (UNDO.size() > MAX_HISTORY) UNDO.removeFirst();
        REDO.clear();
    }

    @Nullable
    static StageDirectorSpec undo(StageDirectorSpec current) {
        if (UNDO.isEmpty()) return null;
        StageDirectorSpec previous = UNDO.removeLast();
        if (current != null) {
            REDO.addLast(current);
            while (REDO.size() > MAX_HISTORY) REDO.removeFirst();
        }
        return previous;
    }

    @Nullable
    static StageDirectorSpec redo(StageDirectorSpec current) {
        if (REDO.isEmpty()) return null;
        StageDirectorSpec next = REDO.removeLast();
        if (current != null) {
            UNDO.addLast(current);
            while (UNDO.size() > MAX_HISTORY) UNDO.removeFirst();
        }
        return next;
    }

    static boolean canUndo() { return !UNDO.isEmpty(); }
    static boolean canRedo() { return !REDO.isEmpty(); }

    // ---- Cross-Track Selection ----

    static void clearTimelineSelection() {
        SEL_FLIGHT_CLIPS.clear();
        SEL_EFFECTS.clear();
        SEL_EVENTS.clear();
        SEL_SCALE_KEYS.clear();
        SEL_BOUNDARY_KEYS.clear();
    }

    static void clearKeyframeSelection() {
        SEL_KEYFRAMES.clear();
    }

    static void selectOnlyFlightClip(String id) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (id != null && !id.isEmpty()) SEL_FLIGHT_CLIPS.add(id);
    }

    static void selectOnlyEffect(String id) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (id != null && !id.isEmpty()) SEL_EFFECTS.add(id);
    }

    static void selectOnlyEvent(String id) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (id != null && !id.isEmpty()) SEL_EVENTS.add(id);
    }

    static void selectOnlyScaleKey(String id) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (id != null && !id.isEmpty()) SEL_SCALE_KEYS.add(id);
    }

    static void selectOnlyBoundaryKey(String id) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (id != null && !id.isEmpty()) SEL_BOUNDARY_KEYS.add(id);
    }

    static void toggleFlightClip(String id) {
        clearKeyframeSelection();
        if (id == null || id.isEmpty()) return;
        if (!SEL_FLIGHT_CLIPS.remove(id)) SEL_FLIGHT_CLIPS.add(id);
    }

    static void toggleEffect(String id) {
        clearKeyframeSelection();
        if (id == null || id.isEmpty()) return;
        if (!SEL_EFFECTS.remove(id)) SEL_EFFECTS.add(id);
    }

    static void toggleEvent(String id) {
        clearKeyframeSelection();
        if (id == null || id.isEmpty()) return;
        if (!SEL_EVENTS.remove(id)) SEL_EVENTS.add(id);
    }

    static void toggleScaleKey(String id) {
        clearKeyframeSelection();
        if (id == null || id.isEmpty()) return;
        if (!SEL_SCALE_KEYS.remove(id)) SEL_SCALE_KEYS.add(id);
    }

    static void toggleBoundaryKey(String id) {
        clearKeyframeSelection();
        if (id == null || id.isEmpty()) return;
        if (!SEL_BOUNDARY_KEYS.remove(id)) SEL_BOUNDARY_KEYS.add(id);
    }

    static void selectOnlyKeyframe(int index) {
        clearKeyframeSelection();
        if (index >= 0) SEL_KEYFRAMES.add(index);
    }

    static void toggleKeyframe(int index) {
        clearTimelineSelection();
        if (index < 0) return;
        if (!SEL_KEYFRAMES.remove(index)) SEL_KEYFRAMES.add(index);
    }

    static void selectKeyframeRange(int fromIndex, int toIndex) {
        clearTimelineSelection();
        int lo = Math.max(0, Math.min(fromIndex, toIndex));
        int hi = Math.max(fromIndex, toIndex);
        for (int i = lo; i <= hi; i++) SEL_KEYFRAMES.add(i);
    }

    static void selectAllTimeline(StageDirectorSpec.Segment seg) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (seg == null) return;
        for (StageDirectorSpec.FlightClip c : seg.flightClips()) SEL_FLIGHT_CLIPS.add(c.id());
        for (StageDirectorSpec.BackdropEffectClip fx : seg.backdropEffects()) SEL_EFFECTS.add(fx.id());
        for (StageDirectorSpec.EventSpec ev : seg.events()) SEL_EVENTS.add(ev.id());
        for (StageDirectorSpec.ScaleKeyframe sk : seg.scaleKeys()) SEL_SCALE_KEYS.add(sk.id());
        for (StageDirectorSpec.BoundaryKeyframe bk : seg.boundaryKeys()) SEL_BOUNDARY_KEYS.add(bk.id());
    }

    static void setTimelineSelection(List<String> flightIds, List<String> effectIds, List<String> eventIds) {
        setTimelineSelection(flightIds, effectIds, eventIds, List.of(), List.of());
    }

    static void setTimelineSelection(List<String> flightIds, List<String> effectIds, List<String> eventIds,
                                     List<String> scaleKeyIds, List<String> boundaryKeyIds) {
        clearTimelineSelection();
        clearKeyframeSelection();
        if (flightIds != null) SEL_FLIGHT_CLIPS.addAll(flightIds);
        if (effectIds != null) SEL_EFFECTS.addAll(effectIds);
        if (eventIds != null) SEL_EVENTS.addAll(eventIds);
        if (scaleKeyIds != null) SEL_SCALE_KEYS.addAll(scaleKeyIds);
        if (boundaryKeyIds != null) SEL_BOUNDARY_KEYS.addAll(boundaryKeyIds);
    }

    static void pruneSelection(@Nullable StageDirectorSpec.Segment seg) {
        if (seg == null) {
            clearTimelineSelection();
            clearKeyframeSelection();
            return;
        }
        SEL_FLIGHT_CLIPS.removeIf(id -> seg.findFlightClip(id) == null);
        SEL_EFFECTS.removeIf(id -> seg.findBackdropEffect(id) == null);
        SEL_EVENTS.removeIf(id -> seg.events().stream().noneMatch(e -> e.id().equals(id)));
        SEL_SCALE_KEYS.removeIf(id -> seg.findScaleKey(id) == null);
        SEL_BOUNDARY_KEYS.removeIf(id -> seg.findBoundaryKey(id) == null);
    }

    static boolean isFlightClipSelected(String id) { return SEL_FLIGHT_CLIPS.contains(id); }
    static boolean isEffectSelected(String id) { return SEL_EFFECTS.contains(id); }
    static boolean isEventSelected(String id) { return SEL_EVENTS.contains(id); }
    static boolean isScaleKeySelected(String id) { return SEL_SCALE_KEYS.contains(id); }
    static boolean isBoundaryKeySelected(String id) { return SEL_BOUNDARY_KEYS.contains(id); }
    static boolean isKeyframeSelected(int index) { return SEL_KEYFRAMES.contains(index); }
    static Set<Integer> selectedKeyframeIndices() { return Set.copyOf(SEL_KEYFRAMES); }

    static int timelineSelectionCount() {
        return SEL_FLIGHT_CLIPS.size() + SEL_EFFECTS.size() + SEL_EVENTS.size()
                + SEL_SCALE_KEYS.size() + SEL_BOUNDARY_KEYS.size();
    }

    static String describeTimelineSelection() {
        List<String> parts = new ArrayList<>();
        if (!SEL_FLIGHT_CLIPS.isEmpty()) parts.add("镜头 " + SEL_FLIGHT_CLIPS.size());
        if (!SEL_EFFECTS.isEmpty()) parts.add("模糊/过渡 " + SEL_EFFECTS.size());
        if (!SEL_EVENTS.isEmpty()) parts.add("点位 " + SEL_EVENTS.size());
        if (!SEL_SCALE_KEYS.isEmpty()) parts.add("倍率帧 " + SEL_SCALE_KEYS.size());
        if (!SEL_BOUNDARY_KEYS.isEmpty()) parts.add("边界帧 " + SEL_BOUNDARY_KEYS.size());
        return timelineSelectionCount() + " 项" + (parts.isEmpty() ? "" : "（" + String.join(" · ", parts) + "）");
    }

    // ---- Clipboard ----

    static ClipboardKind clipboardKind() { return clipboardKind; }

    @Nullable
    static TimelineBundle clipboardBundle() { return copiedBundle; }

    static List<StageFlightKeyframes.PathSpec.TimedKeyframe> clipboardTimedKeyframes() { return copiedKeyframes; }

    static List<StageFlightKeyframes.Keyframe> clipboardKeyframes() {
        return copiedKeyframes.stream().map(StageFlightKeyframes.PathSpec.TimedKeyframe::keyframe).toList();
    }

    @Nullable
    static StageFlightKeyframes.Keyframe clipboardKeyframe() {
        return copiedKeyframes.isEmpty() ? null : copiedKeyframes.get(0).keyframe();
    }

    static void copyEvent(StageDirectorSpec.EventSpec event) {
        copiedBundle = new TimelineBundle(event.atTick(), List.of(), List.of(), List.of(event), List.of(), List.of());
        copiedKeyframes = List.of();
        clipboardKind = ClipboardKind.TIMELINE_BUNDLE;
    }

    static void copyKeyframe(StageFlightKeyframes.Keyframe keyframe) {
        copyTimedKeyframes(List.of(new StageFlightKeyframes.PathSpec.TimedKeyframe(keyframe, 0.0D)));
    }

    static void copyTimedKeyframes(List<StageFlightKeyframes.PathSpec.TimedKeyframe> keyframes) {
        copiedKeyframes = List.copyOf(keyframes);
        clipboardKind = keyframes.isEmpty() ? ClipboardKind.NONE : ClipboardKind.KEYFRAMES;
    }

    @Nullable
    static TimelineBundle copySelectedTimelineBundle(StageDirectorSpec.Segment seg) {
        if (seg == null) return null;
        pruneSelection(seg);
        List<StageDirectorSpec.FlightClip> flights = new ArrayList<>();
        List<StageDirectorSpec.BackdropEffectClip> effects = new ArrayList<>();
        List<StageDirectorSpec.EventSpec> events = new ArrayList<>();
        List<StageDirectorSpec.ScaleKeyframe> scales = new ArrayList<>();
        List<StageDirectorSpec.BoundaryKeyframe> boundaries = new ArrayList<>();
        int minTick = Integer.MAX_VALUE;

        for (StageDirectorSpec.FlightClip c : seg.flightClips()) {
            if (SEL_FLIGHT_CLIPS.contains(c.id())) {
                flights.add(c);
                minTick = Math.min(minTick, c.atTick());
            }
        }
        for (StageDirectorSpec.BackdropEffectClip fx : seg.backdropEffects()) {
            if (SEL_EFFECTS.contains(fx.id())) {
                effects.add(fx);
                minTick = Math.min(minTick, fx.atTick());
            }
        }
        for (StageDirectorSpec.EventSpec ev : seg.events()) {
            if (SEL_EVENTS.contains(ev.id())) {
                events.add(ev);
                minTick = Math.min(minTick, ev.atTick());
            }
        }
        for (StageDirectorSpec.ScaleKeyframe sk : seg.scaleKeys()) {
            if (SEL_SCALE_KEYS.contains(sk.id())) {
                scales.add(sk);
                minTick = Math.min(minTick, sk.atTick());
            }
        }
        for (StageDirectorSpec.BoundaryKeyframe bk : seg.boundaryKeys()) {
            if (SEL_BOUNDARY_KEYS.contains(bk.id())) {
                boundaries.add(bk);
                minTick = Math.min(minTick, bk.atTick());
            }
        }
        if (flights.isEmpty() && effects.isEmpty() && events.isEmpty() && scales.isEmpty() && boundaries.isEmpty()) {
            return null;
        }
        TimelineBundle bundle = new TimelineBundle(minTick, List.copyOf(flights), List.copyOf(effects),
                List.copyOf(events), List.copyOf(scales), List.copyOf(boundaries));
        copiedBundle = bundle;
        copiedKeyframes = List.of();
        clipboardKind = ClipboardKind.TIMELINE_BUNDLE;
        return bundle;
    }

    @Nullable
    static PasteResult pasteTimelineBundle(StageDirectorSpec.Segment seg, int targetTick) {
        if (copiedBundle == null || copiedBundle.isEmpty() || seg == null) return null;
        StageDirectorSpec.Segment cur = seg;
        List<String> newFlights = new ArrayList<>();
        List<String> newEffects = new ArrayList<>();
        List<String> newEvents = new ArrayList<>();
        List<String> newScales = new ArrayList<>();
        List<String> newBoundaries = new ArrayList<>();

        for (StageDirectorSpec.FlightClip fc : copiedBundle.flightClips()) {
            if (cur.flightClips().size() >= StageDirectorSpec.MAX_FLIGHT_CLIPS_PER_SEGMENT) break;
            int atTick = clampTick(targetTick + (fc.atTick() - copiedBundle.anchorTick()));
            StageDirectorSpec.Segment snap = cur;
            String id = uniqueCopyId(fc.id(), cand -> snap.findFlightClip(cand) != null);
            cur = cur.withFlightClip(new StageDirectorSpec.FlightClip(id, atTick, fc.flight()));
            newFlights.add(id);
        }
        for (StageDirectorSpec.BackdropEffectClip fx : copiedBundle.effects()) {
            if (cur.backdropEffects().size() >= StageDirectorSpec.MAX_BACKDROP_EFFECTS_PER_SEGMENT) break;
            int atTick = clampTick(targetTick + (fx.atTick() - copiedBundle.anchorTick()));
            StageDirectorSpec.Segment snap = cur;
            String id = uniqueCopyId(fx.id(), cand -> snap.findBackdropEffect(cand) != null);
            cur = cur.withBackdropEffect(new StageDirectorSpec.BackdropEffectClip(
                    id, atTick, fx.durationTicks(), fx.kind(), fx.blurRadius(),
                    fx.transition(), fx.transitionTicks()));
            newEffects.add(id);
        }
        for (StageDirectorSpec.EventSpec ev : copiedBundle.events()) {
            if (cur.events().size() >= StageDirectorSpec.MAX_EVENTS_PER_SEGMENT) break;
            int atTick = clampTick(targetTick + (ev.atTick() - copiedBundle.anchorTick()));
            StageDirectorSpec.Segment snap = cur;
            String id = uniqueCopyId(ev.id(), cand -> snap.events().stream().anyMatch(e -> e.id().equals(cand)));
            cur = cur.withEvent(new StageDirectorSpec.EventSpec(
                    id, atTick, ev.repeatCount(), ev.repeatIntervalTicks(),
                    ev.triggerId(), ev.pos(), ev.yaw(), ev.pitch(),
                    ev.kind(), ev.entityType(), ev.entityNbt(), ev.role(),
                    ev.cueId(), ev.payloadJson(), ev.command()));
            newEvents.add(id);
        }
        for (StageDirectorSpec.ScaleKeyframe sk : copiedBundle.scaleKeys()) {
            if (cur.scaleKeys().size() >= StageDirectorSpec.MAX_AUTOMATION_KEYS_PER_SEGMENT) break;
            int atTick = clampTick(targetTick + (sk.atTick() - copiedBundle.anchorTick()));
            StageDirectorSpec.Segment snap = cur;
            String id = uniqueCopyId(sk.id(), cand -> snap.findScaleKey(cand) != null);
            cur = cur.withScaleKey(new StageDirectorSpec.ScaleKeyframe(id, atTick, sk.scale(), sk.easing()));
            newScales.add(id);
        }
        for (StageDirectorSpec.BoundaryKeyframe bk : copiedBundle.boundaryKeys()) {
            if (cur.boundaryKeys().size() >= StageDirectorSpec.MAX_AUTOMATION_KEYS_PER_SEGMENT) break;
            int atTick = clampTick(targetTick + (bk.atTick() - copiedBundle.anchorTick()));
            StageDirectorSpec.Segment snap = cur;
            String id = uniqueCopyId(bk.id(), cand -> snap.findBoundaryKey(cand) != null);
            cur = cur.withBoundaryKey(new StageDirectorSpec.BoundaryKeyframe(
                    id, atTick, bk.width(), bk.depth(), bk.height(), bk.easing()));
            newBoundaries.add(id);
        }
        return new PasteResult(cur, List.copyOf(newFlights), List.copyOf(newEffects),
                List.copyOf(newEvents), List.copyOf(newScales), List.copyOf(newBoundaries));
    }

    @Nullable
    static StageDirectorSpec.Segment nudgeSelectedTimeline(StageDirectorSpec.Segment seg, int deltaTicks) {
        if (seg == null || deltaTicks == 0 || timelineSelectionCount() == 0) return null;
        pruneSelection(seg);
        if (timelineSelectionCount() == 0) return null;
        StageDirectorSpec.Segment cur = seg;
        for (StageDirectorSpec.FlightClip c : List.copyOf(cur.flightClips())) {
            if (SEL_FLIGHT_CLIPS.contains(c.id())) {
                cur = cur.withFlightClip(c.withAtTick(clampTick(c.atTick() + deltaTicks)));
            }
        }
        for (StageDirectorSpec.BackdropEffectClip fx : List.copyOf(cur.backdropEffects())) {
            if (SEL_EFFECTS.contains(fx.id())) {
                cur = cur.withBackdropEffect(fx.withAtTick(clampTick(fx.atTick() + deltaTicks)));
            }
        }
        for (StageDirectorSpec.EventSpec ev : List.copyOf(cur.events())) {
            if (SEL_EVENTS.contains(ev.id())) {
                cur = cur.withEvent(ev.withTransform(ev.pos(), ev.yaw(), ev.pitch(),
                        clampTick(ev.atTick() + deltaTicks)));
            }
        }
        for (StageDirectorSpec.ScaleKeyframe sk : List.copyOf(cur.scaleKeys())) {
            if (SEL_SCALE_KEYS.contains(sk.id())) {
                cur = cur.withScaleKey(sk.withAtTick(clampTick(sk.atTick() + deltaTicks)));
            }
        }
        for (StageDirectorSpec.BoundaryKeyframe bk : List.copyOf(cur.boundaryKeys())) {
            if (SEL_BOUNDARY_KEYS.contains(bk.id())) {
                cur = cur.withBoundaryKey(bk.withAtTick(clampTick(bk.atTick() + deltaTicks)));
            }
        }
        return cur;
    }

    static DeleteResult deleteSelectedTimeline(StageDirectorSpec.Segment seg) {
        if (seg == null) return new DeleteResult(null, 0);
        pruneSelection(seg);
        StageDirectorSpec.Segment cur = seg;
        int removed = 0;
        for (String id : List.copyOf(SEL_FLIGHT_CLIPS)) {
            if (cur.findFlightClip(id) != null) { cur = cur.withoutFlightClip(id); removed++; }
        }
        for (String id : List.copyOf(SEL_EFFECTS)) {
            if (cur.findBackdropEffect(id) != null) { cur = cur.withoutBackdropEffect(id); removed++; }
        }
        for (String id : List.copyOf(SEL_EVENTS)) {
            if (cur.events().stream().anyMatch(e -> e.id().equals(id))) { cur = cur.withoutEvent(id); removed++; }
        }
        for (String id : List.copyOf(SEL_SCALE_KEYS)) {
            if (cur.findScaleKey(id) != null) { cur = cur.withoutScaleKey(id); removed++; }
        }
        for (String id : List.copyOf(SEL_BOUNDARY_KEYS)) {
            if (cur.findBoundaryKey(id) != null) { cur = cur.withoutBoundaryKey(id); removed++; }
        }
        clearTimelineSelection();
        return new DeleteResult(cur, removed);
    }

    @Nullable
    static StageDirectorSpec.EventSpec buildPastedEvent(StageDirectorSpec.Segment seg, int targetTick) {
        if (copiedBundle == null || copiedBundle.events().isEmpty() || seg == null) return null;
        StageDirectorSpec.EventSpec src = copiedBundle.events().get(0);
        String uniqueId = uniqueCopyId(src.id(), cand -> seg.events().stream().anyMatch(e -> e.id().equals(cand)));
        return new StageDirectorSpec.EventSpec(
                uniqueId, clampTick(targetTick), src.repeatCount(), src.repeatIntervalTicks(),
                src.triggerId(), src.pos(), src.yaw(), src.pitch(),
                src.kind(), src.entityType(), src.entityNbt(), src.role(),
                src.cueId(), src.payloadJson(), src.command());
    }

    private static int clampTick(int tick) {
        return Math.max(0, Math.min(StageDirectorSpec.MAX_DURATION_TICKS, tick));
    }

    private static String uniqueCopyId(String originalId, java.util.function.Predicate<String> exists) {
        String base = stripCopySuffix(originalId);
        if (base.length() > 48) base = base.substring(0, 48);
        int n = 1;
        while (true) {
            String candidate = base + "_copy_" + n;
            if (!exists.test(candidate)) return candidate;
            n++;
        }
    }

    private static String stripCopySuffix(String id) {
        int idx = id.lastIndexOf("_copy_");
        if (idx > 0 && id.substring(idx + 6).matches("\\d+")) return id.substring(0, idx);
        return id;
    }

    static void clear() {
        UNDO.clear();
        REDO.clear();
        clearTimelineSelection();
        clearKeyframeSelection();
        copiedBundle = null;
        copiedKeyframes = List.of();
        clipboardKind = ClipboardKind.NONE;
    }
}
