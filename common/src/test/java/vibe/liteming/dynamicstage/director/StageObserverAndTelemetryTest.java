package vibe.liteming.dynamicstage.director;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vibe.liteming.dynamicstage.client.director.StudioCameraController;
import vibe.liteming.dynamicstage.client.observer.StageObserverServer;
import vibe.liteming.dynamicstage.stage.StageBoundary;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StageObserverAndTelemetryTest {

    @Test
    void telemetryDetectsAnomaliesAndDumpsCleanFiles(@TempDir Path tempDir) throws Exception {
        StageDirectorTelemetry.clearAll();
        UUID inst = UUID.randomUUID();
        UUID mobId = UUID.randomUUID();
        AABB arena = new AABB(-24, 64, -24, 24, 88, 24);

        StageDirectorTelemetry.beginRun(inst, "eosd_stage6", 100L);
        StageDirectorTelemetry.recordSegmentEnter(inst, "midboss", 1, "road_1", 100L);
        StageDirectorTelemetry.recordEntitySpawned(inst, "midboss", 20, "turret",
                "youkaishomecoming:shooter", "objective", mobId, new Vec3(0, 74, 10), arena, 120L);
        StageDirectorTelemetry.recordEntityOutOfBounds(inst, "midboss", 30, "turret",
                "youkaishomecoming:shooter", "objective", mobId, new Vec3(0, 74, 80), 130L);
        StageDirectorTelemetry.recordEntityRemoved(inst, "midboss", 31, "turret",
                "youkaishomecoming:shooter", "objective", mobId, "DISCARDED",
                false, false, 120.0F, 120.0F, 11, true, 131L);
        StageDirectorTelemetry.recordSegmentAdvance(inst, "midboss", 2, "OBJECTIVE_DEFEATED", "outro", 132L);
        StageDirectorTelemetry.recordExternal(inst, "mbm_cue", "{\"session\":\"abc\"}");
        StageDirectorTelemetry.recordStageComplete(inst, "outro", 10, 150L);

        JsonObject snap = StageDirectorTelemetry.snapshotJson(inst, 0L);
        assertTrue(snap.get("available").getAsBoolean());
        // Expected 3 anomalies: OUT_OF_BOUNDS, PREMATURE_DISCARD, EMPTY_WAVE
        assertEquals(3, snap.getAsJsonArray("anomalies").size());

        long latest = snap.get("latest_seq").getAsLong();
        JsonObject delta = StageDirectorTelemetry.snapshotJson(inst, latest);
        assertEquals(0, delta.getAsJsonArray("timeline").size());

        StageDirectorTelemetry.DumpResult dump = StageDirectorTelemetry.dumpTo(tempDir, inst, "../bad_name");
        assertTrue(dump.directory().startsWith(tempDir.toAbsolutePath().normalize()));
        assertTrue(Files.isRegularFile(dump.summaryFile()));
        assertTrue(Files.isRegularFile(dump.timelineFile()));
        assertEquals(3, dump.anomalyCount());
        StageDirectorTelemetry.clearAll();
    }

    @Test
    void cameraPresetsScaleToBoundaryAndAvoidZenithSingularity() {
        BlockPos origin = new BlockPos(2048, 80, 0);
        StageBoundary boundary = new StageBoundary(56, 56, 28, StageBoundary.UNSET_COLOR);
        for (String preset : new String[]{"front", "overview", "top", "side"}) {
            StudioCameraController.CameraPose pose = StudioCameraController.computePreset(origin, boundary, preset);
            assertTrue(Math.abs(pose.pitch()) <= 89.0F, "Pitch must stay strictly within [-89, 89]");
            assertTrue(Double.isFinite(pose.pos().x) && Double.isFinite(pose.pos().y) && Double.isFinite(pose.pos().z));
        }
    }

    @Test
    void observerServerEnforcesAuthBodyCapDiscoveryAndCleanup(@TempDir Path tempDir) throws Exception {
        Path discovery = tempDir.resolve("observer.json");
        StageObserverServer srv = new StageObserverServer((method, path, query, body) -> {
            JsonObject res = new JsonObject();
            res.addProperty("ok", true);
            res.addProperty("path", path);
            res.addProperty("echo", body.has("msg") ? body.get("msg").getAsString() : "");
            return StageObserverServer.HttpResponse.ok(res);
        }, discovery, "test-secret-token");

        int port = srv.start(0);
        try {
            assertTrue(Files.isRegularFile(discovery));
            String discText = Files.readString(discovery, StandardCharsets.UTF_8);
            assertTrue(discText.contains("test-secret-token"));
            assertTrue(discText.contains("127.0.0.1:" + port));

            // 1. Missing token -> 401
            String unauth = rawHttp(port, "GET /status HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
            assertTrue(unauth.startsWith("HTTP/1.1 401"), unauth);

            // 2. Valid token + POST + Expect: 100-continue -> 200
            String payload = "{\"msg\":\"hello\"}";
            String authed = rawHttp(port, "POST /echo HTTP/1.1\r\n"
                    + "host: 127.0.0.1\r\n"
                    + "authorization: Bearer test-secret-token\r\n"
                    + "expect: 100-continue\r\n"
                    + "content-length: " + payload.length() + "\r\n\r\n" + payload);
            assertTrue(authed.contains("HTTP/1.1 200 OK"), authed);
            assertTrue(authed.contains("\"echo\":\"hello\""), authed);

            // 3. Oversized Content-Length -> 413
            String big = rawHttp(port, "POST /echo HTTP/1.1\r\n"
                    + "Authorization: Bearer test-secret-token\r\n"
                    + "Content-Length: 999999\r\n\r\n");
            assertTrue(big.startsWith("HTTP/1.1 413"), big);
        } finally {
            srv.stop();
        }
        assertFalse(Files.exists(discovery), "Discovery file must be cleaned up on stop()");
    }

    private static String rawHttp(int port, String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
