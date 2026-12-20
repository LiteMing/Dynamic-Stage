package vibe.liteming.dynamicstage.flight;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Generates canonical CMDCam-compatible stage flight scenes from parametric presets.
 *
 * <p>Point 0 is always anchored at {@code (0, 0, 0, yaw=0, pitch=0, roll=0, zoom=70)} because
 * {@code StageFlightPath} subtracts point 0 as its reference pose. Any tilt or roll ramps in
 * smoothly from 0 so it never cancels out.</p>
 */
public final class StageFlightPresets {

    public static final double DEFAULT_FOV = 70.0D;
    public static final double MIN_DURATION_SEC = 1.0D;
    public static final double MAX_DURATION_SEC = 600.0D;
    public static final double MAX_SPEED = 128.0D;
    public static final double MAX_RADIUS = 512.0D;
    public static final double MAX_ANGLE = 180.0D;

    private StageFlightPresets() {
    }

    public enum Preset {
        FORWARD("forward", false),
        ASCEND("ascend", false),
        DIVE("dive", false),
        ROLL_CRUISE("roll_cruise", false),
        ORBIT("orbit", true),
        SWAY_HOVER("sway_hover", true);

        private final String serializedName;
        private final boolean closedLoop;

        Preset(String serializedName, boolean closedLoop) {
            this.serializedName = serializedName;
            this.closedLoop = closedLoop;
        }

        public String serializedName() {
            return serializedName;
        }

        public boolean closedLoop() {
            return closedLoop;
        }

        public static Preset parse(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("Missing flight preset name");
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Preset preset : values()) {
                if (preset.serializedName.equals(normalized) || preset.name().equalsIgnoreCase(normalized)) {
                    return preset;
                }
            }
            throw new IllegalArgumentException("Unknown flight preset '" + raw + "'. Supported: "
                    + String.join(", ", names()));
        }

        public static List<String> names() {
            return java.util.Arrays.stream(values()).map(Preset::serializedName).toList();
        }
    }

    /** Immutable value spec serialized in StageDirector JSON or built from commands. */
    public record PresetSpec(
            Preset preset,
            double durationSec,
            double magnitude,
            double yawDeg,
            double pitchDeg,
            double rollDeg,
            int loop
    ) {
        public PresetSpec {
            if (preset == null) {
                throw new IllegalArgumentException("Flight preset cannot be null");
            }
            if (!Double.isFinite(durationSec) || durationSec < MIN_DURATION_SEC || durationSec > MAX_DURATION_SEC) {
                throw new IllegalArgumentException("Preset duration must be between "
                        + MIN_DURATION_SEC + " and " + MAX_DURATION_SEC + " seconds");
            }
            double maxMag = preset == Preset.ORBIT ? MAX_RADIUS : MAX_SPEED;
            if (!Double.isFinite(magnitude) || magnitude < 0.0D || magnitude > maxMag) {
                throw new IllegalArgumentException("Preset speed/radius out of bounds: " + magnitude);
            }
            if (!Double.isFinite(yawDeg) || Math.abs(yawDeg) > 360.0D) {
                throw new IllegalArgumentException("Preset yaw must be in [-360, 360]");
            }
            if (!Double.isFinite(pitchDeg) || Math.abs(pitchDeg) > 85.0D) {
                throw new IllegalArgumentException("Preset pitch must be in [-85, 85]");
            }
            if (!Double.isFinite(rollDeg) || Math.abs(rollDeg) > MAX_ANGLE) {
                throw new IllegalArgumentException("Preset roll must be in [-180, 180]");
            }
            if (loop < -1 || loop > StageFlightCodec.MAX_LOOPS) {
                throw new IllegalArgumentException("Preset loop must be -1 or >= 0");
            }
            // Open translation paths cannot safely use closePath boomerang loops unless explicitly desired;
            // normalize -0.0 so record equals() stays stable across JSON roundtrips.
            durationSec = cleanZero(durationSec);
            magnitude = cleanZero(magnitude);
            yawDeg = cleanZero(yawDeg);
            pitchDeg = cleanZero(pitchDeg);
            rollDeg = cleanZero(rollDeg);
        }

        public static PresetSpec defaults(Preset preset) {
            return switch (preset) {
                case FORWARD -> new PresetSpec(preset, 30.0D, 8.0D, 0.0D, 0.0D, 0.0D, 0);
                case ASCEND -> new PresetSpec(preset, 25.0D, 5.0D, 0.0D, -12.0D, 0.0D, 0);
                case DIVE -> new PresetSpec(preset, 25.0D, 6.0D, 0.0D, 18.0D, 0.0D, 0);
                case ROLL_CRUISE -> new PresetSpec(preset, 30.0D, 8.0D, 0.0D, 0.0D, 25.0D, 0);
                case ORBIT -> new PresetSpec(preset, 24.0D, 32.0D, 0.0D, 0.0D, 0.0D, -1);
                case SWAY_HOVER -> new PresetSpec(preset, 12.0D, 2.5D, 0.0D, 0.0D, 4.0D, -1);
            };
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("preset", preset.serializedName());
            json.addProperty("duration_sec", durationSec);
            json.addProperty("magnitude", magnitude);
            if (yawDeg != 0.0D) json.addProperty("yaw", yawDeg);
            if (pitchDeg != 0.0D) json.addProperty("pitch", pitchDeg);
            if (rollDeg != 0.0D) json.addProperty("roll", rollDeg);
            json.addProperty("loop", loop);
            return json;
        }

        public static PresetSpec fromJson(JsonObject json) {
            Preset preset = Preset.parse(json.get("preset").getAsString());
            PresetSpec def = defaults(preset);
            double duration = json.has("duration_sec") ? json.get("duration_sec").getAsDouble() : def.durationSec;
            double mag = json.has("magnitude") ? json.get("magnitude").getAsDouble()
                    : (json.has("speed") ? json.get("speed").getAsDouble()
                    : (json.has("radius") ? json.get("radius").getAsDouble() : def.magnitude));
            double yaw = json.has("yaw") ? json.get("yaw").getAsDouble() : def.yawDeg;
            double pitch = json.has("pitch") ? json.get("pitch").getAsDouble() : def.pitchDeg;
            double roll = json.has("roll") ? json.get("roll").getAsDouble() : def.rollDeg;
            int loop = json.has("loop") ? json.get("loop").getAsInt() : def.loop;
            return new PresetSpec(preset, duration, mag, yaw, pitch, roll, loop);
        }
    }

    /** Compiles a preset into a validated canonical single-scene CMDCam JSON payload. */
    public static StageFlightCodec.Scene compile(PresetSpec spec) throws IOException {
        if (spec == null) {
            throw new IllegalArgumentException("PresetSpec cannot be null");
        }
        JsonObject scene = new JsonObject();
        long durationMillis = Math.max(StageFlightCodec.MIN_DURATION_MILLIS,
                Math.min(StageFlightCodec.MAX_DURATION_MILLIS, Math.round(spec.durationSec() * 1000.0D)));
        scene.addProperty("duration", durationMillis);
        scene.addProperty("loop", spec.loop());
        scene.addProperty("mode", "default");
        scene.addProperty("inter", interpolationFor(spec.preset()));
        // Keep d_timing false for closed/stationary hover curves so zero-distance or roll curves never fail validation.
        scene.addProperty("d_timing", false);
        scene.addProperty("pitch_mode", 0);
        scene.add("points", buildPoints(spec));

        byte[] raw = scene.toString().getBytes(StandardCharsets.UTF_8);
        return StageFlightCodec.readSingle(raw);
    }

    private static String interpolationFor(Preset preset) {
        return switch (preset) {
            case FORWARD -> "linear";
            case ASCEND, DIVE, ROLL_CRUISE, ORBIT, SWAY_HOVER -> "hermite";
        };
    }

    private static JsonArray buildPoints(PresetSpec spec) {
        JsonArray points = new JsonArray();
        double yawRad = Math.toRadians(spec.yawDeg());
        // Minecraft yaw: 0 = +Z, 90 = -X, 180 = -Z, -90 = +X
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = Math.cos(yawRad);
        double rz = Math.sin(yawRad);

        switch (spec.preset()) {
            case FORWARD -> {
                double distance = Math.max(1.0D, spec.magnitude() * spec.durationSec());
                int steps = 16;
                for (int i = 0; i <= steps; i++) {
                    double t = i / (double) steps;
                    double ramp = smoothRamp(t);
                    addPoint(points, fx * distance * t, 0.0D, fz * distance * t,
                            0.0D, spec.pitchDeg() * ramp, spec.rollDeg() * ramp);
                }
            }
            case ASCEND -> {
                double climb = Math.max(1.0D, spec.magnitude() * spec.durationSec());
                double drift = climb * 0.35D;
                int steps = 20;
                for (int i = 0; i <= steps; i++) {
                    double t = i / (double) steps;
                    double ramp = smoothRamp(t);
                    double sway = Math.sin(t * Math.PI * 2.0D) * Math.min(8.0D, spec.magnitude() * 0.5D);
                    addPoint(points,
                            fx * drift * t + rx * sway,
                            climb * t,
                            fz * drift * t + rz * sway,
                            0.0D, spec.pitchDeg() * ramp, spec.rollDeg() * ramp);
                }
            }
            case DIVE -> {
                double drop = Math.max(1.0D, spec.magnitude() * spec.durationSec());
                double forward = drop * 0.6D;
                int steps = 20;
                for (int i = 0; i <= steps; i++) {
                    double t = i / (double) steps;
                    double ramp = smoothRamp(t);
                    addPoint(points,
                            fx * forward * t,
                            -drop * t,
                            fz * forward * t,
                            0.0D, spec.pitchDeg() * ramp, spec.rollDeg() * ramp);
                }
            }
            case ROLL_CRUISE -> {
                double distance = Math.max(1.0D, spec.magnitude() * spec.durationSec());
                double rollAmp = spec.rollDeg() == 0.0D ? 25.0D : spec.rollDeg();
                double swayAmp = Math.min(16.0D, Math.max(2.0D, spec.magnitude() * 0.8D));
                int steps = 32;
                for (int i = 0; i <= steps; i++) {
                    double t = i / (double) steps;
                    double phase = t * Math.PI * 4.0D;
                    double envelope = smoothRamp(t) * smoothRamp(1.0D - t);
                    double sway = Math.sin(phase) * swayAmp * envelope;
                    double bob = Math.sin(phase * 0.5D) * (swayAmp * 0.25D) * envelope;
                    double roll = Math.sin(phase) * rollAmp * envelope;
                    addPoint(points,
                            fx * distance * t + rx * sway,
                            bob,
                            fz * distance * t + rz * sway,
                            0.0D, spec.pitchDeg() * smoothRamp(t), roll);
                }
            }
            case ORBIT -> {
                // Pure circular translation starting at (0,0,0) with center at (-radius, 0, 0) rotated by yaw.
                // Yaw stays 0 so closePath never produces a 360-degree reverse whip-spin.
                double radius = Math.max(2.0D, spec.magnitude());
                int steps = 24;
                // Exclude final point when looping because StageFlightPath appends point 0 when loops != 0.
                int last = spec.loop() != 0 ? steps - 1 : steps;
                for (int i = 0; i <= last; i++) {
                    double angle = (i / (double) steps) * Math.PI * 2.0D;
                    double localX = (Math.cos(angle) - 1.0D) * radius;
                    double localZ = Math.sin(angle) * radius;
                    double worldX = rx * localX + fx * localZ;
                    double worldZ = rz * localX + fz * localZ;
                    double bob = Math.sin(angle) * Math.min(4.0D, radius * 0.08D);
                    double roll = Math.sin(angle) * spec.rollDeg();
                    addPoint(points, worldX, bob, worldZ, 0.0D, 0.0D, roll);
                }
            }
            case SWAY_HOVER -> {
                double amp = Math.max(0.5D, spec.magnitude());
                int steps = 16;
                int last = spec.loop() != 0 ? steps - 1 : steps;
                for (int i = 0; i <= last; i++) {
                    double angle = (i / (double) steps) * Math.PI * 2.0D;
                    double sx = Math.sin(angle) * amp;
                    double sy = Math.sin(angle * 2.0D) * (amp * 0.45D);
                    double sz = (Math.cos(angle) - 1.0D) * (amp * 0.35D);
                    double roll = Math.sin(angle) * spec.rollDeg();
                    addPoint(points,
                            rx * sx + fx * sz,
                            sy,
                            rz * sx + fz * sz,
                            0.0D, 0.0D, roll);
                }
            }
        }
        return points;
    }

    /** Smooth 0 -> 1 ease-in over the first 12% of the path so point 0 stays strictly at 0. */
    private static double smoothRamp(double t) {
        if (t <= 0.0D) return 0.0D;
        double u = Math.min(1.0D, t / 0.12D);
        return u * u * (3.0D - 2.0D * u);
    }

    private static void addPoint(JsonArray points, double x, double y, double z,
                                 double yaw, double pitch, double roll) {
        JsonObject point = new JsonObject();
        point.addProperty("x", round3(x));
        point.addProperty("y", round3(y));
        point.addProperty("z", round3(z));
        point.addProperty("rotationYaw", round3(yaw));
        point.addProperty("rotationPitch", round3(pitch));
        point.addProperty("roll", round3(roll));
        point.addProperty("zoom", DEFAULT_FOV);
        points.add(point);
    }

    private static double round3(double value) {
        double rounded = Math.round(value * 1000.0D) / 1000.0D;
        return cleanZero(rounded);
    }

    private static double cleanZero(double value) {
        return value == 0.0D ? 0.0D : value;
    }
}
