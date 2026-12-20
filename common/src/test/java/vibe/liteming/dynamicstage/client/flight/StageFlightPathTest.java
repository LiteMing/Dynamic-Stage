package vibe.liteming.dynamicstage.client.flight;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class StageFlightPathTest {
    @Test
    void samplesEveryCameraAttributeRelativeToTheFirstPoint() {
        StageFlightPath path = path(0, "linear", false,
                point(10, 64, 20, 30, 5, 2, 70),
                point(20, 68, 16, 50, -5, 12, 50));

        StageFlightPose pose = path.sample(500.0D);
        assertNotNull(pose);

        assertVec(new Vec3(5, 2, -2), pose.positionOffset());
        assertEquals(10.0F, pose.yaw(), 0.0001F);
        assertEquals(-5.0F, pose.pitch(), 0.0001F);
        assertEquals(5.0F, pose.roll(), 0.0001F);
        assertEquals(70.0F, pose.referenceFov(), 0.0001F);
        assertEquals(60.0F, pose.fov(), 0.0001F);
    }

    @Test
    void finiteLoopClosesThenFinishesWithOneNormalPass() {
        StageFlightPath path = path(1, "linear", false,
                point(0, 64, 0, 0, 0, 0, 70),
                point(10, 64, 0, 0, 0, 0, 70));

        StageFlightPose loopStart = path.sample(1000.0D);
        StageFlightPose finalPass = path.sample(1500.0D);
        assertNotNull(loopStart);
        assertNotNull(finalPass);
        assertVec(Vec3.ZERO, loopStart.positionOffset());
        assertVec(new Vec3(5, 0, 0), finalPass.positionOffset());
        assertNull(path.sample(2000.0D));
    }

    @Test
    void endlessLoopNeverExpires() {
        StageFlightPath path = path(-1, "linear", false,
                point(0, 64, 0, 0, 0, 0, 70),
                point(10, 64, 0, 0, 0, 0, 70));

        StageFlightPose pose = path.sample(1_000_000_250.0D);
        assertNotNull(pose);
        assertVec(new Vec3(5, 0, 0), pose.positionOffset());
    }

    @Test
    void finalPassKeepsTheLoopExitTangent() {
        StageFlightPath path = path(1, "hermite", false,
                point(0, 64, 0, 0, 0, 0, 70),
                point(10, 64, 0, 0, 0, 0, 70),
                point(20, 64, 0, 0, 0, 0, 70));

        StageFlightPose pose = path.sample(1050.0D);
        assertNotNull(pose);

        assertEquals(-0.215D, pose.positionOffset().x, 0.0001D);
    }

    @Test
    void normalHermitePathUsesLinearEndpointTangents() {
        StageFlightPath path = path(0, "hermite", false,
                point(0, 64, 0, 0, 0, 0, 70),
                point(10, 64, 0, 0, 0, 0, 70),
                point(20, 64, 0, 0, 0, 0, 70));

        StageFlightPose pose = path.sample(50.0D);
        assertNotNull(pose);

        assertEquals(1.0D, pose.positionOffset().x, 0.0001D);
    }

    @Test
    void distanceTimingSpendsEqualTimePerTravelDistance() {
        StageFlightPath path = path(0, "linear", true,
                point(0, 0, 0, 0, 0, 0, 70),
                point(1, 0, 0, 0, 0, 0, 70),
                point(10, 0, 0, 0, 0, 0, 70));

        StageFlightPose pose = path.sample(500.0D);
        assertNotNull(pose);
        assertVec(new Vec3(5, 0, 0), pose.positionOffset());
    }

    @Test
    void anchorRelativePathPreservesFirstKeyframeOffsetAndTilt() {
        String json = "{\"duration\":1000,\"loop\":0,\"mode\":\"default\","
                + "\"inter\":\"linear\",\"smooth_start\":false,\"pitch_mode\":0,"
                + "\"d_timing\":false,\"anchor_relative\":true,\"points\":["
                + point(10, 20, -5, 15, -12, 8, 65) + ","
                + point(10, 20, 35, 15, -12, 8, 65) + "]}";
        StageFlightPath path = StageFlightPath.parse(json.getBytes(StandardCharsets.UTF_8));

        StageFlightPose start = path.sample(0.0D);
        assertNotNull(start);
        assertVec(new Vec3(10, 20, -5), start.positionOffset());
        assertEquals(15.0F, start.yaw(), 0.0001F);
        assertEquals(-12.0F, start.pitch(), 0.0001F);
        assertEquals(8.0F, start.roll(), 0.0001F);
        assertEquals(70.0F, start.referenceFov(), 0.0001F);
        assertEquals(65.0F, start.fov(), 0.0001F);

        StageFlightPose mid = path.sample(500.0D);
        assertNotNull(mid);
        assertVec(new Vec3(10, 20, 15), mid.positionOffset());
        assertEquals(-12.0F, mid.pitch(), 0.0001F);
    }

    @Test
    void duplicateHoldKeyframesDoNotBoomerangOvershootInHermiteOrCubic() {
        for (String inter : new String[]{"hermite", "cubic"}) {
            // South-to-North path with a 2-keyframe hold at the South end (z=100, z=100 -> z=0)
            String startHoldJson = "{\"duration\":2000,\"loop\":0,\"mode\":\"default\","
                    + "\"inter\":\"" + inter + "\",\"smooth_start\":false,\"pitch_mode\":0,"
                    + "\"d_timing\":false,\"anchor_relative\":true,\"points\":["
                    + point(0, 0, 100, 0, 0, 0, 70) + ","
                    + point(0, 0, 100, 0, 0, 0, 70) + ","
                    + point(0, 0, 0, 0, 0, 0, 70) + "]}";
            StageFlightPath startHold = StageFlightPath.parse(startHoldJson.getBytes(StandardCharsets.UTF_8));
            // Entire first half [0..1000ms] must stay strictly pinned at z=100 (zero South overshoot!)
            for (int ms = 0; ms <= 1000; ms += 100) {
                StageFlightPose p = startHold.sample(ms);
                assertNotNull(p);
                assertEquals(100.0D, p.positionOffset().z, 1e-6, inter + " hold drifted at " + ms + "ms");
            }
            // Second half [1000..1999ms] must move monotonically North from 100 -> 0 with zero overshoot
            double prevZ = 100.0D;
            for (int ms = 1100; ms <= 1900; ms += 100) {
                StageFlightPose p = startHold.sample(ms);
                assertNotNull(p);
                double z = p.positionOffset().z;
                org.junit.jupiter.api.Assertions.assertTrue(z <= prevZ + 1e-6 && z >= -1e-6 && z <= 100.0D + 1e-6,
                        inter + " departure overshot at " + ms + "ms: z=" + z + " prev=" + prevZ);
                prevZ = z;
            }
            StageFlightPose nearEnd = startHold.sample(1999.0D);
            assertNotNull(nearEnd);
            org.junit.jupiter.api.Assertions.assertTrue(nearEnd.positionOffset().z < 0.2D && nearEnd.positionOffset().z >= -1e-6);

            // End hold: z=100 -> z=0, z=0 must brake monotonically and stay pinned at z=0
            String endHoldJson = "{\"duration\":2000,\"loop\":0,\"mode\":\"default\","
                    + "\"inter\":\"" + inter + "\",\"smooth_start\":false,\"pitch_mode\":0,"
                    + "\"d_timing\":false,\"anchor_relative\":true,\"points\":["
                    + point(0, 0, 100, 0, 0, 0, 70) + ","
                    + point(0, 0, 0, 0, 0, 0, 70) + ","
                    + point(0, 0, 0, 0, 0, 0, 70) + "]}";
            StageFlightPath endHold = StageFlightPath.parse(endHoldJson.getBytes(StandardCharsets.UTF_8));
            for (int ms = 1000; ms <= 1900; ms += 100) {
                StageFlightPose p = endHold.sample(ms);
                assertNotNull(p);
                assertEquals(0.0D, p.positionOffset().z, 1e-6, inter + " end hold drifted at " + ms + "ms");
            }
        }
    }

    @Test
    void customKeyframeNormalizedTimesControlSegmentDurationRatios() {
        // 3 keyframes over 1000ms: #1 at t=0.0 (x=0), #2 dragged to t=0.2 (x=10), #3 at t=1.0 (x=90).
        // Linear interpolation: at 200ms -> x=10; at 600ms (midpoint of 200..1000ms) -> x=50.
        String json = "{\"duration\":1000,\"loop\":0,\"mode\":\"default\","
                + "\"inter\":\"linear\",\"smooth_start\":false,\"pitch_mode\":0,"
                + "\"d_timing\":false,\"anchor_relative\":true,\"points\":["
                + "{\"x\":0,\"y\":0,\"z\":0,\"rotationYaw\":0,\"rotationPitch\":0,\"roll\":0,\"zoom\":70,\"t\":0.0},"
                + "{\"x\":10,\"y\":0,\"z\":0,\"rotationYaw\":0,\"rotationPitch\":0,\"roll\":0,\"zoom\":70,\"t\":0.2},"
                + "{\"x\":90,\"y\":0,\"z\":0,\"rotationYaw\":0,\"rotationPitch\":0,\"roll\":0,\"zoom\":70,\"t\":1.0}]}";
        StageFlightPath path = StageFlightPath.parse(json.getBytes(StandardCharsets.UTF_8));

        StageFlightPose at200 = path.sample(200.0D);
        StageFlightPose at600 = path.sample(600.0D);
        assertNotNull(at200);
        assertNotNull(at600);
        assertEquals(10.0D, at200.positionOffset().x, 1e-4);
        assertEquals(50.0D, at600.positionOffset().x, 1e-4);
    }

    @Test
    void draggingFirstAndLastKeyframesCreatesSmoothStartAndEndHolds() {
        // 2 keyframes over 1000ms: #1 dragged to t=0.25 (z=100), #2 dragged to t=0.75 (z=0).
        // [0..250ms] must hold strictly at z=100; [250..750ms] moves smoothly to 0; [750..999ms] holds at z=0.
        String json = "{\"duration\":1000,\"loop\":0,\"mode\":\"default\","
                + "\"inter\":\"hermite\",\"smooth_start\":false,\"pitch_mode\":0,"
                + "\"d_timing\":false,\"anchor_relative\":true,\"points\":["
                + "{\"x\":0,\"y\":0,\"z\":100,\"rotationYaw\":0,\"rotationPitch\":0,\"roll\":0,\"zoom\":70,\"t\":0.25},"
                + "{\"x\":0,\"y\":0,\"z\":0,\"rotationYaw\":0,\"rotationPitch\":0,\"roll\":0,\"zoom\":70,\"t\":0.75}]}";
        StageFlightPath path = StageFlightPath.parse(json.getBytes(StandardCharsets.UTF_8));

        assertEquals(100.0D, path.sample(0.0D).positionOffset().z, 1e-6);
        assertEquals(100.0D, path.sample(250.0D).positionOffset().z, 1e-6);
        double midZ = path.sample(500.0D).positionOffset().z;
        assertEquals(50.0D, midZ, 1e-4);
        assertEquals(0.0D, path.sample(750.0D).positionOffset().z, 1e-6);
        assertEquals(0.0D, path.sample(999.0D).positionOffset().z, 1e-6);
    }

    private static StageFlightPath path(int loop, String interpolation, boolean distanceTiming,
                                        String... points) {
        String json = "{\"duration\":1000,\"loop\":" + loop + ",\"mode\":\"outside\","
                + "\"inter\":\"" + interpolation + "\",\"smooth_start\":false,\"pitch_mode\":0,"
                + "\"d_timing\":" + distanceTiming + ",\"points\":[" + String.join(",", points) + "]}";
        return StageFlightPath.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String point(double x, double y, double z, double yaw, double pitch,
                                double roll, double fov) {
        return "{\"x\":" + x + ",\"y\":" + y + ",\"z\":" + z
                + ",\"rotationYaw\":" + yaw + ",\"rotationPitch\":" + pitch
                + ",\"roll\":" + roll + ",\"zoom\":" + fov + "}";
    }

    private static void assertVec(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, 0.0001D);
        assertEquals(expected.y, actual.y, 0.0001D);
        assertEquals(expected.z, actual.z, 0.0001D);
    }
}
