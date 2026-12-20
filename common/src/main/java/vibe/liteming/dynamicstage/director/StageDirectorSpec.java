package vibe.liteming.dynamicstage.director;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.template.StageTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable two-level stage director definition: ordered {@link Segment}s, each owning a
 * local tick timeline, spatial triggers, spawn/cue/command events, optional flight preset/ref,
 * and optional music metadata.
 *
 * <p>Every field uses immutable value types with canonical JSON roundtrip equality so
 * {@code StageTemplateStore}'s strict verify-after-save contract holds unconditionally.</p>
 */
public record StageDirectorSpec(int format, boolean autoStart, List<Segment> segments) {

    public static final int FORMAT_VERSION = 1;
    public static final int MAX_SEGMENTS = 64;
    public static final int MAX_TRIGGERS_PER_SEGMENT = 64;
    public static final int MAX_EVENTS_PER_SEGMENT = 256;
    public static final int MAX_FLIGHT_CLIPS_PER_SEGMENT = 32;
    public static final int MAX_BACKDROP_EFFECTS_PER_SEGMENT = 64;
    public static final int MAX_AUTOMATION_KEYS_PER_SEGMENT = 64;
    public static final int MAX_DURATION_TICKS = 20 * 60 * 30;
    public static final int MAX_REPEAT_COUNT = 256;
    public static final StageDirectorSpec EMPTY = new StageDirectorSpec(FORMAT_VERSION, true, List.of());

    public StageDirectorSpec {
        if (format != FORMAT_VERSION) {
            throw new IllegalArgumentException("Unsupported stage director format: " + format);
        }
        if (segments == null || segments.size() > MAX_SEGMENTS) {
            throw new IllegalArgumentException("Invalid stage director segment count");
        }
        segments = List.copyOf(segments);
        Set<String> ids = new HashSet<>();
        for (Segment segment : segments) {
            if (segment == null || !ids.add(segment.id())) {
                throw new IllegalArgumentException("Duplicate or null stage director segment");
            }
        }
    }

    public boolean isEmpty() {
        return segments.isEmpty();
    }

    @Nullable
    public Segment findSegment(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (Segment segment : segments) {
            if (segment.id().equals(id)) {
                return segment;
            }
        }
        return null;
    }

    public int indexOfSegment(String id) {
        if (id == null || id.isBlank()) {
            return -1;
        }
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    public StageDirectorSpec withSegment(Segment updated) {
        List<Segment> next = new ArrayList<>(segments.size() + 1);
        boolean replaced = false;
        for (Segment existing : segments) {
            if (existing.id().equals(updated.id())) {
                next.add(updated);
                replaced = true;
            } else {
                next.add(existing);
            }
        }
        if (!replaced) {
            next.add(updated);
        }
        return new StageDirectorSpec(format, autoStart, next);
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("format", format);
        root.addProperty("auto_start", autoStart);
        JsonArray segArray = new JsonArray();
        for (Segment segment : segments) {
            segArray.add(segment.toJson());
        }
        root.add("segments", segArray);
        return root;
    }

    public static StageDirectorSpec fromJson(@Nullable JsonObject json) {
        if (json == null) {
            return EMPTY;
        }
        int format = json.has("format") ? json.get("format").getAsInt() : FORMAT_VERSION;
        boolean autoStart = !json.has("auto_start") || json.get("auto_start").getAsBoolean();
        List<Segment> segments = new ArrayList<>();
        if (json.has("segments") && json.get("segments").isJsonArray()) {
            for (JsonElement element : json.getAsJsonArray("segments")) {
                segments.add(Segment.fromJson(element.getAsJsonObject()));
            }
        }
        return new StageDirectorSpec(format, autoStart, segments);
    }

    public enum AdvanceMode {
        TIMER, CLEARED, OBJECTIVE_DEFEATED, ENTER_BOX, SIGNAL
    }

    public enum Easing {
        SMOOTH, LINEAR, STEP;

        public double apply(double u) {
            double c = Math.max(0.0D, Math.min(1.0D, u));
            return switch (this) {
                case SMOOTH -> c * c * (3.0D - 2.0D * c);
                case LINEAR -> c;
                case STEP -> c >= 1.0D ? 1.0D : 0.0D;
            };
        }
    }

    public record Segment(
            String id,
            String name,
            int durationTicks,
            AdvanceMode advance,
            int advanceTimeoutTicks,
            String advanceTriggerId,
            String nextSegmentId,
            @Nullable MusicSpec music,
            List<TriggerSpec> triggers,
            List<EventSpec> events,
            @Nullable Float lodMovementScale,
            List<FlightClip> flightClips,
            List<BackdropEffectClip> backdropEffects,
            List<ScaleKeyframe> scaleKeys,
            List<BoundaryKeyframe> boundaryKeys
    ) {
        public Segment(
                String id,
                String name,
                int durationTicks,
                AdvanceMode advance,
                int advanceTimeoutTicks,
                String advanceTriggerId,
                String nextSegmentId,
                List<FlightClip> flightClips,
                @Nullable MusicSpec music,
                List<TriggerSpec> triggers,
                List<EventSpec> events
        ) {
            this(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, null, flightClips, List.of(), List.of(), List.of());
        }

        public Segment {
            if (!validId(id)) {
                throw new IllegalArgumentException("Invalid segment id: " + id);
            }
            name = name == null ? "" : name.trim();
            if (name.length() > 128) {
                throw new IllegalArgumentException("Segment name too long");
            }
            if (durationTicks < 0 || durationTicks > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid segment duration: " + durationTicks);
            }
            if (advance == null) {
                throw new IllegalArgumentException("Segment advance mode cannot be null");
            }
            if (advanceTimeoutTicks < 0 || advanceTimeoutTicks > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid segment advance timeout: " + advanceTimeoutTicks);
            }
            advanceTriggerId = advanceTriggerId == null ? "" : advanceTriggerId.trim();
            nextSegmentId = nextSegmentId == null ? "" : nextSegmentId.trim();
            if (triggers == null || triggers.size() > MAX_TRIGGERS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment trigger count");
            }
            if (events == null || events.size() > MAX_EVENTS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment event count");
            }
            if (flightClips == null) flightClips = List.of();
            if (flightClips.size() > MAX_FLIGHT_CLIPS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment flight_clips count");
            }
            if (backdropEffects == null) backdropEffects = List.of();
            if (backdropEffects.size() > MAX_BACKDROP_EFFECTS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment backdrop_effects count");
            }
            if (scaleKeys == null) scaleKeys = List.of();
            if (scaleKeys.size() > MAX_AUTOMATION_KEYS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment scale_keys count");
            }
            if (boundaryKeys == null) boundaryKeys = List.of();
            if (boundaryKeys.size() > MAX_AUTOMATION_KEYS_PER_SEGMENT) {
                throw new IllegalArgumentException("Invalid segment boundary_keys count");
            }
            if (lodMovementScale != null) {
                float s = lodMovementScale;
                if (!Float.isFinite(s) || s < StageClientScene.MIN_LOD_MOVEMENT_SCALE
                        || s > StageClientScene.MAX_LOD_MOVEMENT_SCALE) {
                    throw new IllegalArgumentException("Invalid segment lod_movement_scale: " + s);
                }
                lodMovementScale = Math.round(s * 100.0F) / 100.0F;
            }
            triggers = List.copyOf(triggers);
            events = List.copyOf(events);
            List<FlightClip> sortedClips = new ArrayList<>(flightClips);
            sortedClips.sort(java.util.Comparator.comparingInt(FlightClip::atTick));
            flightClips = List.copyOf(sortedClips);
            backdropEffects = List.copyOf(backdropEffects);
            scaleKeys = List.copyOf(scaleKeys);
            boundaryKeys = List.copyOf(boundaryKeys);
            Set<String> triggerIds = new HashSet<>();
            for (TriggerSpec trigger : triggers) {
                if (trigger == null || !triggerIds.add(trigger.id())) {
                    throw new IllegalArgumentException("Duplicate or null trigger in segment " + id);
                }
            }
            Set<String> eventIds = new HashSet<>();
            for (EventSpec event : events) {
                if (event == null || !eventIds.add(event.id())) {
                    throw new IllegalArgumentException("Duplicate or null event in segment " + id);
                }
            }
            Set<String> clipIds = new HashSet<>();
            for (FlightClip clip : flightClips) {
                if (clip == null || !clipIds.add(clip.id())) {
                    throw new IllegalArgumentException("Duplicate or null flight clip in segment " + id);
                }
            }
            Set<String> fxIds = new HashSet<>();
            for (BackdropEffectClip fx : backdropEffects) {
                if (fx == null || !fxIds.add(fx.id())) {
                    throw new IllegalArgumentException("Duplicate or null backdrop effect in segment " + id);
                }
            }
            Set<String> skIds = new HashSet<>();
            for (ScaleKeyframe sk : scaleKeys) {
                if (sk == null || !skIds.add(sk.id())) {
                    throw new IllegalArgumentException("Duplicate or null scale keyframe in segment " + id);
                }
            }
            Set<String> bkIds = new HashSet<>();
            for (BoundaryKeyframe bk : boundaryKeys) {
                if (bk == null || !bkIds.add(bk.id())) {
                    throw new IllegalArgumentException("Duplicate or null boundary keyframe in segment " + id);
                }
            }
        }

        @Nullable
        public FlightClip findFlightClip(@Nullable String clipId) {
            if (clipId == null || clipId.isBlank()) {
                return null;
            }
            for (FlightClip clip : flightClips) {
                if (clip.id().equals(clipId)) {
                    return clip;
                }
            }
            return null;
        }

        @Nullable
        public FlightClip activeFlightClipAt(int segmentTick) {
            FlightClip best = null;
            for (FlightClip clip : flightClips) {
                if (clip.atTick() <= segmentTick) {
                    best = clip;
                }
            }
            return best;
        }

        @Nullable
        public BackdropEffectClip findBackdropEffect(@Nullable String effectId) {
            if (effectId == null || effectId.isBlank()) {
                return null;
            }
            for (BackdropEffectClip fx : backdropEffects) {
                if (fx.id().equals(effectId)) {
                    return fx;
                }
            }
            return null;
        }

        @Nullable
        public ScaleKeyframe findScaleKey(@Nullable String keyId) {
            if (keyId == null || keyId.isBlank()) return null;
            for (ScaleKeyframe sk : scaleKeys) {
                if (sk.id().equals(keyId)) return sk;
            }
            return null;
        }

        @Nullable
        public BoundaryKeyframe findBoundaryKey(@Nullable String keyId) {
            if (keyId == null || keyId.isBlank()) return null;
            for (BoundaryKeyframe bk : boundaryKeys) {
                if (bk.id().equals(keyId)) return bk;
            }
            return null;
        }

        public Segment withEvent(EventSpec event) {
            List<EventSpec> next = new ArrayList<>(events.size() + 1);
            boolean replaced = false;
            for (EventSpec existing : events) {
                if (existing.id().equals(event.id())) {
                    next.add(event);
                    replaced = true;
                } else {
                    next.add(existing);
                }
            }
            if (!replaced) {
                next.add(event);
            }
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, next, lodMovementScale, flightClips, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public Segment withoutEvent(String eventId) {
            List<EventSpec> next = events.stream().filter(e -> !e.id().equals(eventId)).toList();
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, next, lodMovementScale, flightClips, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public Segment withFlightClip(FlightClip clip) {
            List<FlightClip> next = new ArrayList<>(flightClips.size() + 1);
            boolean replaced = false;
            for (FlightClip existing : flightClips) {
                if (existing.id().equals(clip.id())) {
                    next.add(clip);
                    replaced = true;
                } else {
                    next.add(existing);
                }
            }
            if (!replaced) {
                next.add(clip);
            }
            return withFlightClips(next);
        }

        public Segment withoutFlightClip(String clipId) {
            List<FlightClip> next = flightClips.stream().filter(c -> !c.id().equals(clipId)).toList();
            return withFlightClips(next);
        }

        public Segment withFlightClips(List<FlightClip> updatedClips) {
            List<FlightClip> next = updatedClips == null ? List.of() : updatedClips;
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, next, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public Segment withBackdropEffect(BackdropEffectClip fx) {
            List<BackdropEffectClip> next = new ArrayList<>(backdropEffects.size() + 1);
            boolean replaced = false;
            for (BackdropEffectClip existing : backdropEffects) {
                if (existing.id().equals(fx.id())) {
                    next.add(fx);
                    replaced = true;
                } else {
                    next.add(existing);
                }
            }
            if (!replaced) {
                next.add(fx);
            }
            next.sort(java.util.Comparator.comparingInt(BackdropEffectClip::atTick));
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, next,
                    scaleKeys, boundaryKeys);
        }

        public Segment withoutBackdropEffect(String effectId) {
            List<BackdropEffectClip> next = backdropEffects.stream().filter(f -> !f.id().equals(effectId)).toList();
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, next,
                    scaleKeys, boundaryKeys);
        }

        public Segment withScaleKey(ScaleKeyframe sk) {
            List<ScaleKeyframe> next = new ArrayList<>(scaleKeys.size() + 1);
            boolean replaced = false;
            for (ScaleKeyframe existing : scaleKeys) {
                if (existing.id().equals(sk.id())) {
                    next.add(sk);
                    replaced = true;
                } else {
                    next.add(existing);
                }
            }
            if (!replaced) next.add(sk);
            next.sort(java.util.Comparator.comparingInt(ScaleKeyframe::atTick));
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, backdropEffects,
                    next, boundaryKeys);
        }

        public Segment withoutScaleKey(String keyId) {
            List<ScaleKeyframe> next = scaleKeys.stream().filter(k -> !k.id().equals(keyId)).toList();
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, backdropEffects,
                    next, boundaryKeys);
        }

        public Segment withBoundaryKey(BoundaryKeyframe bk) {
            List<BoundaryKeyframe> next = new ArrayList<>(boundaryKeys.size() + 1);
            boolean replaced = false;
            for (BoundaryKeyframe existing : boundaryKeys) {
                if (existing.id().equals(bk.id())) {
                    next.add(bk);
                    replaced = true;
                } else {
                    next.add(existing);
                }
            }
            if (!replaced) next.add(bk);
            next.sort(java.util.Comparator.comparingInt(BoundaryKeyframe::atTick));
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, backdropEffects,
                    scaleKeys, next);
        }

        public Segment withoutBoundaryKey(String keyId) {
            List<BoundaryKeyframe> next = boundaryKeys.stream().filter(k -> !k.id().equals(keyId)).toList();
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, lodMovementScale, flightClips, backdropEffects,
                    scaleKeys, next);
        }

        public Segment withLodMovementScale(@Nullable Float updatedScale) {
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, music, triggers, events, updatedScale, flightClips, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public Segment withMusic(@Nullable MusicSpec updatedMusic) {
            return new Segment(id, name, durationTicks, advance, advanceTimeoutTicks, advanceTriggerId,
                    nextSegmentId, updatedMusic, triggers, events, lodMovementScale, flightClips, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public Segment withMeta(String newName, int newDuration, AdvanceMode newAdvance, int newTimeout,
                                String newNext, @Nullable Float newScale) {
            return new Segment(id, newName, newDuration, newAdvance, newTimeout, advanceTriggerId,
                    newNext, music, triggers, events, newScale, flightClips, backdropEffects,
                    scaleKeys, boundaryKeys);
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("id", id);
            if (!name.isEmpty()) json.addProperty("name", name);
            json.addProperty("duration_ticks", durationTicks);
            json.addProperty("advance", advance.name().toLowerCase(Locale.ROOT));
            if (advanceTimeoutTicks > 0) json.addProperty("advance_timeout_ticks", advanceTimeoutTicks);
            if (!advanceTriggerId.isEmpty()) json.addProperty("advance_trigger", advanceTriggerId);
            if (!nextSegmentId.isEmpty()) json.addProperty("next", nextSegmentId);
            if (lodMovementScale != null) json.addProperty("lod_movement_scale", lodMovementScale);
            if (!flightClips.isEmpty()) {
                JsonArray array = new JsonArray();
                flightClips.forEach(c -> array.add(c.toJson()));
                json.add("flight_clips", array);
            }
            if (!backdropEffects.isEmpty()) {
                JsonArray array = new JsonArray();
                backdropEffects.forEach(fx -> array.add(fx.toJson()));
                json.add("backdrop_effects", array);
            }
            if (!scaleKeys.isEmpty()) {
                JsonArray array = new JsonArray();
                scaleKeys.forEach(sk -> array.add(sk.toJson()));
                json.add("scale_keys", array);
            }
            if (!boundaryKeys.isEmpty()) {
                JsonArray array = new JsonArray();
                boundaryKeys.forEach(bk -> array.add(bk.toJson()));
                json.add("boundary_keys", array);
            }
            if (music != null) json.add("music", music.toJson());
            if (!triggers.isEmpty()) {
                JsonArray array = new JsonArray();
                triggers.forEach(t -> array.add(t.toJson()));
                json.add("triggers", array);
            }
            if (!events.isEmpty()) {
                JsonArray array = new JsonArray();
                events.forEach(e -> array.add(e.toJson()));
                json.add("events", array);
            }
            return json;
        }

        public static Segment fromJson(JsonObject json) {
            String id = requiredString(json, "id");
            String name = optString(json, "name", "");
            int duration = optInt(json, "duration_ticks", 600);
            AdvanceMode advance = AdvanceMode.valueOf(optString(json, "advance", "timer").toUpperCase(Locale.ROOT));
            int timeout = optInt(json, "advance_timeout_ticks", 0);
            String advanceTrigger = optString(json, "advance_trigger", "");
            String next = optString(json, "next", "");
            Float moveScale = json.has("lod_movement_scale") && !json.get("lod_movement_scale").isJsonNull()
                    ? json.get("lod_movement_scale").getAsFloat() : null;
            List<FlightClip> clips = new ArrayList<>();
            if (json.has("flight_clips") && json.get("flight_clips").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("flight_clips")) {
                    clips.add(FlightClip.fromJson(element.getAsJsonObject()));
                }
            }
            List<BackdropEffectClip> effects = new ArrayList<>();
            if (json.has("backdrop_effects") && json.get("backdrop_effects").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("backdrop_effects")) {
                    effects.add(BackdropEffectClip.fromJson(element.getAsJsonObject()));
                }
            }
            List<ScaleKeyframe> sKeys = new ArrayList<>();
            if (json.has("scale_keys") && json.get("scale_keys").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("scale_keys")) {
                    sKeys.add(ScaleKeyframe.fromJson(element.getAsJsonObject()));
                }
            }
            List<BoundaryKeyframe> bKeys = new ArrayList<>();
            if (json.has("boundary_keys") && json.get("boundary_keys").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("boundary_keys")) {
                    bKeys.add(BoundaryKeyframe.fromJson(element.getAsJsonObject()));
                }
            }
            MusicSpec music = json.has("music") && json.get("music").isJsonObject()
                    ? MusicSpec.fromJson(json.getAsJsonObject("music")) : null;
            List<TriggerSpec> triggers = new ArrayList<>();
            if (json.has("triggers") && json.get("triggers").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("triggers")) {
                    triggers.add(TriggerSpec.fromJson(element.getAsJsonObject()));
                }
            }
            List<EventSpec> events = new ArrayList<>();
            if (json.has("events") && json.get("events").isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray("events")) {
                    events.add(EventSpec.fromJson(element.getAsJsonObject()));
                }
            }
            return new Segment(id, name, duration, advance, timeout, advanceTrigger, next,
                    music, triggers, events, moveScale, clips, effects, sKeys, bKeys);
        }
    }

    /** Keyframed LOD movement scale automation node on the {@code scale} track. */
    public record ScaleKeyframe(String id, int atTick, float scale, Easing easing) {
        public ScaleKeyframe {
            if (!validId(id)) throw new IllegalArgumentException("Invalid scale keyframe id: " + id);
            if (atTick < 0 || atTick > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid scale keyframe at_tick: " + atTick);
            }
            if (!Float.isFinite(scale) || scale < StageClientScene.MIN_LOD_MOVEMENT_SCALE
                    || scale > StageClientScene.MAX_LOD_MOVEMENT_SCALE) {
                throw new IllegalArgumentException("Invalid scale keyframe value: " + scale);
            }
            scale = Math.round(scale * 100.0F) / 100.0F;
            if (easing == null) easing = Easing.SMOOTH;
        }

        public ScaleKeyframe withAtTick(int updatedTick) {
            return new ScaleKeyframe(id, Math.max(0, Math.min(MAX_DURATION_TICKS, updatedTick)), scale, easing);
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("at_tick", atTick);
            obj.addProperty("scale", scale);
            if (easing != Easing.SMOOTH) {
                obj.addProperty("easing", easing.name().toLowerCase(Locale.ROOT));
            }
            return obj;
        }

        public static ScaleKeyframe fromJson(JsonObject obj) {
            String id = requiredString(obj, "id");
            int atTick = optInt(obj, "at_tick", 0);
            float scale = obj.has("scale") ? obj.get("scale").getAsFloat() : 1.0F;
            Easing easing = Easing.valueOf(optString(obj, "easing", "smooth").toUpperCase(Locale.ROOT));
            return new ScaleKeyframe(id, atTick, scale, easing);
        }

        public static float sampleAt(List<ScaleKeyframe> keys, int tick, float fallback) {
            if (keys == null || keys.isEmpty()) return fallback;
            if (tick <= keys.get(0).atTick()) return keys.get(0).scale();
            int last = keys.size() - 1;
            if (tick >= keys.get(last).atTick()) return keys.get(last).scale();
            for (int i = 0; i < last; i++) {
                ScaleKeyframe a = keys.get(i);
                ScaleKeyframe b = keys.get(i + 1);
                if (tick >= a.atTick() && tick <= b.atTick()) {
                    int span = b.atTick() - a.atTick();
                    if (span <= 0) return b.scale();
                    double u = a.easing().apply((tick - a.atTick()) / (double) span);
                    return (float) (a.scale() + (b.scale() - a.scale()) * u);
                }
            }
            return keys.get(last).scale();
        }
    }

    /** Keyframed stage arena boundary size automation node on the {@code boundary} track. */
    public record BoundaryKeyframe(String id, int atTick, int width, int depth, int height, Easing easing) {
        public BoundaryKeyframe {
            if (!validId(id)) throw new IllegalArgumentException("Invalid boundary keyframe id: " + id);
            if (atTick < 0 || atTick > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid boundary keyframe at_tick: " + atTick);
            }
            if (width < vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HORIZONTAL_SIZE
                    || width > vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HORIZONTAL_SIZE) {
                throw new IllegalArgumentException("Invalid boundary keyframe width: " + width);
            }
            if (depth < vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HORIZONTAL_SIZE
                    || depth > vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HORIZONTAL_SIZE) {
                throw new IllegalArgumentException("Invalid boundary keyframe depth: " + depth);
            }
            if (height < vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HEIGHT
                    || height > vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HEIGHT) {
                throw new IllegalArgumentException("Invalid boundary keyframe height: " + height);
            }
            if (easing == null) easing = Easing.SMOOTH;
        }

        public BoundaryKeyframe withAtTick(int updatedTick) {
            return new BoundaryKeyframe(id, Math.max(0, Math.min(MAX_DURATION_TICKS, updatedTick)),
                    width, depth, height, easing);
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("at_tick", atTick);
            obj.addProperty("width", width);
            obj.addProperty("depth", depth);
            obj.addProperty("height", height);
            if (easing != Easing.SMOOTH) {
                obj.addProperty("easing", easing.name().toLowerCase(Locale.ROOT));
            }
            return obj;
        }

        public static BoundaryKeyframe fromJson(JsonObject obj) {
            String id = requiredString(obj, "id");
            int atTick = optInt(obj, "at_tick", 0);
            int w = optInt(obj, "width", vibe.liteming.dynamicstage.stage.StageBoundary.DEFAULT_WIDTH);
            int d = optInt(obj, "depth", vibe.liteming.dynamicstage.stage.StageBoundary.DEFAULT_DEPTH);
            int h = optInt(obj, "height", vibe.liteming.dynamicstage.stage.StageBoundary.DEFAULT_HEIGHT);
            Easing easing = Easing.valueOf(optString(obj, "easing", "smooth").toUpperCase(Locale.ROOT));
            return new BoundaryKeyframe(id, atTick, w, d, h, easing);
        }

        public static vibe.liteming.dynamicstage.stage.StageBoundary sampleAt(
                List<BoundaryKeyframe> keys, int tick, vibe.liteming.dynamicstage.stage.StageBoundary base) {
            if (keys == null || keys.isEmpty()) return base;
            int color = base.color();
            if (tick <= keys.get(0).atTick()) {
                BoundaryKeyframe k = keys.get(0);
                return new vibe.liteming.dynamicstage.stage.StageBoundary(k.width(), k.depth(), k.height(), color);
            }
            int last = keys.size() - 1;
            if (tick >= keys.get(last).atTick()) {
                BoundaryKeyframe k = keys.get(last);
                return new vibe.liteming.dynamicstage.stage.StageBoundary(k.width(), k.depth(), k.height(), color);
            }
            for (int i = 0; i < last; i++) {
                BoundaryKeyframe a = keys.get(i);
                BoundaryKeyframe b = keys.get(i + 1);
                if (tick >= a.atTick() && tick <= b.atTick()) {
                    int span = b.atTick() - a.atTick();
                    if (span <= 0) {
                        return new vibe.liteming.dynamicstage.stage.StageBoundary(b.width(), b.depth(), b.height(), color);
                    }
                    double u = a.easing().apply((tick - a.atTick()) / (double) span);
                    int w = (int) Math.round(a.width() + (b.width() - a.width()) * u);
                    int d = (int) Math.round(a.depth() + (b.depth() - a.depth()) * u);
                    int h = (int) Math.round(a.height() + (b.height() - a.height()) * u);
                    return new vibe.liteming.dynamicstage.stage.StageBoundary(w, d, h, color);
                }
            }
            BoundaryKeyframe k = keys.get(last);
            return new vibe.liteming.dynamicstage.stage.StageBoundary(k.width(), k.depth(), k.height(), color);
        }
    }

    /** A timed LOD / CMDCam flight clip placed at an explicit {@code atTick} on Track 1. */
    public record FlightClip(String id, int atTick, FlightRef flight) {
        public FlightClip {
            if (!validId(id)) {
                throw new IllegalArgumentException("Invalid flight clip id: " + id);
            }
            if (atTick < 0 || atTick > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid flight clip at_tick: " + atTick);
            }
            if (flight == null) {
                throw new IllegalArgumentException("FlightClip flight cannot be null");
            }
        }

        public FlightClip withAtTick(int updatedTick) {
            return new FlightClip(id, Math.max(0, Math.min(MAX_DURATION_TICKS, updatedTick)), flight);
        }

        public FlightClip withFlight(FlightRef updatedFlight) {
            return new FlightClip(id, atTick, updatedFlight);
        }

        public int durationTicksOrDefault(int fallbackTicks) {
            if (flight.kind() == FlightRef.Kind.PRESET && flight.preset() != null && flight.preset().loop() == 0) {
                return Math.max(20, (int) Math.round(flight.preset().durationSec() * 20.0D));
            }
            if (flight.kind() == FlightRef.Kind.KEYFRAMES && flight.keyframes() != null && flight.keyframes().loop() == 0) {
                return Math.max(20, (int) Math.round(flight.keyframes().durationSec() * 20.0D));
            }
            return Math.max(20, fallbackTicks);
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("at_tick", atTick);
            obj.add("flight", flight.toJson());
            return obj;
        }

        public static FlightClip fromJson(JsonObject obj) {
            String id = requiredString(obj, "id");
            int atTick = optInt(obj, "at_tick", 0);
            FlightRef ref = FlightRef.fromJson(obj.get("flight"));
            return new FlightClip(id, atTick, ref);
        }
    }

    /** A standalone timed backdrop post-process layer (background blur, fade out, fade in). */
    public record BackdropEffectClip(
            String id,
            int atTick,
            int durationTicks,
            EffectKind kind,
            float blurRadius,
            StageClientScene.Transition transition,
            int transitionTicks
    ) {
        public enum EffectKind { BLUR, FADE_OUT, FADE_IN }

        public BackdropEffectClip {
            if (!validId(id)) {
                throw new IllegalArgumentException("Invalid backdrop effect id: " + id);
            }
            if (atTick < 0 || atTick > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid backdrop effect at_tick: " + atTick);
            }
            if (durationTicks < 1 || durationTicks > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid backdrop effect duration_ticks: " + durationTicks);
            }
            if (kind == null || transition == null) {
                throw new IllegalArgumentException("Backdrop effect kind and transition cannot be null");
            }
            if (!Float.isFinite(blurRadius) || blurRadius < 0.0F || blurRadius > StageClientScene.MAX_BLUR_RADIUS) {
                throw new IllegalArgumentException("Invalid backdrop effect blur_radius: " + blurRadius);
            }
            blurRadius = Math.round(blurRadius * 100.0F) / 100.0F;
            if (transitionTicks < 0 || transitionTicks > StageClientScene.MAX_TRANSITION_TICKS) {
                throw new IllegalArgumentException("Invalid backdrop effect transition_ticks: " + transitionTicks);
            }
            if (transition == StageClientScene.Transition.INSTANT) {
                transitionTicks = 0;
            }
        }

        public int endTick() {
            return atTick + durationTicks;
        }

        public BackdropEffectClip withAtTick(int updatedTick) {
            return new BackdropEffectClip(id, Math.max(0, Math.min(MAX_DURATION_TICKS, updatedTick)),
                    durationTicks, kind, blurRadius, transition, transitionTicks);
        }

        public BackdropEffectClip withDurationTicks(int updatedDuration) {
            return new BackdropEffectClip(id, atTick,
                    Math.max(4, Math.min(MAX_DURATION_TICKS, updatedDuration)),
                    kind, blurRadius, transition, transitionTicks);
        }

        public BackdropEffectClip withTrimmedStart(int newAtTick) {
            int end = endTick();
            int clampedStart = Math.max(0, Math.min(end - 4, newAtTick));
            return new BackdropEffectClip(id, clampedStart, Math.max(4, end - clampedStart),
                    kind, blurRadius, transition, transitionTicks);
        }

        /** Smooth additive blur contribution at {@code segmentTick} for {@link EffectKind#BLUR}. */
        public float sampleBlurAt(int segmentTick) {
            if (kind != EffectKind.BLUR || segmentTick < atTick || segmentTick >= endTick() || blurRadius <= 0.0F) {
                return 0.0F;
            }
            if (transition == StageClientScene.Transition.INSTANT || transitionTicks <= 0) {
                return blurRadius;
            }
            int ramp = Math.min(transitionTicks, Math.max(1, durationTicks / 2));
            int local = segmentTick - atTick;
            int rem = endTick() - segmentTick;
            float env = 1.0F;
            if (local < ramp) {
                float u = local / (float) ramp;
                env = u * u * (3.0F - 2.0F * u);
            } else if (rem < ramp) {
                float u = rem / (float) ramp;
                env = u * u * (3.0F - 2.0F * u);
            }
            return blurRadius * env;
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("at_tick", atTick);
            obj.addProperty("duration_ticks", durationTicks);
            obj.addProperty("kind", kind.name().toLowerCase(Locale.ROOT));
            if (kind == EffectKind.BLUR) {
                obj.addProperty("blur_radius", blurRadius);
            }
            if (transition != StageClientScene.Transition.INSTANT) {
                obj.addProperty("transition", transition.name().toLowerCase(Locale.ROOT));
                obj.addProperty("transition_ticks", transitionTicks);
            }
            return obj;
        }

        public static BackdropEffectClip fromJson(JsonObject obj) {
            String id = requiredString(obj, "id");
            int atTick = optInt(obj, "at_tick", 0);
            int duration = optInt(obj, "duration_ticks", 60);
            EffectKind kind = EffectKind.valueOf(optString(obj, "kind", "blur").toUpperCase(Locale.ROOT));
            float blur = obj.has("blur_radius") ? obj.get("blur_radius").getAsFloat() : 10.0F;
            StageClientScene.Transition trans = StageClientScene.Transition.valueOf(
                    optString(obj, "transition", "fade").toUpperCase(Locale.ROOT));
            int transTicks = trans == StageClientScene.Transition.INSTANT ? 0 : optInt(obj, "transition_ticks", 16);
            return new BackdropEffectClip(id, atTick, duration, kind, blur, trans, transTicks);
        }
    }

    public record FlightRef(
            Kind kind,
            String flightName,
            @Nullable StageFlightPresets.PresetSpec preset,
            @Nullable StageFlightKeyframes.PathSpec keyframes,
            StageClientScene.Transition transition,
            int transitionTicks
    ) {
        public enum Kind { LIBRARY, PRESET, KEYFRAMES, CLEAR }

        public FlightRef(Kind kind, String flightName, @Nullable StageFlightPresets.PresetSpec preset,
                         StageClientScene.Transition transition, int transitionTicks) {
            this(kind, flightName, preset, null, transition, transitionTicks);
        }

        public FlightRef {
            if (kind == null || transition == null) {
                throw new IllegalArgumentException("FlightRef kind and transition cannot be null");
            }
            flightName = flightName == null ? "" : flightName.trim();
            if (transitionTicks < 0 || transitionTicks > StageClientScene.MAX_TRANSITION_TICKS) {
                throw new IllegalArgumentException("Invalid flight transition ticks: " + transitionTicks);
            }
            if (transition == StageClientScene.Transition.INSTANT && transitionTicks != 0) {
                transitionTicks = 0;
            }
            switch (kind) {
                case LIBRARY -> {
                    if (!StageTemplate.validFlightName(flightName)) {
                        throw new IllegalArgumentException("Invalid library flight name: " + flightName);
                    }
                    preset = null;
                    keyframes = null;
                }
                case PRESET -> {
                    if (preset == null) {
                        throw new IllegalArgumentException("Preset flight requires preset spec");
                    }
                    flightName = "";
                    keyframes = null;
                }
                case KEYFRAMES -> {
                    if (keyframes == null) {
                        throw new IllegalArgumentException("Keyframes flight requires CMDCam path spec");
                    }
                    flightName = "";
                    preset = null;
                }
                case CLEAR -> {
                    flightName = "";
                    preset = null;
                    keyframes = null;
                }
            }
        }

        public static FlightRef library(String name, StageClientScene.Transition transition, int ticks) {
            return new FlightRef(Kind.LIBRARY, name, null, null, transition, ticks);
        }

        public static FlightRef preset(StageFlightPresets.PresetSpec spec,
                                       StageClientScene.Transition transition, int ticks) {
            return new FlightRef(Kind.PRESET, "", spec, null, transition, ticks);
        }

        public static FlightRef keyframes(StageFlightKeyframes.PathSpec spec,
                                          StageClientScene.Transition transition, int ticks) {
            return new FlightRef(Kind.KEYFRAMES, "", null, spec, transition, ticks);
        }

        public static FlightRef clear(StageClientScene.Transition transition, int ticks) {
            return new FlightRef(Kind.CLEAR, "", null, null, transition, ticks);
        }

        public JsonElement toJson() {
            JsonObject json = new JsonObject();
            switch (kind) {
                case LIBRARY -> json.addProperty("library", flightName);
                case PRESET -> {
                    JsonObject presetJson = preset.toJson();
                    presetJson.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
                }
                case KEYFRAMES -> json.add("keyframes", keyframes.toJson());
                case CLEAR -> json.addProperty("clear", true);
            }
            if (transition != StageClientScene.Transition.INSTANT) {
                json.addProperty("transition", transition.name().toLowerCase(Locale.ROOT));
                json.addProperty("transition_ticks", transitionTicks);
            }
            return json;
        }

        public static FlightRef fromJson(JsonElement element) {
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                String value = element.getAsString().trim();
                if ("none".equalsIgnoreCase(value) || "clear".equalsIgnoreCase(value)) {
                    return clear(StageClientScene.Transition.INSTANT, 0);
                }
                return library(value, StageClientScene.Transition.INSTANT, 0);
            }
            JsonObject json = element.getAsJsonObject();
            StageClientScene.Transition transition = StageClientScene.Transition.valueOf(
                    optString(json, "transition", "instant").toUpperCase(Locale.ROOT));
            int ticks = transition == StageClientScene.Transition.INSTANT ? 0
                    : optInt(json, "transition_ticks", 20);
            if (json.has("clear") && json.get("clear").getAsBoolean()) {
                return clear(transition, ticks);
            }
            if (json.has("library")) {
                return library(json.get("library").getAsString(), transition, ticks);
            }
            if (json.has("keyframes") && json.get("keyframes").isJsonObject()) {
                return keyframes(StageFlightKeyframes.PathSpec.fromJson(json.getAsJsonObject("keyframes")), transition, ticks);
            }
            if (json.has("preset")) {
                return preset(StageFlightPresets.PresetSpec.fromJson(json), transition, ticks);
            }
            throw new IllegalArgumentException("Segment flight must specify 'preset', 'keyframes', 'library', or 'clear'");
        }
    }

    /** Pure data metadata emitted through StageDirectorEvents for external audio controllers (e.g. MBM). */
    public record MusicSpec(
            String cue,
            String ambientQuery,
            String combatQuery,
            int rank,
            int ttlMs,
            int fadeMs,
            boolean switchOnChange
    ) {
        public MusicSpec {
            cue = cue == null ? "" : cue.trim();
            ambientQuery = ambientQuery == null ? "" : ambientQuery.trim();
            combatQuery = combatQuery == null ? "" : combatQuery.trim();
            if (cue.length() > 160 || ambientQuery.length() > 512 || combatQuery.length() > 512) {
                throw new IllegalArgumentException("Music spec string exceeds limit");
            }
            if (rank < 0 || rank > 10_000) {
                throw new IllegalArgumentException("Music rank out of range [0, 10000]");
            }
            if (ttlMs < 1_000 || ttlMs > 120_000) {
                throw new IllegalArgumentException("Music ttl_ms out of range [1000, 120000]");
            }
            if (fadeMs < 0 || fadeMs > 10_000) {
                throw new IllegalArgumentException("Music fade_ms out of range [0, 10000]");
            }
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            if (!cue.isEmpty()) json.addProperty("cue", cue);
            if (!ambientQuery.isEmpty()) json.addProperty("ambient_query", ambientQuery);
            if (!combatQuery.isEmpty()) json.addProperty("combat_query", combatQuery);
            json.addProperty("rank", rank);
            json.addProperty("ttl_ms", ttlMs);
            json.addProperty("fade_ms", fadeMs);
            json.addProperty("switch_on_change", switchOnChange);
            return json;
        }

        public static MusicSpec fromJson(JsonObject json) {
            return new MusicSpec(
                    optString(json, "cue", ""),
                    optString(json, "ambient_query", ""),
                    optString(json, "combat_query", ""),
                    optInt(json, "rank", 50),
                    optInt(json, "ttl_ms", 15_000),
                    optInt(json, "fade_ms", 800),
                    !json.has("switch_on_change") || json.get("switch_on_change").getAsBoolean()
            );
        }
    }

    public record TriggerSpec(
            String id,
            Kind kind,
            Vec3 min,
            Vec3 max,
            String axis,
            double value,
            String comparator
    ) {
        public enum Kind { BOX, PLANE }

        public TriggerSpec {
            if (!validId(id)) {
                throw new IllegalArgumentException("Invalid trigger id: " + id);
            }
            if (kind == null) {
                throw new IllegalArgumentException("Trigger kind cannot be null");
            }
            min = normalizeVec(min == null ? Vec3.ZERO : min);
            max = normalizeVec(max == null ? Vec3.ZERO : max);
            if (kind == Kind.BOX) {
                Vec3 lo = new Vec3(Math.min(min.x, max.x), Math.min(min.y, max.y), Math.min(min.z, max.z));
                Vec3 hi = new Vec3(Math.max(min.x, max.x), Math.max(min.y, max.y), Math.max(min.z, max.z));
                min = lo;
                max = hi;
                axis = "";
                value = 0.0D;
                comparator = "";
            } else {
                min = Vec3.ZERO;
                max = Vec3.ZERO;
                axis = axis == null ? "z" : axis.trim().toLowerCase(Locale.ROOT);
                if (!axis.equals("x") && !axis.equals("y") && !axis.equals("z")) {
                    throw new IllegalArgumentException("Plane trigger axis must be x, y, or z");
                }
                if (!Double.isFinite(value)) {
                    throw new IllegalArgumentException("Plane trigger value must be finite");
                }
                value = cleanZero(value);
                comparator = comparator == null || comparator.isBlank() ? ">=" : comparator.trim();
                if (!comparator.equals(">=") && !comparator.equals("<=")) {
                    throw new IllegalArgumentException("Plane comparator must be >= or <=");
                }
            }
        }

        public boolean matchesLocal(Vec3 localPos) {
            if (kind == Kind.BOX) {
                return localPos.x >= min.x && localPos.x <= max.x
                        && localPos.y >= min.y && localPos.y <= max.y
                        && localPos.z >= min.z && localPos.z <= max.z;
            }
            double coord = switch (axis) {
                case "x" -> localPos.x;
                case "y" -> localPos.y;
                default -> localPos.z;
            };
            return ">=".equals(comparator) ? coord >= value : coord <= value;
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("id", id);
            json.addProperty("type", kind.name().toLowerCase(Locale.ROOT));
            if (kind == Kind.BOX) {
                json.add("min", vec3Json(min));
                json.add("max", vec3Json(max));
            } else {
                json.addProperty("axis", axis);
                json.addProperty("value", value);
                json.addProperty("comparator", comparator);
            }
            return json;
        }

        public static TriggerSpec fromJson(JsonObject json) {
            String id = requiredString(json, "id");
            Kind kind = Kind.valueOf(optString(json, "type", "box").toUpperCase(Locale.ROOT));
            if (kind == Kind.BOX) {
                return new TriggerSpec(id, kind,
                        vec3FromJson(json.get("min"), Vec3.ZERO),
                        vec3FromJson(json.get("max"), new Vec3(4, 4, 4)),
                        "", 0.0D, "");
            }
            return new TriggerSpec(id, kind, Vec3.ZERO, Vec3.ZERO,
                    optString(json, "axis", "z"),
                    json.has("value") ? json.get("value").getAsDouble() : 0.0D,
                    optString(json, "comparator", ">="));
        }
    }

    public record EventSpec(
            String id,
            int atTick,
            int repeatCount,
            int repeatIntervalTicks,
            String triggerId,
            Vec3 pos,
            float yaw,
            float pitch,
            Kind kind,
            String entityType,
            String entityNbt,
            Role role,
            String cueId,
            String payloadJson,
            String command
    ) {
        public enum Kind { SPAWN_ENTITY, CUE, COMMAND }
        public enum Role { MOB, BOSS, OBJECTIVE }

        public EventSpec {
            if (!validId(id)) {
                throw new IllegalArgumentException("Invalid event id: " + id);
            }
            if (atTick < 0 || atTick > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid event at_tick: " + atTick);
            }
            if (repeatCount < 1 || repeatCount > MAX_REPEAT_COUNT) {
                throw new IllegalArgumentException("Invalid repeat_count: " + repeatCount);
            }
            if (repeatIntervalTicks < 0 || repeatIntervalTicks > MAX_DURATION_TICKS) {
                throw new IllegalArgumentException("Invalid repeat_interval_ticks: " + repeatIntervalTicks);
            }
            if (repeatCount > 1 && repeatIntervalTicks == 0) {
                throw new IllegalArgumentException("repeat_count > 1 requires positive repeat_interval_ticks");
            }
            triggerId = triggerId == null ? "" : triggerId.trim();
            pos = normalizeVec(pos == null ? Vec3.ZERO : pos);
            if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                throw new IllegalArgumentException("Event yaw/pitch must be finite");
            }
            yaw = yaw == 0.0F ? 0.0F : yaw;
            pitch = pitch == 0.0F ? 0.0F : pitch;
            if (kind == null || role == null) {
                throw new IllegalArgumentException("Event kind and role cannot be null");
            }
            entityType = entityType == null ? "" : entityType.trim();
            entityNbt = entityNbt == null ? "" : entityNbt.trim();
            cueId = cueId == null ? "" : cueId.trim();
            payloadJson = canonicalPayload(payloadJson);
            command = command == null ? "" : command.trim();
            if (entityType.length() > 160 || entityNbt.length() > 16_384 || cueId.length() > 160
                    || payloadJson.length() > 16_384 || command.length() > 1024) {
                throw new IllegalArgumentException("Event field exceeds maximum length");
            }
            switch (kind) {
                case SPAWN_ENTITY -> {
                    if (entityType.isEmpty()) {
                        throw new IllegalArgumentException("spawn_entity event requires entity_type");
                    }
                }
                case CUE -> {
                    if (cueId.isEmpty()) {
                        throw new IllegalArgumentException("cue event requires cue_id");
                    }
                }
                case COMMAND -> {
                    if (command.isEmpty()) {
                        throw new IllegalArgumentException("command event requires command");
                    }
                }
            }
        }

        public int endTick() {
            return atTick + Math.max(0, repeatCount - 1) * repeatIntervalTicks;
        }

        public EventSpec withTransform(Vec3 newPos, float newYaw, float newPitch, int newAtTick) {
            return new EventSpec(id, Math.max(0, Math.min(MAX_DURATION_TICKS, newAtTick)),
                    repeatCount, repeatIntervalTicks, triggerId, newPos, newYaw, newPitch,
                    kind, entityType, entityNbt, role, cueId, payloadJson, command);
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("id", id);
            json.addProperty("at_tick", atTick);
            if (repeatCount > 1) {
                json.addProperty("repeat_count", repeatCount);
                json.addProperty("repeat_interval_ticks", repeatIntervalTicks);
            }
            if (!triggerId.isEmpty()) json.addProperty("trigger_id", triggerId);
            json.add("pos", vec3Json(pos));
            if (yaw != 0.0F) json.addProperty("yaw", yaw);
            if (pitch != 0.0F) json.addProperty("pitch", pitch);
            json.addProperty("kind", kind.name().toLowerCase(Locale.ROOT));
            if (!entityType.isEmpty()) json.addProperty("entity_type", entityType);
            if (!entityNbt.isEmpty()) json.addProperty("entity_nbt", entityNbt);
            if (kind == Kind.SPAWN_ENTITY || kind == Kind.CUE) {
                json.addProperty("role", role.name().toLowerCase(Locale.ROOT));
            }
            if (!cueId.isEmpty()) json.addProperty("cue_id", cueId);
            if (!payloadJson.equals("{}")) json.add("payload", JsonParser.parseString(payloadJson));
            if (!command.isEmpty()) json.addProperty("command", command);
            return json;
        }

        public static EventSpec fromJson(JsonObject json) {
            String id = requiredString(json, "id");
            int atTick = optInt(json, "at_tick", 0);
            int repeatCount = optInt(json, "repeat_count", 1);
            int repeatInterval = optInt(json, "repeat_interval_ticks", 0);
            String triggerId = optString(json, "trigger_id", "");
            Vec3 pos = vec3FromJson(json.get("pos"), Vec3.ZERO);
            float yaw = json.has("yaw") ? json.get("yaw").getAsFloat() : 0.0F;
            float pitch = json.has("pitch") ? json.get("pitch").getAsFloat() : 0.0F;
            Kind kind = Kind.valueOf(optString(json, "kind", "spawn_entity").toUpperCase(Locale.ROOT));
            String entityType = optString(json, "entity_type", "");
            String entityNbt = optString(json, "entity_nbt", "");
            Role role = Role.valueOf(optString(json, "role", "mob").toUpperCase(Locale.ROOT));
            String cueId = optString(json, "cue_id", "");
            String payload = json.has("payload") && !json.get("payload").isJsonNull()
                    ? json.get("payload").toString() : "{}";
            String command = optString(json, "command", "");
            return new EventSpec(id, atTick, repeatCount, repeatInterval, triggerId, pos, yaw, pitch,
                    kind, entityType, entityNbt, role, cueId, payload, command);
        }
    }

    public static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_.-]{1,64}");
    }

    private static String canonicalPayload(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "{}";
        }
        JsonElement parsed = JsonParser.parseString(raw);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("Event payload must be a JSON object");
        }
        return parsed.getAsJsonObject().toString();
    }

    private static Vec3 normalizeVec(Vec3 vec) {
        if (!Double.isFinite(vec.x) || !Double.isFinite(vec.y) || !Double.isFinite(vec.z)) {
            throw new IllegalArgumentException("Vector coordinates must be finite");
        }
        return new Vec3(cleanZero(vec.x), cleanZero(vec.y), cleanZero(vec.z));
    }

    private static double cleanZero(double value) {
        return value == 0.0D ? 0.0D : value;
    }

    private static JsonArray vec3Json(Vec3 vec) {
        JsonArray array = new JsonArray();
        array.add(vec.x);
        array.add(vec.y);
        array.add(vec.z);
        return array;
    }

    private static Vec3 vec3FromJson(@Nullable JsonElement element, Vec3 fallback) {
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() != 3) {
            throw new IllegalArgumentException("3D vector must contain exactly 3 numbers");
        }
        return new Vec3(array.get(0).getAsDouble(), array.get(1).getAsDouble(), array.get(2).getAsDouble());
    }

    private static String requiredString(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).getAsString().isBlank()) {
            throw new IllegalArgumentException("Missing required director field: " + key);
        }
        return json.get(key).getAsString().trim();
    }

    private static String optString(JsonObject json, String key, String fallback) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : fallback;
    }

    private static int optInt(JsonObject json, String key, int fallback) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsInt() : fallback;
    }
}
