package vibe.liteming.dynamicstage.client.director;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.stage.StageBoundary;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.util.Locale;

/**
 * Free orbit / pan / dolly camera for both the AUI Director Studio viewport and the
 * OP-gated Stage Observer external camera presets.
 *
 * <p>{@code studioActive} and {@code observerActive} are strictly decoupled so turning off
 * 3D debug markers ({@code ClientDirectorPreview.clear()}) never wipes an active observer
 * camera override.</p>
 */
public final class StudioCameraController {

    private static final double MIN_ORBIT_DIST = 3.0D;
    private static final double MAX_ORBIT_DIST = 90.0D;
    private static final float ORBIT_SENSITIVITY = 0.22F;

    private static boolean studioActive;
    private static Vec3 orbitPivot = Vec3.ZERO;
    private static double orbitDistance = 16.0D;
    private static float studioYaw;
    private static float studioPitch;
    private static Vec3 studioCameraPos = Vec3.ZERO;

    private static boolean observerActive;
    private static String observerPreset = "player";
    private static Vec3 observerPos = Vec3.ZERO;
    private static float observerYaw;
    private static float observerPitch;

    private static double tanHalfFovX = Math.tan(Math.toRadians(35.0D)) * (16.0D / 9.0D);
    private static double tanHalfFovY = Math.tan(Math.toRadians(35.0D));

    private StudioCameraController() {
    }

    public static void activateFromCurrentCamera() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !StageWorlds.isStageLevel(mc.level)) {
            return;
        }
        Camera cam = mc.gameRenderer.getMainCamera();
        studioYaw = cam.getYRot();
        studioPitch = Mth.clamp(cam.getXRot(), -89.0F, 89.0F);
        studioCameraPos = cam.getPosition();
        Vec3 forward = forwardVec(studioYaw, studioPitch);
        orbitDistance = 16.0D;
        orbitPivot = studioCameraPos.add(forward.scale(orbitDistance));
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (session != null) {
            AABB bounds = session.boundary().bounds(session.stageOrigin());
            Vec3 clamped = new Vec3(
                    Mth.clamp(orbitPivot.x, bounds.minX, bounds.maxX),
                    Mth.clamp(orbitPivot.y, bounds.minY, bounds.maxY),
                    Mth.clamp(orbitPivot.z, bounds.minZ, bounds.maxZ));
            orbitPivot = clamped;
            orbitDistance = Mth.clamp(studioCameraPos.distanceTo(orbitPivot), MIN_ORBIT_DIST, MAX_ORBIT_DIST);
            recomputeStudioCameraPos();
        }
        studioActive = true;
    }

    public static void deactivate() {
        studioActive = false;
    }

    public static void clearObserverCamera() {
        observerActive = false;
        observerPreset = "player";
    }

    public static boolean canUseObserverCamera() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !StageWorlds.isStageLevel(mc.level)) {
            return false;
        }
        if (mc.player.hasPermissions(2)) {
            return true;
        }
        var sp = mc.getSingleplayerServer();
        return sp != null && sp.isSingleplayerOwner(mc.player.getGameProfile());
    }

    public static boolean setObserverPreset(String presetName) {
        if (presetName == null || presetName.isBlank() || "player".equalsIgnoreCase(presetName.trim())) {
            clearObserverCamera();
            return true;
        }
        if (!canUseObserverCamera()) {
            return false;
        }
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (session == null) {
            return false;
        }
        CameraPose pose = computePreset(session.stageOrigin(), session.boundary(), presetName);
        observerPos = pose.pos();
        observerYaw = pose.yaw();
        observerPitch = pose.pitch();
        observerPreset = presetName.trim().toLowerCase(Locale.ROOT);
        observerActive = true;
        return true;
    }

    public static boolean setObserverLocalPose(Vec3 localPos, float yawDeg, float pitchDeg) {
        if (!canUseObserverCamera()) {
            return false;
        }
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (session == null || localPos == null) {
            return false;
        }
        observerPos = Vec3.atLowerCornerOf(session.stageOrigin()).add(localPos);
        observerYaw = Mth.wrapDegrees(yawDeg);
        observerPitch = Mth.clamp(pitchDeg, -89.0F, 89.0F);
        observerPreset = "custom";
        observerActive = true;
        return true;
    }

    /** Pure, unit-testable preset calculation scaled to arena boundary dimensions. */
    public static CameraPose computePreset(BlockPos stageOrigin, StageBoundary boundary, String rawPreset) {
        String key = rawPreset == null ? "overview" : rawPreset.trim().toLowerCase(Locale.ROOT);
        AABB bounds = boundary.bounds(stageOrigin);
        Vec3 center = new Vec3(
                (bounds.minX + bounds.maxX) * 0.5D,
                bounds.minY + bounds.getYsize() * 0.50D,
                (bounds.minZ + bounds.maxZ) * 0.5D);
        double w = bounds.getXsize();
        double d = bounds.getZsize();
        double h = bounds.getYsize();
        return switch (key) {
            case "front" -> lookAt(new Vec3(center.x, bounds.minY + h * 0.42D, bounds.minZ + d * 0.14D),
                    new Vec3(center.x, bounds.minY + h * 0.50D, bounds.maxZ - d * 0.20D));
            case "overview" -> lookAt(new Vec3(center.x - w * 0.58D, bounds.maxY + h * 0.35D, bounds.minZ - d * 0.28D),
                    center);
            case "top" -> {
                double span = Math.max(w, d);
                Vec3 pos = new Vec3(center.x, bounds.maxY + Math.max(18.0D, span * 0.68D), center.z - 0.5D);
                yield new CameraPose(pos, 0.0F, 89.0F);
            }
            case "side" -> lookAt(new Vec3(bounds.maxX + w * 0.38D, bounds.minY + h * 0.58D, center.z), center);
            default -> throw new IllegalArgumentException("Unknown camera preset '" + rawPreset
                    + "'. Supported: player, front, overview, top, side");
        };
    }

    public static CameraPose lookAt(Vec3 from, Vec3 target) {
        Vec3 diff = target.subtract(from);
        if (diff.lengthSqr() < 1e-8D) {
            return new CameraPose(from, 0.0F, 0.0F);
        }
        double horiz = Math.sqrt(diff.x * diff.x + diff.z * diff.z);
        float yawDeg = (float) Math.toDegrees(Math.atan2(-diff.x, diff.z));
        float pitchDeg = Mth.clamp((float) Math.toDegrees(-Math.atan2(diff.y, horiz)), -89.0F, 89.0F);
        return new CameraPose(from, Mth.wrapDegrees(yawDeg), pitchDeg);
    }

    public static boolean isObserverActive() {
        if (!observerActive) {
            return false;
        }
        if (!canUseObserverCamera()) {
            observerActive = false;
            observerPreset = "player";
            return false;
        }
        return true;
    }

    public static boolean isStudioActive() {
        if (!studioActive) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !StageWorlds.isStageLevel(mc.level) || !AuiDirectorEditorBridge.isOpen()) {
            studioActive = false;
            return false;
        }
        return true;
    }

    public static boolean isActive() {
        return isObserverActive() || isStudioActive();
    }

    public static String observerPresetName() {
        return isObserverActive() ? observerPreset : (isStudioActive() ? "studio" : "player");
    }

    public static Vec3 cameraPos() {
        return isObserverActive() ? observerPos : studioCameraPos;
    }

    public static Vec3 orbitPivot() {
        return orbitPivot;
    }

    public static float yaw() {
        return isObserverActive() ? observerYaw : studioYaw;
    }

    public static float pitch() {
        return isObserverActive() ? observerPitch : studioPitch;
    }

    public static void updateProjection(Matrix4f projection) {
        if (projection == null) {
            return;
        }
        float m00 = Math.abs(projection.m00());
        float m11 = Math.abs(projection.m11());
        if (m00 > 1e-4F && m11 > 1e-4F) {
            tanHalfFovX = 1.0D / m00;
            tanHalfFovY = 1.0D / m11;
        }
    }

    public static void orbit(double dxRawPixels, double dyRawPixels) {
        if (!isStudioActive()) return;
        studioYaw = Mth.wrapDegrees(studioYaw + (float) (dxRawPixels * ORBIT_SENSITIVITY));
        studioPitch = Mth.clamp(studioPitch + (float) (dyRawPixels * ORBIT_SENSITIVITY), -89.0F, 89.0F);
        recomputeStudioCameraPos();
    }

    public static void pan(double dxRawPixels, double dyRawPixels) {
        if (!isStudioActive()) return;
        Vec3 forward = forwardVec(studioYaw, studioPitch);
        Vec3 right = rightVec(studioYaw);
        Vec3 up = right.cross(forward).normalize();
        double scale = Math.max(0.01D, orbitDistance * 0.0018D);
        Vec3 shift = right.scale(-dxRawPixels * scale).add(up.scale(dyRawPixels * scale));
        orbitPivot = orbitPivot.add(shift);
        recomputeStudioCameraPos();
    }

    public static void dolly(double scrollDelta) {
        if (!isStudioActive() || scrollDelta == 0.0D) return;
        double factor = scrollDelta > 0.0D ? 0.86D : 1.16D;
        orbitDistance = Mth.clamp(orbitDistance * factor, MIN_ORBIT_DIST, MAX_ORBIT_DIST);
        recomputeStudioCameraPos();
    }

    public static Vec3 unprojectCursorRay(double rawX, double rawY) {
        Minecraft mc = Minecraft.getInstance();
        int screenW = Math.max(1, mc.getWindow().getScreenWidth());
        int screenH = Math.max(1, mc.getWindow().getScreenHeight());
        double ndcX = 2.0D * (rawX / screenW) - 1.0D;
        double ndcY = 1.0D - 2.0D * (rawY / screenH);

        float y = isActive() ? yaw() : mc.gameRenderer.getMainCamera().getYRot();
        float p = isActive() ? pitch() : mc.gameRenderer.getMainCamera().getXRot();
        Vec3 forward = forwardVec(y, p);
        Vec3 right = rightVec(y);
        Vec3 up = right.cross(forward).normalize();
        return forward.add(right.scale(ndcX * tanHalfFovX)).add(up.scale(ndcY * tanHalfFovY)).normalize();
    }

    public static Vec3 rayOrigin() {
        return isActive() ? cameraPos() : Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
    }

    private static void recomputeStudioCameraPos() {
        studioCameraPos = orbitPivot.subtract(forwardVec(studioYaw, studioPitch).scale(orbitDistance));
    }

    public static Vec3 forwardVec(float yawDeg, float pitchDeg) {
        double y = Math.toRadians(yawDeg);
        double p = Math.toRadians(pitchDeg);
        double cosP = Math.cos(p);
        return new Vec3(-Math.sin(y) * cosP, -Math.sin(p), Math.cos(y) * cosP).normalize();
    }

    public static Vec3 rightVec(float yawDeg) {
        double y = Math.toRadians(yawDeg);
        return new Vec3(-Math.cos(y), 0.0D, -Math.sin(y)).normalize();
    }

    public record CameraPose(Vec3 pos, float yaw, float pitch) {
    }
}
