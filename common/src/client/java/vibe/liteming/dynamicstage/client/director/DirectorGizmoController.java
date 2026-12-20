package vibe.liteming.dynamicstage.client.director;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.world.StageWorlds;

/**
 * Unified Phase 2 + Phase 3 3D viewport interaction controller:
 * <ul>
 *   <li>Inside AUI Director Studio (YH-matched controls): LMB cursor-ray select &amp; 3-axis Gizmo drag,
 *       RMB drag orbit, MMB / Shift+RMB drag pan, Scroll wheel dolly.</li>
 *   <li>In standalone 3D Gizmo mode (G key, no screen): crosshair ray select &amp; 3-axis drag + scroll nudges.</li>
 * </ul>
 */
public final class DirectorGizmoController {

    public enum Axis {
        X(new Vec3(1, 0, 0)),
        Y(new Vec3(0, 1, 0)),
        Z(new Vec3(0, 0, 1));

        private final Vec3 dir;

        Axis(Vec3 dir) {
            this.dir = dir;
        }

        public Vec3 dir() {
            return dir;
        }
    }

    @Nullable private static Axis hoveredAxis;
    @Nullable private static String hoveredEventId;
    @Nullable private static Axis draggingAxis;
    @Nullable private static StageDirectorSpec.EventSpec dragStartEvent;
    @Nullable private static String dragSegmentId;
    private static double dragInitialAxisT;
    @Nullable private static Vec3 dragCurrentLocalPos;

    private static boolean uiPointerDown;
    private static boolean viewportOrbiting;
    private static boolean viewportPanning;

    private DirectorGizmoController() {
    }

    public static boolean isStandaloneGizmoActive() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.player != null && mc.screen == null
                && StageWorlds.isStageLevel(mc.level)
                && ClientDirectorPreview.isGizmoActive()
                && ClientStageSession.active() != null;
    }

    public static boolean isStudioViewportActive() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && StageWorlds.isStageLevel(mc.level)
                && AuiDirectorEditorBridge.isOpen()
                && ClientStageSession.active() != null;
    }

    @Nullable
    public static Axis hoveredAxis() {
        return hoveredAxis;
    }

    @Nullable
    public static Axis draggingAxis() {
        return draggingAxis;
    }

    @Nullable
    public static String hoveredEventId() {
        return hoveredEventId;
    }

    public static double gizmoScale(Vec3 pointWorldPos, Vec3 cameraPos) {
        double dist = pointWorldPos.distanceTo(cameraPos);
        return Mth.clamp(dist * 0.12D, 0.75D, 3.0D);
    }

    public static void clearTransient() {
        if (draggingAxis != null) {
            commitOrAbortDrag(false);
        }
        hoveredAxis = null;
        hoveredEventId = null;
        uiPointerDown = false;
        viewportOrbiting = false;
        viewportPanning = false;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isWindowActive() || mc.level == null || !StageWorlds.isStageLevel(mc.level)) {
            clearTransient();
            return;
        }
        if (isStudioViewportActive()) {
            // Studio mode updates hover/drag directly from MouseHandler.onMove; no actionbar spam.
            return;
        }
        viewportOrbiting = false;
        viewportPanning = false;
        uiPointerDown = false;

        if (!isStandaloneGizmoActive()) {
            if (draggingAxis != null) {
                commitOrAbortDrag(false);
            }
            hoveredAxis = null;
            hoveredEventId = null;
            return;
        }

        ClientStageSession.Snapshot session = ClientStageSession.active();
        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        if (session == null || segment == null) {
            hoveredAxis = null;
            hoveredEventId = null;
            return;
        }

        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 rayOrigin = camera.getPosition();
        Vector3f look = camera.getLookVector();
        Vec3 rayDir = new Vec3(look.x(), look.y(), look.z()).normalize();
        Vec3 stageOrigin = Vec3.atLowerCornerOf(session.stageOrigin());

        if (draggingAxis != null && dragStartEvent != null) {
            updateDrag(rayOrigin, rayDir, stageOrigin, session.boundary().bounds(session.stageOrigin()));
        } else {
            updateHover(rayOrigin, rayDir, stageOrigin, segment);
        }

        if (mc.player != null) {
            StageDirectorSpec.EventSpec sel = ClientDirectorPreview.selectedEvent();
            String msg;
            if (draggingAxis != null && sel != null && dragCurrentLocalPos != null) {
                msg = String.format(java.util.Locale.ROOT,
                        "[3D Gizmo] 拖拽 %s 轴 · %s → (%.2f, %.2f, %.2f)  [Shift细调0.1]",
                        draggingAxis.name(), sel.id(),
                        dragCurrentLocalPos.x, dragCurrentLocalPos.y, dragCurrentLocalPos.z);
            } else if (sel != null) {
                String axisHint = hoveredAxis != null ? (" · 悬停" + hoveredAxis.name() + "轴(滚轮微调)") : "";
                msg = String.format(java.util.Locale.ROOT,
                        "[3D Gizmo] 选中: %s (t=%d)%s  | 左键拖轴/选点 · Alt+滚轮调时 · G退 · K工作台",
                        sel.id(), sel.atTick(), axisHint);
            } else {
                msg = "[3D Gizmo 已开启] 左键点选实体晶体 · G退出抓点 · K打开导演工作台";
            }
            mc.player.displayClientMessage(Component.literal(msg), true);
        }
    }

    public static boolean onMousePress(double rawX, double rawY, int button, int action, int mods) {
        if (isStudioViewportActive()) {
            return handleStudioPress(rawX, rawY, button, action);
        }
        if (!isStandaloneGizmoActive()) {
            return false;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        if (action == GLFW.GLFW_RELEASE) {
            if (draggingAxis != null) {
                commitOrAbortDrag(true);
                return true;
            }
            return false;
        }
        if (action != GLFW.GLFW_PRESS) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        Camera camera = mc.gameRenderer.getMainCamera();
        Vector3f look = camera.getLookVector();
        return performLeftPickOrAxisGrab(camera.getPosition(), new Vec3(look.x(), look.y(), look.z()).normalize());
    }

    public static boolean onMouseMove(double rawX, double rawY, double dx, double dy) {
        if (!isStudioViewportActive()) {
            return false;
        }
        if (uiPointerDown) {
            return false;
        }
        if (viewportOrbiting) {
            StudioCameraController.orbit(dx, dy);
            return true;
        }
        if (viewportPanning) {
            StudioCameraController.pan(dx, dy);
            return true;
        }
        ClientStageSession.Snapshot session = ClientStageSession.active();
        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        if (session == null || segment == null) {
            return false;
        }
        Vec3 rayOrigin = StudioCameraController.rayOrigin();
        Vec3 rayDir = StudioCameraController.unprojectCursorRay(rawX, rawY);
        Vec3 stageOrigin = Vec3.atLowerCornerOf(session.stageOrigin());
        if (draggingAxis != null && dragStartEvent != null) {
            updateDrag(rayOrigin, rayDir, stageOrigin, session.boundary().bounds(session.stageOrigin()));
            return true;
        }
        if (AuiDirectorEditorBridge.isInOpenViewport(rawX, rawY)) {
            updateHover(rayOrigin, rayDir, stageOrigin, segment);
        } else {
            hoveredAxis = null;
            hoveredEventId = null;
        }
        return false;
    }

    public static boolean onMouseScroll(double rawX, double rawY, double scrollDelta) {
        if (scrollDelta == 0.0D) {
            return false;
        }
        if (isStudioViewportActive()) {
            if (uiPointerDown || !AuiDirectorEditorBridge.isInOpenViewport(rawX, rawY)) {
                return false;
            }
            if (Screen.hasAltDown() && ClientDirectorPreview.selectedEvent() != null) {
                return nudgeSelectedTick(scrollDelta);
            }
            StudioCameraController.dolly(scrollDelta);
            return true;
        }
        if (!isStandaloneGizmoActive()) {
            return false;
        }
        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.EventSpec selected = ClientDirectorPreview.selectedEvent();
        if (segment == null || selected == null) {
            return false;
        }
        int sign = scrollDelta > 0.0D ? 1 : -1;
        boolean shift = Screen.hasShiftDown();
        if (Screen.hasAltDown()) {
            return nudgeSelectedTick(scrollDelta);
        }
        if (Screen.hasControlDown()) {
            float deltaYaw = sign * (shift ? 5.0F : 15.0F);
            float nextYaw = Mth.wrapDegrees(selected.yaw() + deltaYaw);
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.updateEventTransform(
                    segment.id(), selected.id(), selected.pos(), nextYaw, selected.pitch(), selected.atTick()));
            return true;
        }
        if (hoveredAxis != null) {
            double step = sign * (shift ? 0.1D : 0.5D);
            Vec3 moved = selected.pos().add(hoveredAxis.dir().scale(step));
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.updateEventTransform(
                    segment.id(), selected.id(), moved, selected.yaw(), selected.pitch(), selected.atTick()));
            return true;
        }
        return false;
    }

    private static boolean handleStudioPress(double rawX, double rawY, int button, int action) {
        if (action == GLFW.GLFW_RELEASE) {
            if (uiPointerDown) {
                uiPointerDown = false;
                return false;
            }
            boolean handled = false;
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingAxis != null) {
                commitOrAbortDrag(true);
                handled = true;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && (viewportOrbiting || viewportPanning)) {
                viewportOrbiting = false;
                viewportPanning = false;
                handled = true;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && viewportPanning) {
                viewportPanning = false;
                handled = true;
            }
            return handled;
        }
        if (action != GLFW.GLFW_PRESS) {
            return false;
        }
        if (!AuiDirectorEditorBridge.isInOpenViewport(rawX, rawY)) {
            uiPointerDown = true;
            return false;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Vec3 rayOrigin = StudioCameraController.rayOrigin();
            Vec3 rayDir = StudioCameraController.unprojectCursorRay(rawX, rawY);
            return performLeftPickOrAxisGrab(rayOrigin, rayDir);
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (Screen.hasShiftDown()) {
                viewportPanning = true;
            } else {
                viewportOrbiting = true;
            }
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            viewportPanning = true;
            return true;
        }
        return false;
    }

    private static boolean performLeftPickOrAxisGrab(Vec3 rayOrigin, Vec3 rayDir) {
        ClientStageSession.Snapshot session = ClientStageSession.active();
        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        if (session == null || segment == null) {
            return true;
        }
        Vec3 stageOrigin = Vec3.atLowerCornerOf(session.stageOrigin());
        StageDirectorSpec.EventSpec selected = ClientDirectorPreview.selectedEvent();
        if (selected != null) {
            Vec3 selWorld = stageOrigin.add(ClientDirectorPreview.effectiveEventPos(selected));
            Axis hitAxis = pickAxis(rayOrigin, rayDir, selWorld);
            if (hitAxis != null) {
                Double initT = projectRayOntoAxis(rayOrigin, rayDir, selWorld, hitAxis.dir());
                if (initT != null) {
                    draggingAxis = hitAxis;
                    dragStartEvent = selected;
                    dragSegmentId = segment.id();
                    dragInitialAxisT = initT;
                    dragCurrentLocalPos = selected.pos();
                    ClientDirectorPreview.setLiveDrag(selected.id(), selected.pos());
                    return true;
                }
            }
        }
        String hitEvent = pickEvent(rayOrigin, rayDir, stageOrigin, segment);
        ClientDirectorPreview.selectEvent(hitEvent);
        return true;
    }

    private static boolean nudgeSelectedTick(double scrollDelta) {
        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.EventSpec selected = ClientDirectorPreview.selectedEvent();
        if (segment == null || selected == null) return false;
        int sign = scrollDelta > 0.0D ? 1 : -1;
        int deltaTick = sign * (Screen.hasShiftDown() ? 1 : 10);
        int nextTick = Math.max(0, Math.min(StageDirectorSpec.MAX_DURATION_TICKS, selected.atTick() + deltaTick));
        DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.updateEventTransform(
                segment.id(), selected.id(), selected.pos(), selected.yaw(), selected.pitch(), nextTick));
        return true;
    }

    private static void updateHover(Vec3 rayOrigin, Vec3 rayDir, Vec3 stageOrigin, StageDirectorSpec.Segment segment) {
        StageDirectorSpec.EventSpec selected = ClientDirectorPreview.selectedEvent();
        if (selected != null) {
            Vec3 selWorld = stageOrigin.add(ClientDirectorPreview.effectiveEventPos(selected));
            hoveredAxis = pickAxis(rayOrigin, rayDir, selWorld);
            if (hoveredAxis != null) {
                hoveredEventId = selected.id();
                return;
            }
        } else {
            hoveredAxis = null;
        }
        hoveredEventId = pickEvent(rayOrigin, rayDir, stageOrigin, segment);
    }

    private static void updateDrag(Vec3 rayOrigin, Vec3 rayDir, Vec3 stageOrigin, AABB arenaBounds) {
        if (draggingAxis == null || dragStartEvent == null) {
            return;
        }
        Vec3 startWorld = stageOrigin.add(dragStartEvent.pos());
        Double axisT = projectRayOntoAxis(rayOrigin, rayDir, startWorld, draggingAxis.dir());
        if (axisT == null) {
            return;
        }
        double delta = axisT - dragInitialAxisT;
        double snap = Screen.hasShiftDown() ? 0.1D : 0.5D;
        double snappedDelta = Math.round(delta / snap) * snap;
        Vec3 candidateWorld = startWorld.add(draggingAxis.dir().scale(snappedDelta));
        double pad = 8.0D;
        double clampedX = Mth.clamp(candidateWorld.x, arenaBounds.minX - pad, arenaBounds.maxX + pad);
        double clampedY = Mth.clamp(candidateWorld.y, arenaBounds.minY - pad, arenaBounds.maxY + pad);
        double clampedZ = Mth.clamp(candidateWorld.z, arenaBounds.minZ - pad, arenaBounds.maxZ + pad);
        Vec3 local = new Vec3(clampedX, clampedY, clampedZ).subtract(stageOrigin);
        dragCurrentLocalPos = local;
        ClientDirectorPreview.setLiveDrag(dragStartEvent.id(), local);
    }

    private static void commitOrAbortDrag(boolean commit) {
        StageDirectorSpec.EventSpec start = dragStartEvent;
        String segId = dragSegmentId;
        Vec3 finalPos = dragCurrentLocalPos;
        draggingAxis = null;
        dragStartEvent = null;
        dragSegmentId = null;
        dragCurrentLocalPos = null;
        ClientDirectorPreview.setLiveDrag(null, null);
        if (commit && start != null && segId != null && finalPos != null
                && finalPos.distanceToSqr(start.pos()) > 1e-6D) {
            AuiDirectorHistory.recordUndo(ClientDirectorPreview.spec());
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.updateEventTransform(
                    segId, start.id(), finalPos, start.yaw(), start.pitch(), start.atTick()));
        }
    }

    @Nullable
    private static Axis pickAxis(Vec3 rayOrigin, Vec3 rayDir, Vec3 gizmoOrigin) {
        double scale = gizmoScale(gizmoOrigin, rayOrigin);
        double minT = 0.35D * scale;
        double maxT = 2.25D * scale;
        double pickRadius = 0.19D * scale;
        Axis best = null;
        double bestDist = pickRadius;
        for (Axis axis : Axis.values()) {
            Vec3 segStart = gizmoOrigin.add(axis.dir().scale(minT));
            Vec3 segEnd = gizmoOrigin.add(axis.dir().scale(maxT));
            double dist = rayToSegmentDistance(rayOrigin, rayDir, segStart, segEnd);
            if (dist < bestDist) {
                bestDist = dist;
                best = axis;
            }
        }
        return best;
    }

    @Nullable
    private static String pickEvent(Vec3 rayOrigin, Vec3 rayDir, Vec3 stageOrigin, StageDirectorSpec.Segment segment) {
        String bestId = null;
        double bestAlongRay = Double.POSITIVE_INFINITY;
        for (StageDirectorSpec.EventSpec event : segment.events()) {
            Vec3 center = stageOrigin.add(ClientDirectorPreview.effectiveEventPos(event));
            Vec3 toCenter = center.subtract(rayOrigin);
            double along = toCenter.dot(rayDir);
            if (along < 0.2D || along > 140.0D) {
                continue;
            }
            double baseRadius = (event.role() == StageDirectorSpec.EventSpec.Role.BOSS
                    || event.role() == StageDirectorSpec.EventSpec.Role.OBJECTIVE) ? 0.78D : 0.58D;
            double pickRadius = baseRadius + Math.min(0.65D, along * 0.015D);
            double perpSq = toCenter.lengthSqr() - along * along;
            if (perpSq <= pickRadius * pickRadius && along < bestAlongRay) {
                bestAlongRay = along;
                bestId = event.id();
            }
        }
        return bestId;
    }

    @Nullable
    static Double projectRayOntoAxis(Vec3 rayOrigin, Vec3 rayDir, Vec3 axisOrigin, Vec3 axisDir) {
        double b = rayDir.dot(axisDir);
        double denom = 1.0D - b * b;
        if (Math.abs(b) > 0.96D || denom < 1e-4D) {
            return null;
        }
        Vec3 w0 = rayOrigin.subtract(axisOrigin);
        double d = rayDir.dot(w0);
        double e = axisDir.dot(w0);
        double tRay = (b * e - d) / denom;
        if (tRay <= 0.1D) {
            return null;
        }
        return (e - b * d) / denom;
    }

    private static double rayToSegmentDistance(Vec3 rayOrigin, Vec3 rayDir, Vec3 a, Vec3 b) {
        Vec3 seg = b.subtract(a);
        double segLenSq = seg.lengthSqr();
        if (segLenSq < 1e-8D) {
            return Double.POSITIVE_INFINITY;
        }
        Vec3 w0 = rayOrigin.subtract(a);
        double bDot = rayDir.dot(seg);
        double dDot = rayDir.dot(w0);
        double eDot = seg.dot(w0);
        double denom = segLenSq - bDot * bDot;
        double s = denom < 1e-8D ? 0.0D : Mth.clamp((eDot - bDot * dDot) / denom, 0.0D, 1.0D);
        Vec3 segPoint = a.add(seg.scale(s));
        double t = Math.max(0.1D, segPoint.subtract(rayOrigin).dot(rayDir));
        Vec3 rayPoint = rayOrigin.add(rayDir.scale(t));
        return rayPoint.distanceTo(segPoint);
    }
}
