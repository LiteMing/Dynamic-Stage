package vibe.liteming.dynamicstage.flight;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Editable CMDCam keyframe path specification stored inside Stage Director segments and compiled
 * directly into canonical {@link StageFlightCodec.Scene} JSON.
 *
 * <p>All keyframe coordinates ({@code x, y, z}) are offsets relative to the stage's {@code lod_anchor},
 * and {@code yaw, pitch, roll} are additive LOD backdrop camera angles. Optional normalized
 * {@code time} ({@code t ∈ [0.0, 1.0]}) controls each keyframe's duration ratio along the path.
 * Compiled scenes declare {@code "anchor_relative": true} so keyframe #1's offset and tilt are
 * preserved verbatim rather than subtracted out as a world-space origin.</p>
 */
public final class StageFlightKeyframes {

    public static final int MAX_KEYFRAMES = 64;
    public static final double MIN_TIME_GAP = 0.01D;
    public static final Set<String> INTERPOLATIONS = Set.of(
            "hermite", "cubic", "linear", "cosine", "circular", "invcircular");

    private StageFlightKeyframes() {
    }

    public record Keyframe(
            double x,
            double y,
            double z,
            double yaw,
            double pitch,
            double roll,
            double fov,
            @Nullable Double time
    ) {
        public Keyframe(double x, double y, double z, double yaw, double pitch, double roll, double fov) {
            this(x, y, z, yaw, pitch, roll, fov, null);
        }

        public Keyframe {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Double.isFinite(yaw) || !Double.isFinite(pitch)
                    || !Double.isFinite(roll) || !Double.isFinite(fov)) {
                throw new IllegalArgumentException("CMDCam keyframe contains non-finite value");
            }
            if (time != null) {
                double t = time;
                if (!Double.isFinite(t) || t < 0.0D || t > 1.0D) {
                    throw new IllegalArgumentException("CMDCam keyframe normalized time must be in [0, 1]: " + t);
                }
                time = round4(t);
            }
            x = round3(x);
            y = round3(y);
            z = round3(z);
            yaw = round2(yaw);
            pitch = round2(pitch);
            roll = round2(roll);
            fov = round2(Math.max(15.0D, Math.min(140.0D, fov)));
        }

        public Keyframe withPosition(double nx, double ny, double nz) {
            return new Keyframe(nx, ny, nz, yaw, pitch, roll, fov, time);
        }

        public Keyframe withTime(@Nullable Double newTime) {
            return new Keyframe(x, y, z, yaw, pitch, roll, fov, newTime);
        }

        public Keyframe relativeTo(Keyframe origin) {
            return new Keyframe(
                    x - origin.x, y - origin.y, z - origin.z,
                    yaw - origin.yaw, pitch - origin.pitch, roll - origin.roll,
                    fov, time);
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("x", round3(x));
            obj.addProperty("y", round3(y));
            obj.addProperty("z", round3(z));
            obj.addProperty("yaw", round2(yaw));
            obj.addProperty("pitch", round2(pitch));
            obj.addProperty("roll", round2(roll));
            obj.addProperty("fov", round2(fov));
            if (time != null) {
                obj.addProperty("t", round4(time));
            }
            return obj;
        }

        public JsonObject toCmdCamPoint() {
            JsonObject pt = new JsonObject();
            pt.addProperty("x", round3(x));
            pt.addProperty("y", round3(y));
            pt.addProperty("z", round3(z));
            pt.addProperty("rotationYaw", round2(yaw));
            pt.addProperty("rotationPitch", round2(pitch));
            pt.addProperty("roll", round2(roll));
            pt.addProperty("zoom", round2(fov));
            if (time != null) {
                pt.addProperty("t", round4(time));
            }
            return pt;
        }

        public static Keyframe fromJson(JsonObject obj) {
            double x = optDouble(obj, "x", 0.0D);
            double y = optDouble(obj, "y", 0.0D);
            double z = optDouble(obj, "z", 0.0D);
            double yaw = obj.has("yaw") ? optDouble(obj, "yaw", 0.0D) : optDouble(obj, "rotationYaw", 0.0D);
            double pitch = obj.has("pitch") ? optDouble(obj, "pitch", 0.0D) : optDouble(obj, "rotationPitch", 0.0D);
            double roll = optDouble(obj, "roll", 0.0D);
            double fov = obj.has("fov") ? optDouble(obj, "fov", 70.0D) : optDouble(obj, "zoom", 70.0D);
            Double t = obj.has("t") && obj.get("t").isJsonPrimitive() ? obj.get("t").getAsDouble() : null;
            return new Keyframe(x, y, z, yaw, pitch, roll, fov, t);
        }
    }

    public record PathSpec(
            double durationSec,
            int loop,
            String interpolation,
            boolean distanceTiming,
            List<Keyframe> points
    ) {
        public PathSpec {
            if (!Double.isFinite(durationSec) || durationSec < 0.2D || durationSec > 600.0D) {
                throw new IllegalArgumentException("Invalid CMDCam keyframe duration_sec: " + durationSec);
            }
            if (loop < -1 || loop > StageFlightCodec.MAX_LOOPS) {
                throw new IllegalArgumentException("Invalid CMDCam keyframe loop: " + loop);
            }
            interpolation = interpolation == null ? "hermite" : interpolation.trim().toLowerCase(Locale.ROOT);
            if (!INTERPOLATIONS.contains(interpolation)) {
                throw new IllegalArgumentException("Unsupported CMDCam interpolation: " + interpolation);
            }
            if (points == null || points.size() < 2 || points.size() > MAX_KEYFRAMES) {
                throw new IllegalArgumentException("CMDCam keyframe path requires 2-" + MAX_KEYFRAMES + " points");
            }
            for (Keyframe kf : points) {
                if (kf == null) {
                    throw new IllegalArgumentException("CMDCam keyframe cannot be null");
                }
            }
            points = List.copyOf(points);
        }

        public static PathSpec defaults() {
            return new PathSpec(18.0D, 0, "hermite", false, List.of(
                    new Keyframe(0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 70.0D),
                    new Keyframe(0.0D, 4.0D, 36.0D, 0.0D, -6.0D, 10.0D, 68.0D),
                    new Keyframe(12.0D, 8.0D, 72.0D, 0.0D, -4.0D, -8.0D, 70.0D)
            ));
        }

        public static PathSpec starterFrom(Keyframe start, double dx, double dy, double dz,
                                           double durationSec, int loop, String interpolation,
                                           boolean distanceTiming) {
            Keyframe first = start.withTime(null);
            Keyframe second = new Keyframe(
                    start.x() + dx, start.y() + dy, start.z() + dz,
                    start.yaw(), start.pitch(), start.roll(), start.fov(), null);
            return new PathSpec(durationSec, loop, interpolation, distanceTiming, List.of(first, second));
        }

        public boolean hasCustomTiming() {
            for (Keyframe kf : points) {
                if (kf.time() != null) {
                    return true;
                }
            }
            return false;
        }

        /** Returns strictly increasing normalized times in [0.0, 1.0] for every keyframe. */
        public double[] resolvedTimes() {
            int n = points.size();
            double[] times = new double[n];
            if (n <= 1) {
                return times;
            }
            if (!hasCustomTiming()) {
                for (int i = 0; i < n; i++) {
                    times[i] = i / (double) (n - 1);
                }
                return times;
            }
            Double firstExplicit = points.get(0).time();
            times[0] = firstExplicit != null ? Math.max(0.0D, Math.min(1.0D - 1.0E-4D * (n - 1), firstExplicit)) : 0.0D;
            for (int i = 1; i < n - 1; i++) {
                Double explicit = points.get(i).time();
                double fallback = i / (double) (n - 1);
                double raw = explicit != null ? explicit : fallback;
                times[i] = Math.max(times[i - 1] + 1.0E-4D, Math.min(1.0D - 1.0E-4D * (n - 1 - i), raw));
            }
            Double lastExplicit = points.get(n - 1).time();
            double rawLast = lastExplicit != null ? lastExplicit : 1.0D;
            times[n - 1] = Math.max(times[n - 2] + 1.0E-4D, Math.min(1.0D, rawLast));
            for (int i = n - 2; i >= 0; i--) {
                if (times[i] >= times[i + 1]) {
                    times[i] = Math.max(0.0D, times[i + 1] - 1.0E-4D);
                }
            }
            return times;
        }

        public PathSpec withPoints(List<Keyframe> updated) {
            return new PathSpec(durationSec, loop, interpolation, distanceTiming, updated);
        }

        public PathSpec withSettings(double newDurationSec, int newLoop, String newInter, boolean newDTiming) {
            return new PathSpec(newDurationSec, newLoop, newInter, newDTiming, points);
        }

        /**
         * Changes total path duration orthogonally WITHOUT shifting existing keyframes' absolute
         * seconds on the timeline (rescaling each keyframe's normalized {@code t = oldSec / newDur}).
         * Only keyframes beyond a shortened end are clamped to {@code 1.0}.
         */
        public PathSpec withDurationPreservingKeyframeTimes(double newDurationSec) {
            double clampedDur = Math.max(0.2D, Math.min(600.0D, round2(newDurationSec)));
            if (Math.abs(clampedDur - durationSec) < 1.0E-6D) {
                return this;
            }
            int n = points.size();
            double[] oldNorm = resolvedTimes();
            double[] nextNorm = new double[n];
            for (int i = 0; i < n; i++) {
                double absSec = oldNorm[i] * durationSec;
                nextNorm[i] = round4(Math.max(0.0D, Math.min(1.0D, absSec / clampedDur)));
            }
            // Keep timestamps strictly monotonic only if multiple keyframes were clamped against a shortened end.
            for (int i = 1; i < n; i++) {
                if (nextNorm[i] <= nextNorm[i - 1] + 1.0E-4D) {
                    nextNorm[i] = Math.min(1.0D, round4(nextNorm[i - 1] + 0.001D));
                }
            }
            for (int i = n - 2; i >= 0; i--) {
                if (nextNorm[i] >= nextNorm[i + 1] - 1.0E-4D) {
                    nextNorm[i] = Math.max(0.0D, round4(nextNorm[i + 1] - 0.001D));
                }
            }
            List<Keyframe> updated = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                updated.add(points.get(i).withTime(nextNorm[i]));
            }
            return new PathSpec(clampedDur, loop, interpolation, false, updated);
        }

        /**
         * Trims the left edge (start) of a flight clip by {@code deltaStartSec} (positive = trim
         * inward / shorten from the left; negative = extend leftward) while keeping the right end
         * fixed and preserving every existing keyframe's absolute segment timestamp orthogonally.
         */
        public PathSpec withLeftTrimPreservingKeyframeTimes(double deltaStartSec) {
            double newDur = Math.max(1.0D, Math.min(600.0D, round2(durationSec - deltaStartSec)));
            double actualDelta = durationSec - newDur;
            if (Math.abs(actualDelta) < 1.0E-6D) {
                return this;
            }
            int n = points.size();
            double[] oldNorm = resolvedTimes();
            double[] nextNorm = new double[n];
            for (int i = 0; i < n; i++) {
                double newLocalSec = (oldNorm[i] * durationSec) - actualDelta;
                nextNorm[i] = round4(Math.max(0.0D, Math.min(1.0D, newLocalSec / newDur)));
            }
            for (int i = 1; i < n; i++) {
                if (nextNorm[i] <= nextNorm[i - 1] + 1.0E-4D) {
                    nextNorm[i] = Math.min(1.0D, round4(nextNorm[i - 1] + 0.001D));
                }
            }
            for (int i = n - 2; i >= 0; i--) {
                if (nextNorm[i] >= nextNorm[i + 1] - 1.0E-4D) {
                    nextNorm[i] = Math.max(0.0D, round4(nextNorm[i + 1] - 0.001D));
                }
            }
            List<Keyframe> updated = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                updated.add(points.get(i).withTime(nextNorm[i]));
            }
            return new PathSpec(newDur, loop, interpolation, false, updated);
        }

        public record ReorderResult(PathSpec path, int newIndex) {
        }

        public record BatchInsertResult(PathSpec path, List<Integer> insertedIndices) {
        }

        public record TimedKeyframe(Keyframe keyframe, double offsetSec) {
        }

        /**
         * Inserts a single keyframe at an explicit absolute time {@code targetSec} (relative to the
         * start of this flight clip) WITHOUT shifting any existing keyframe's absolute timeline tick.
         * If {@code targetSec > durationSec}, {@code durationSec} expands automatically while all
         * existing keyframes keep their exact original seconds.
         */
        public BatchInsertResult withInsertedAtSec(double targetSec, Keyframe kf) {
            return withPastedAtSec(targetSec, List.of(new TimedKeyframe(kf, 0.0D)));
        }

        /**
         * Pastes one or more keyframes anchored at {@code baseSec} while preserving their exact
         * relative second offsets AND keeping every pre-existing keyframe frozen at its exact
         * original absolute second (never polluting existing node positions).
         */
        public BatchInsertResult withPastedAtSec(double baseSec, List<TimedKeyframe> items) {
            if (items == null || items.isEmpty()) {
                return new BatchInsertResult(this, List.of());
            }
            int remaining = MAX_KEYFRAMES - points.size();
            if (remaining <= 0) {
                throw new IllegalArgumentException("CMDCam keyframe path cannot exceed " + MAX_KEYFRAMES + " points");
            }
            List<TimedKeyframe> toAdd = items.size() <= remaining ? items : items.subList(0, remaining);

            double[] oldNorm = resolvedTimes();
            double clampedBase = Math.max(0.0D, baseSec);
            double newDurationSec = durationSec;
            for (TimedKeyframe tk : toAdd) {
                double sec = clampedBase + Math.max(0.0D, tk.offsetSec());
                if (sec > newDurationSec) {
                    newDurationSec = Math.min(600.0D, round2(sec));
                }
            }
            if (newDurationSec < 0.2D) {
                newDurationSec = 0.2D;
            }

            record Entry(boolean isNew, int order, Keyframe kf, double sec) {}
            List<Entry> entries = new ArrayList<>(points.size() + toAdd.size());
            for (int i = 0; i < points.size(); i++) {
                entries.add(new Entry(false, i, points.get(i), oldNorm[i] * durationSec));
            }
            for (int j = 0; j < toAdd.size(); j++) {
                TimedKeyframe tk = toAdd.get(j);
                double sec = Math.max(0.0D, Math.min(newDurationSec, clampedBase + Math.max(0.0D, tk.offsetSec())));
                entries.add(new Entry(true, j, tk.keyframe(), sec));
            }
            entries.sort((a, b) -> {
                int cmp = Double.compare(a.sec, b.sec);
                if (cmp != 0) return cmp;
                if (a.isNew != b.isNew) return a.isNew ? 1 : -1;
                return Integer.compare(a.order, b.order);
            });

            int total = entries.size();
            double[] norm = new double[total];
            for (int i = 0; i < total; i++) {
                norm[i] = round4(Math.max(0.0D, Math.min(1.0D, entries.get(i).sec / newDurationSec)));
            }
            // Only nudge a newly pasted entry if it collides on the exact same normalized timestamp,
            // preserving existing nodes' timestamps untouched whenever possible.
            for (int i = 1; i < total; i++) {
                if (norm[i] <= norm[i - 1] + 1.0E-4D) {
                    norm[i] = Math.min(1.0D, round4(norm[i - 1] + 0.001D));
                }
            }
            for (int i = total - 2; i >= 0; i--) {
                if (norm[i] >= norm[i + 1] - 1.0E-4D) {
                    norm[i] = Math.max(0.0D, round4(norm[i + 1] - 0.001D));
                }
            }

            List<Keyframe> merged = new ArrayList<>(total);
            List<Integer> insertedIndices = new ArrayList<>(toAdd.size());
            for (int i = 0; i < total; i++) {
                Entry e = entries.get(i);
                merged.add(e.kf.withTime(norm[i]));
                if (e.isNew) {
                    insertedIndices.add(i);
                }
            }
            return new BatchInsertResult(
                    new PathSpec(newDurationSec, loop, interpolation, false, merged),
                    List.copyOf(insertedIndices));
        }

        /** Updates any keyframe's normalized time ratio (clamped safely between neighbors without reordering). */
        public PathSpec withKeyframeTime(int index, double newNormalizedTime) {
            int n = points.size();
            if (n < 2 || index < 0 || index >= n) {
                return this;
            }
            double[] times = resolvedTimes();
            double minT = index == 0 ? 0.0D
                    : Math.min(times[index - 1] + MIN_TIME_GAP,
                    index == n - 1 ? 1.0D : (times[index - 1] + times[index + 1]) * 0.5D);
            double maxT = index == n - 1 ? 1.0D
                    : Math.max(times[index + 1] - MIN_TIME_GAP, minT);
            times[index] = round4(Math.max(minT, Math.min(maxT, newNormalizedTime)));
            List<Keyframe> updated = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                updated.add(points.get(i).withTime(times[i]));
            }
            // Explicit per-keyframe timing overrides distance-based timing.
            return new PathSpec(durationSec, loop, interpolation, false, updated);
        }

        /**
         * Moves a single keyframe to an exact absolute second {@code targetSec} (relative to the
         * flight clip start), auto-reordering if it crosses neighbors and auto-extending
         * {@code durationSec} if {@code targetSec > durationSec} without shifting any other keyframe.
         */
        public ReorderResult withKeyframeAtSecReordered(int index, double targetSec) {
            int n = points.size();
            if (n < 2 || index < 0 || index >= n) {
                return new ReorderResult(this, Math.max(0, Math.min(n - 1, index)));
            }
            double clampedSec = Math.max(0.0D, Math.min(600.0D, targetSec));
            if (clampedSec <= durationSec + 1.0E-6D) {
                return withKeyframeTimeReordered(index, clampedSec / durationSec);
            }
            double[] oldNorm = resolvedTimes();
            double newDur = Math.max(0.2D, Math.min(600.0D, round2(clampedSec)));
            record Slot(int origIdx, Keyframe kf, double t) {}
            List<Slot> slots = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                double t = (i == index) ? 1.0D : round4((oldNorm[i] * durationSec) / newDur);
                slots.add(new Slot(i, points.get(i), Math.max(0.0D, Math.min(1.0D, t))));
            }
            slots.sort((a, b) -> {
                int cmp = Double.compare(a.t, b.t);
                if (cmp != 0) return cmp;
                if (a.origIdx == index) return 1;
                if (b.origIdx == index) return -1;
                return Integer.compare(a.origIdx, b.origIdx);
            });
            List<Keyframe> reordered = new ArrayList<>(n);
            int newIndex = n - 1;
            for (int i = 0; i < n; i++) {
                Slot s = slots.get(i);
                if (s.origIdx == index) {
                    newIndex = i;
                }
                reordered.add(s.kf.withTime(s.t));
            }
            return new ReorderResult(new PathSpec(newDur, loop, interpolation, false, reordered), newIndex);
        }

        /**
         * Updates any keyframe's normalized time freely across {@code [0.0, 1.0]} and automatically
         * reorders the keyframe sequence when dragged past neighboring keyframes.
         */
        public ReorderResult withKeyframeTimeReordered(int index, double newNormalizedTime) {
            int n = points.size();
            if (n < 2 || index < 0 || index >= n) {
                return new ReorderResult(this, Math.max(0, Math.min(n - 1, index)));
            }
            double[] times = resolvedTimes();
            double oldT = times[index];
            double targetT = round4(Math.max(0.0D, Math.min(1.0D, newNormalizedTime)));
            boolean movedRight = targetT >= oldT;

            record Slot(int origIdx, Keyframe kf, double t) {}
            List<Slot> slots = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                double t = (i == index) ? targetT : times[i];
                slots.add(new Slot(i, points.get(i), t));
            }
            slots.sort((a, b) -> {
                int cmp = Double.compare(a.t, b.t);
                if (cmp != 0) return cmp;
                if (a.origIdx == index) return movedRight ? 1 : -1;
                if (b.origIdx == index) return movedRight ? -1 : 1;
                return Integer.compare(a.origIdx, b.origIdx);
            });

            // Keep timestamps strictly monotonic after reordering.
            double[] monotonic = new double[n];
            for (int i = 0; i < n; i++) {
                monotonic[i] = slots.get(i).t;
            }
            for (int i = 1; i < n; i++) {
                if (monotonic[i] <= monotonic[i - 1] + 1.0E-4D) {
                    monotonic[i] = Math.min(1.0D, round4(monotonic[i - 1] + 0.005D));
                }
            }
            for (int i = n - 2; i >= 0; i--) {
                if (monotonic[i] >= monotonic[i + 1] - 1.0E-4D) {
                    monotonic[i] = Math.max(0.0D, round4(monotonic[i + 1] - 0.005D));
                }
            }

            List<Keyframe> reordered = new ArrayList<>(n);
            int newIndex = index;
            for (int i = 0; i < n; i++) {
                Slot s = slots.get(i);
                if (s.origIdx == index) {
                    newIndex = i;
                }
                reordered.add(s.kf.withTime(monotonic[i]));
            }
            return new ReorderResult(new PathSpec(durationSec, loop, interpolation, false, reordered), newIndex);
        }

        /** Inserts multiple keyframes sequentially after {@code index}. */
        public PathSpec withInsertedAllAfter(int index, List<Keyframe> kfs) {
            if (kfs == null || kfs.isEmpty()) {
                return this;
            }
            PathSpec current = this;
            int cursor = Math.max(0, Math.min(points.size() - 1, index));
            for (Keyframe kf : kfs) {
                if (current.points().size() >= MAX_KEYFRAMES) {
                    break;
                }
                current = current.withInsertedAfter(cursor, kf);
                cursor++;
            }
            return current;
        }

        /** Removes a set of keyframe indices while guaranteeing at least 2 keyframes remain. */
        public PathSpec withRemovedIndices(java.util.Collection<Integer> indices) {
            if (indices == null || indices.isEmpty() || points.size() <= 2) {
                return this;
            }
            java.util.Set<Integer> toRemove = new java.util.HashSet<>(indices);
            List<Keyframe> kept = new ArrayList<>(points.size());
            for (int i = 0; i < points.size(); i++) {
                if (!toRemove.contains(i)) {
                    kept.add(points.get(i));
                }
            }
            if (kept.size() < 2) {
                throw new IllegalArgumentException("CMDCam keyframe path requires at least 2 points");
            }
            return withPoints(kept);
        }

        /** Clears custom per-keyframe times so all keyframes return to equal spacing. */
        public PathSpec withEqualTiming() {
            List<Keyframe> updated = new ArrayList<>(points.size());
            for (Keyframe kf : points) {
                updated.add(kf.withTime(null));
            }
            return withPoints(updated);
        }

        public PathSpec withInsertedAfter(int index, Keyframe kf) {
            if (points.size() >= MAX_KEYFRAMES) {
                throw new IllegalArgumentException("CMDCam keyframe path cannot exceed " + MAX_KEYFRAMES + " points");
            }
            int clamped = Math.max(0, Math.min(points.size() - 1, index));
            if (!hasCustomTiming()) {
                List<Keyframe> updated = new ArrayList<>(points.size() + 1);
                updated.addAll(points);
                updated.add(clamped + 1, kf.withTime(null));
                return withPoints(updated);
            }
            double[] times = resolvedTimes();
            List<Keyframe> updated = new ArrayList<>(points.size() + 1);
            if (clamped < points.size() - 1) {
                double midT = round4((times[clamped] + times[clamped + 1]) * 0.5D);
                for (int i = 0; i < points.size(); i++) {
                    updated.add(points.get(i).withTime(times[i]));
                    if (i == clamped) {
                        updated.add(kf.withTime(midT));
                    }
                }
            } else {
                // Appending after the final keyframe: compress prior timestamps slightly so the new end sits at 1.0.
                double scale = (points.size() - 1.0D) / (double) points.size();
                for (int i = 0; i < points.size(); i++) {
                    updated.add(points.get(i).withTime(round4(times[i] * scale)));
                }
                updated.add(kf.withTime(1.0D));
            }
            return withPoints(updated);
        }

        public PathSpec withReplaced(int index, Keyframe kf) {
            int clamped = Math.max(0, Math.min(points.size() - 1, index));
            List<Keyframe> updated = new ArrayList<>(points);
            Double existingTime = points.get(clamped).time();
            updated.set(clamped, kf.time() == null && existingTime != null ? kf.withTime(existingTime) : kf);
            return withPoints(updated);
        }

        public PathSpec withMoved(int index, int delta) {
            int clamped = Math.max(0, Math.min(points.size() - 1, index));
            int target = clamped + delta;
            if (target < 0 || target >= points.size()) {
                return this;
            }
            List<Keyframe> updated = new ArrayList<>(points);
            Keyframe a = updated.get(clamped);
            Keyframe b = updated.get(target);
            // Swap poses while keeping monotonic timestamp slots intact.
            updated.set(clamped, b.withTime(a.time()));
            updated.set(target, a.withTime(b.time()));
            return withPoints(updated);
        }

        public PathSpec withRemoved(int index) {
            if (points.size() <= 2) {
                throw new IllegalArgumentException("CMDCam keyframe path requires at least 2 points");
            }
            int clamped = Math.max(0, Math.min(points.size() - 1, index));
            List<Keyframe> updated = new ArrayList<>(points);
            updated.remove(clamped);
            return withPoints(updated);
        }

        /** Timeline tick corresponding to a given keyframe index along a single pass. */
        public int tickForKeyframe(int index) {
            int n = points.size();
            if (n <= 1) {
                return 0;
            }
            int clamped = Math.max(0, Math.min(n - 1, index));
            return (int) Math.round((durationSec * 20.0D) * resolvedTimes()[clamped]);
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("duration_sec", round2(durationSec));
            obj.addProperty("loop", loop);
            obj.addProperty("inter", interpolation);
            obj.addProperty("d_timing", distanceTiming);
            JsonArray arr = new JsonArray();
            for (Keyframe kf : points) {
                arr.add(kf.toJson());
            }
            obj.add("points", arr);
            return obj;
        }

        public static PathSpec fromJson(JsonObject obj) {
            double dur = optDouble(obj, "duration_sec", 18.0D);
            int loop = obj.has("loop") ? obj.get("loop").getAsInt() : 0;
            String inter = obj.has("inter") ? obj.get("inter").getAsString() : "hermite";
            boolean dTiming = obj.has("d_timing") && obj.get("d_timing").getAsBoolean();
            JsonArray arr = obj.has("points") && obj.get("points").isJsonArray()
                    ? obj.getAsJsonArray("points") : new JsonArray();
            List<Keyframe> list = new ArrayList<>(arr.size());
            for (JsonElement el : arr) {
                if (el.isJsonObject()) {
                    list.add(Keyframe.fromJson(el.getAsJsonObject()));
                }
            }
            return new PathSpec(dur, loop, inter, dTiming, list);
        }
    }

    /** Compiles an editable keyframe path directly into canonical anchor-relative CMDCam JSON. */
    public static StageFlightCodec.Scene compile(PathSpec spec) throws IOException {
        JsonObject scene = new JsonObject();
        long durationMs = Math.max(StageFlightCodec.MIN_DURATION_MILLIS,
                Math.min(StageFlightCodec.MAX_DURATION_MILLIS, Math.round(spec.durationSec() * 1000.0D)));
        scene.addProperty("duration", durationMs);
        scene.addProperty("loop", spec.loop());
        scene.addProperty("mode", "default");
        scene.addProperty("inter", spec.interpolation());
        scene.addProperty("smooth_start", false);
        scene.addProperty("pitch_mode", 0);
        // Disable distance timing automatically if custom keyframe times are set or all points coincide.
        boolean useDistanceTiming = spec.distanceTiming() && !spec.hasCustomTiming()
                && totalPathLength(spec.points()) > 1.0E-4D;
        scene.addProperty("d_timing", useDistanceTiming);
        scene.addProperty("anchor_relative", true);

        JsonArray pts = new JsonArray();
        for (Keyframe kf : spec.points()) {
            pts.add(kf.toCmdCamPoint());
        }
        scene.add("points", pts);
        return StageFlightCodec.readSingle(scene.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Converts any built-in PresetSpec into editable CMDCam keyframes (downsampled if needed). */
    public static PathSpec fromPreset(StageFlightPresets.PresetSpec presetSpec) throws IOException {
        StageFlightCodec.Scene compiled = StageFlightPresets.compile(presetSpec);
        return fromCanonicalJson(compiled.json());
    }

    /** Imports a canonical CMDCam single-scene JSON into anchor-relative editable keyframes. */
    public static PathSpec fromCanonicalJson(byte[] canonicalJson) throws IOException {
        JsonObject scene = JsonParser.parseString(new String(canonicalJson, StandardCharsets.UTF_8))
                .getAsJsonObject();
        double durSec = Math.max(0.2D, Math.min(600.0D, scene.get("duration").getAsLong() / 1000.0D));
        int loop = scene.has("loop") ? scene.get("loop").getAsInt() : 0;
        String inter = scene.has("inter") ? scene.get("inter").getAsString() : "hermite";
        boolean dTiming = scene.has("d_timing") && scene.get("d_timing").getAsBoolean();
        boolean anchorRelative = scene.has("anchor_relative") && scene.get("anchor_relative").getAsBoolean();
        JsonArray pts = scene.getAsJsonArray("points");
        List<Keyframe> raw = new ArrayList<>(pts.size());
        for (JsonElement el : pts) {
            raw.add(Keyframe.fromJson(el.getAsJsonObject()));
        }
        if (!anchorRelative && !raw.isEmpty()) {
            Keyframe origin = raw.get(0);
            List<Keyframe> normalized = new ArrayList<>(raw.size());
            for (Keyframe kf : raw) {
                normalized.add(kf.relativeTo(origin));
            }
            raw = normalized;
        }
        List<Keyframe> kept = raw.size() <= 16 ? raw : downsample(raw, 12);
        return new PathSpec(durSec, loop, inter, dTiming, kept);
    }

    private static List<Keyframe> downsample(List<Keyframe> raw, int targetCount) {
        int n = Math.max(2, Math.min(MAX_KEYFRAMES, targetCount));
        List<Keyframe> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int idx = (int) Math.round(i * (raw.size() - 1.0D) / (n - 1.0D));
            out.add(raw.get(Math.max(0, Math.min(raw.size() - 1, idx))));
        }
        return out;
    }

    private static double totalPathLength(List<Keyframe> points) {
        double sum = 0.0D;
        for (int i = 1; i < points.size(); i++) {
            Keyframe a = points.get(i - 1);
            Keyframe b = points.get(i);
            double dx = b.x() - a.x();
            double dy = b.y() - a.y();
            double dz = b.z() - a.z();
            sum += Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        return sum;
    }

    private static double optDouble(JsonObject obj, String key, double fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsDouble() : fallback;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0D) / 100.0D;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0D) / 1000.0D;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0D) / 10000.0D;
    }
}
