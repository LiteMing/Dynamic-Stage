package vibe.liteming.dynamicstage.director;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Event-driven, bounded stage director telemetry & anomaly detector.
 *
 * <p>Stored independently of {@code StageDirectorManager.ACTIVE} so runs remain inspectable
 * after completion or stage exit (retains the latest 4 runs).</p>
 */
public final class StageDirectorTelemetry {

    public static final int MAX_RETAINED_RUNS = 4;
    public static final int MAX_EVENTS_PER_RUN = 512;
    public static final int MAX_ANOMALIES_PER_RUN = 128;
    public static final int MAX_EXTERNAL_KIND_LEN = 64;
    public static final int MAX_EXTERNAL_DETAIL_LEN = 4096;
    private static final double OOB_MARGIN = 4.0D;
    private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final DateTimeFormatter RUN_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)
            .withZone(ZoneId.systemDefault());

    private static final LinkedHashMap<UUID, RunTelemetry> RUNS = new LinkedHashMap<>();
    @Nullable private static UUID lastRunId;

    private StageDirectorTelemetry() {
    }

    public static synchronized RunTelemetry beginRun(UUID instanceId, String stageId, long gameTime) {
        RunTelemetry run = new RunTelemetry(instanceId, stageId, gameTime);
        RUNS.remove(instanceId);
        RUNS.put(instanceId, run);
        lastRunId = instanceId;
        while (RUNS.size() > MAX_RETAINED_RUNS) {
            UUID oldest = RUNS.keySet().iterator().next();
            RUNS.remove(oldest);
        }
        JsonObject detail = new JsonObject();
        detail.addProperty("stage_id", stageId);
        run.recordEvent("STAGE_START", "", 0, gameTime, detail);
        return run;
    }

    @Nullable
    public static synchronized RunTelemetry get(@Nullable UUID instanceId) {
        if (instanceId != null) {
            return RUNS.get(instanceId);
        }
        return lastRunId == null ? null : RUNS.get(lastRunId);
    }

    public static synchronized void clearAll() {
        RUNS.clear();
        lastRunId = null;
    }

    public static synchronized void recordSegmentEnter(UUID instanceId, String segmentId, int segmentIndex,
                                                       String previousSegmentId, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        run.currentSegmentId = segmentId;
        run.currentSegmentStartGameTime = gameTime;
        run.segmentStats.computeIfAbsent(segmentId, id -> new SegmentSummary(id, segmentIndex));
        JsonObject d = new JsonObject();
        d.addProperty("segment_index", segmentIndex);
        d.addProperty("previous", previousSegmentId);
        run.recordEvent("SEGMENT_ENTER", segmentId, 0, gameTime, d);
    }

    public static synchronized void recordSegmentAdvance(UUID instanceId, String segmentId, int segmentTick,
                                                         String cause, String nextSegmentId, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        SegmentSummary summary = run.segmentStats.get(segmentId);
        if (summary != null) {
            summary.lastTick = segmentTick;
            summary.advanceCause = cause;
            summary.nextSegmentId = nextSegmentId;
        }
        JsonObject d = new JsonObject();
        d.addProperty("cause", cause);
        d.addProperty("next", nextSegmentId);
        run.recordEvent("SEGMENT_ADVANCE", segmentId, segmentTick, gameTime, d);

        if (("CLEARED".equals(cause) || "OBJECTIVE_DEFEATED".equals(cause)) && segmentTick < 5) {
            JsonObject anom = new JsonObject();
            anom.addProperty("cause", cause);
            anom.addProperty("segment_tick", segmentTick);
            run.recordAnomaly("EMPTY_WAVE", segmentId, segmentTick, gameTime,
                    "Segment '" + segmentId + "' advanced via " + cause + " at tick " + segmentTick, anom);
        }
    }

    public static synchronized void recordStageComplete(UUID instanceId, String lastSegmentId, int segmentTick,
                                                        long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        run.completed = true;
        run.endGameTime = gameTime;
        run.recordEvent("STAGE_COMPLETE", lastSegmentId, segmentTick, gameTime, new JsonObject());
    }

    public static synchronized void recordEventFired(UUID instanceId, String segmentId, int segmentTick,
                                                     String eventId, String kind, String label, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        SegmentSummary summary = run.segmentStats.get(segmentId);
        if (summary != null) summary.eventsFired++;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("kind", kind);
        d.addProperty("label", label);
        run.recordEvent("EVENT_FIRED", segmentId, segmentTick, gameTime, d);
    }

    public static synchronized void recordEntitySpawned(UUID instanceId, String segmentId, int segmentTick,
                                                        String eventId, String entityType, String role,
                                                        UUID entityUuid, Vec3 worldPos, AABB arenaBounds,
                                                        long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        SegmentSummary summary = run.segmentStats.get(segmentId);
        if (summary != null) summary.entitiesSpawned++;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("entity_type", entityType);
        d.addProperty("role", role);
        d.addProperty("uuid", entityUuid.toString());
        d.add("pos", vecJson(worldPos));
        boolean oob = isOutOfBounds(arenaBounds, worldPos, OOB_MARGIN);
        d.addProperty("out_of_bounds", oob);
        run.recordEvent("ENTITY_SPAWNED", segmentId, segmentTick, gameTime, d);
        if (oob) {
            run.recordAnomaly("SPAWN_OUT_OF_BOUNDS", segmentId, segmentTick, gameTime,
                    "Entity '" + entityType + "' (event " + eventId + ") spawned outside arena bounds", d);
        }
    }

    public static synchronized void recordSpawnFailed(UUID instanceId, String segmentId, int segmentTick,
                                                      String eventId, String entityType, String reason,
                                                      long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("entity_type", entityType);
        d.addProperty("reason", reason);
        run.recordAnomaly("SPAWN_FAILED", segmentId, segmentTick, gameTime,
                "Failed to spawn '" + entityType + "' for event '" + eventId + "': " + reason, d);
    }

    public static synchronized void recordEntityOutOfBounds(UUID instanceId, String segmentId, int segmentTick,
                                                            String eventId, String entityType, String role,
                                                            UUID entityUuid, Vec3 worldPos, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("entity_type", entityType);
        d.addProperty("role", role);
        d.addProperty("uuid", entityUuid.toString());
        d.add("pos", vecJson(worldPos));
        run.recordAnomaly("OUT_OF_BOUNDS", segmentId, segmentTick, gameTime,
                "Tracked " + role + " '" + entityType + "' left stage arena bounds", d);
    }

    public static synchronized void recordEntityRemoved(UUID instanceId, String segmentId, int segmentTick,
                                                        String eventId, String entityType, String role,
                                                        UUID entityUuid, String removalReason, boolean alreadyDefeated,
                                                        boolean deadOrDying, float hp, float maxHp,
                                                        int ageTicks, boolean oob, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        SegmentSummary summary = run.segmentStats.get(segmentId);
        if (summary != null) summary.entitiesDefeated++;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("entity_type", entityType);
        d.addProperty("role", role);
        d.addProperty("uuid", entityUuid.toString());
        d.addProperty("reason", removalReason);
        d.addProperty("hp", hp);
        d.addProperty("max_hp", maxHp);
        d.addProperty("age_ticks", ageTicks);
        d.addProperty("out_of_bounds", oob);
        run.recordEvent("ENTITY_REMOVED", segmentId, segmentTick, gameTime, d);

        boolean highPriorityRole = "boss".equalsIgnoreCase(role) || "objective".equalsIgnoreCase(role);
        if (!alreadyDefeated && highPriorityRole && "DISCARDED".equals(removalReason) && !deadOrDying) {
            run.recordAnomaly("PREMATURE_DISCARD", segmentId, segmentTick, gameTime,
                    role + " '" + entityType + "' was DISCARDED while alive (hp=" + hp + "/" + maxHp
                            + ", age=" + ageTicks + "t, oob=" + oob + ")", d);
        }
    }

    public static synchronized void recordSilentVanish(UUID instanceId, String segmentId, int segmentTick,
                                                       String eventId, String role, UUID entityUuid,
                                                       long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("event_id", eventId);
        d.addProperty("role", role);
        d.addProperty("uuid", entityUuid.toString());
        run.recordAnomaly("SILENT_VANISH", segmentId, segmentTick, gameTime,
                "Tracked " + role + " (" + eventId + ") vanished in a loaded chunk without death/leave event", d);
    }

    public static synchronized void recordMusicDispatched(UUID instanceId, String segmentId, int segmentTick,
                                                          @Nullable StageDirectorSpec.MusicSpec music, boolean clear,
                                                          int playerCount, long gameTime) {
        RunTelemetry run = RUNS.get(instanceId);
        if (run == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("clear", clear);
        d.addProperty("players", playerCount);
        if (music != null) {
            d.addProperty("cue", music.cue());
            d.addProperty("ambient_query", music.ambientQuery());
            d.addProperty("combat_query", music.combatQuery());
        }
        run.recordEvent("MUSIC_DISPATCHED", segmentId, segmentTick, gameTime, d);
    }

    public static synchronized boolean recordExternal(@Nullable UUID instanceId, String kind, String detailJson) {
        RunTelemetry run = get(instanceId);
        if (run == null || kind == null || kind.isBlank()) {
            return false;
        }
        String cleanKind = kind.trim();
        if (cleanKind.length() > MAX_EXTERNAL_KIND_LEN) {
            cleanKind = cleanKind.substring(0, MAX_EXTERNAL_KIND_LEN);
        }
        JsonObject detail = new JsonObject();
        if (detailJson != null && !detailJson.isBlank()) {
            String bounded = detailJson.length() <= MAX_EXTERNAL_DETAIL_LEN
                    ? detailJson : detailJson.substring(0, MAX_EXTERNAL_DETAIL_LEN);
            try {
                JsonElement parsed = JsonParser.parseString(bounded);
                if (parsed.isJsonObject()) {
                    detail = parsed.getAsJsonObject();
                } else {
                    detail.addProperty("raw", bounded);
                }
            } catch (RuntimeException e) {
                detail.addProperty("raw", bounded);
            }
        }
        run.recordEvent("EXT:" + cleanKind, run.currentSegmentId, -1, run.lastGameTime, detail);
        return true;
    }

    public static boolean isOutOfBounds(AABB arenaBounds, Vec3 pos, double margin) {
        if (arenaBounds == null || pos == null) return false;
        return pos.x < arenaBounds.minX - margin || pos.x > arenaBounds.maxX + margin
                || pos.y < arenaBounds.minY - margin || pos.y > arenaBounds.maxY + margin
                || pos.z < arenaBounds.minZ - margin || pos.z > arenaBounds.maxZ + margin;
    }

    public static synchronized JsonObject snapshotJson(@Nullable UUID instanceId, long sinceSeq) {
        RunTelemetry run = get(instanceId);
        JsonObject root = new JsonObject();
        if (run == null) {
            root.addProperty("available", false);
            return root;
        }
        root.addProperty("available", true);
        root.add("summary", run.summaryJson());
        JsonArray events = new JsonArray();
        for (TelemetryEntry e : run.events) {
            if (e.seq > sinceSeq) {
                events.add(e.toJson());
            }
        }
        root.add("timeline", events);
        JsonArray anomalies = new JsonArray();
        for (AnomalyEntry a : run.anomalies) {
            if (a.seq > sinceSeq) {
                anomalies.add(a.toJson());
            }
        }
        root.add("anomalies", anomalies);
        root.addProperty("latest_seq", run.nextSeq - 1);
        return root;
    }

    public static synchronized DumpResult dumpTo(Path capturesRoot, @Nullable UUID instanceId,
                                                 @Nullable String runFolderName) throws IOException {
        RunTelemetry run = get(instanceId);
        if (run == null) {
            throw new IOException("No stage director telemetry run is available to dump");
        }
        String folder = (runFolderName == null || runFolderName.isBlank())
                ? sanitizeName(run.stageId) + "_" + RUN_STAMP.format(Instant.now())
                : sanitizeName(runFolderName);
        Path root = capturesRoot.toAbsolutePath().normalize();
        Path dir = root.resolve(folder).normalize();
        if (!dir.startsWith(root)) {
            throw new IOException("Invalid capture directory name");
        }
        Files.createDirectories(dir);

        Path summaryPath = dir.resolve("summary.json");
        JsonObject summary = run.summaryJson();
        JsonArray anomalies = new JsonArray();
        run.anomalies.forEach(a -> anomalies.add(a.toJson()));
        summary.add("anomalies", anomalies);
        Files.writeString(summaryPath, PRETTY.toJson(summary) + System.lineSeparator(), StandardCharsets.UTF_8);

        Path timelinePath = dir.resolve("timeline.jsonl");
        StringBuilder lines = new StringBuilder();
        for (TelemetryEntry e : run.events) {
            lines.append(COMPACT.toJson(e.toJson())).append('\n');
        }
        Files.writeString(timelinePath, lines.toString(), StandardCharsets.UTF_8);
        return new DumpResult(dir, summaryPath, timelinePath, run.events.size(), run.anomalies.size());
    }

    public static String sanitizeName(String raw) {
        if (raw == null || raw.isBlank()) return "run";
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        while (cleaned.contains("..")) cleaned = cleaned.replace("..", "_");
        if (cleaned.isEmpty() || cleaned.equals(".")) return "run";
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private static JsonArray vecJson(Vec3 v) {
        JsonArray arr = new JsonArray();
        arr.add(Math.round(v.x * 100.0D) / 100.0D);
        arr.add(Math.round(v.y * 100.0D) / 100.0D);
        arr.add(Math.round(v.z * 100.0D) / 100.0D);
        return arr;
    }

    public record DumpResult(Path directory, Path summaryFile, Path timelineFile, int eventCount, int anomalyCount) {
    }

    public static final class RunTelemetry {
        public final UUID instanceId;
        public final String stageId;
        public final long startGameTime;
        public long lastGameTime;
        public long endGameTime = -1L;
        public boolean completed;
        public String currentSegmentId = "";
        public long currentSegmentStartGameTime;
        public long nextSeq = 1L;
        public final Map<String, SegmentSummary> segmentStats = new LinkedHashMap<>();
        public final Deque<TelemetryEntry> events = new ArrayDeque<>();
        public final Deque<AnomalyEntry> anomalies = new ArrayDeque<>();

        private RunTelemetry(UUID instanceId, String stageId, long startGameTime) {
            this.instanceId = instanceId;
            this.stageId = stageId;
            this.startGameTime = startGameTime;
            this.lastGameTime = startGameTime;
        }

        private void recordEvent(String kind, String segmentId, int segmentTick, long gameTime, JsonObject detail) {
            this.lastGameTime = Math.max(this.lastGameTime, gameTime);
            if (events.size() >= MAX_EVENTS_PER_RUN) {
                events.removeFirst();
            }
            events.addLast(new TelemetryEntry(nextSeq++, kind, segmentId, segmentTick, gameTime, detail));
        }

        private void recordAnomaly(String code, String segmentId, int segmentTick, long gameTime,
                                   String message, JsonObject detail) {
            this.lastGameTime = Math.max(this.lastGameTime, gameTime);
            long seq = nextSeq++;
            if (events.size() >= MAX_EVENTS_PER_RUN) {
                events.removeFirst();
            }
            JsonObject evDetail = detail.deepCopy();
            evDetail.addProperty("anomaly_code", code);
            evDetail.addProperty("message", message);
            events.addLast(new TelemetryEntry(seq, "ANOMALY", segmentId, segmentTick, gameTime, evDetail));

            if (anomalies.size() >= MAX_ANOMALIES_PER_RUN) {
                anomalies.removeFirst();
            }
            anomalies.addLast(new AnomalyEntry(seq, code, segmentId, segmentTick, gameTime, message, detail.deepCopy()));
        }

        public JsonObject summaryJson() {
            JsonObject json = new JsonObject();
            json.addProperty("instance_id", instanceId.toString());
            json.addProperty("stage_id", stageId);
            json.addProperty("completed", completed);
            json.addProperty("current_segment", currentSegmentId);
            json.addProperty("start_game_time", startGameTime);
            json.addProperty("last_game_time", lastGameTime);
            if (endGameTime >= 0L) {
                json.addProperty("end_game_time", endGameTime);
                json.addProperty("total_elapsed_ticks", Math.max(0L, endGameTime - startGameTime));
            }
            json.addProperty("event_count", events.size());
            json.addProperty("anomaly_count", anomalies.size());
            JsonArray segs = new JsonArray();
            for (SegmentSummary s : segmentStats.values()) {
                segs.add(s.toJson());
            }
            json.add("segments", segs);
            return json;
        }
    }

    public static final class SegmentSummary {
        public final String id;
        public final int index;
        public int eventsFired;
        public int entitiesSpawned;
        public int entitiesDefeated;
        public int lastTick;
        public String advanceCause = "";
        public String nextSegmentId = "";

        private SegmentSummary(String id, int index) {
            this.id = id;
            this.index = index;
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("id", id);
            json.addProperty("index", index);
            json.addProperty("events_fired", eventsFired);
            json.addProperty("entities_spawned", entitiesSpawned);
            json.addProperty("entities_defeated", entitiesDefeated);
            json.addProperty("last_tick", lastTick);
            if (!advanceCause.isEmpty()) json.addProperty("advance_cause", advanceCause);
            if (!nextSegmentId.isEmpty()) json.addProperty("next_segment", nextSegmentId);
            return json;
        }
    }

    public record TelemetryEntry(long seq, String kind, String segmentId, int segmentTick,
                                 long gameTime, JsonObject detail) {
        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("seq", seq);
            json.addProperty("kind", kind);
            json.addProperty("segment", segmentId);
            json.addProperty("tick", segmentTick);
            json.addProperty("game_time", gameTime);
            json.add("detail", detail);
            return json;
        }
    }

    public record AnomalyEntry(long seq, String code, String segmentId, int segmentTick,
                               long gameTime, String message, JsonObject detail) {
        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("seq", seq);
            json.addProperty("code", code);
            json.addProperty("segment", segmentId);
            json.addProperty("tick", segmentTick);
            json.addProperty("game_time", gameTime);
            json.addProperty("message", message);
            json.add("detail", detail);
            return json;
        }
    }
}
