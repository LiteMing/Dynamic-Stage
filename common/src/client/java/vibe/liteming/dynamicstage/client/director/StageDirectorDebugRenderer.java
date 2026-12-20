package vibe.liteming.dynamicstage.client.director;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import vibe.liteming.dynamicstage.client.flight.StageFlightController;
import vibe.liteming.dynamicstage.client.flight.StageFlightPose;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.network.StageDirectorStatePacket;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.util.List;

/**
 * In-world 3D visualization for OP editors when Director Preview is enabled.
 *
 * <p>Visual language separation (high contrast in both bright daytime sky and night):
 * <ul>
 *   <li>Entity/event points: solid shaded octahedron crystals with dark edge outlines, floor drop-line
 *       and landing pad, plus a solid tapered facing arrow.</li>
 *   <li>LOD flight preview: warm gold-to-orange solid track ribbon with dark edge rails, direction
 *       chevrons, and a tilting 3D camera-frustum pyramid playhead (with roll-indicating top fin).</li>
 *   <li>Trigger volumes: translucent boxes/planes with crisp outlines.</li>
 * </ul></p>
 */
public final class StageDirectorDebugRenderer {

    private StageDirectorDebugRenderer() {
    }

    public static void render(PoseStack poseStack, Camera camera, float partialTick, Matrix4f projectionMatrix) {
        StudioCameraController.updateProjection(projectionMatrix);
        StageDirectorStatePacket preview = ClientDirectorPreview.current();
        Minecraft mc = Minecraft.getInstance();
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (preview == null || !preview.enabled() || mc.level == null || session == null
                || !StageWorlds.isStageLevel(mc.level)
                || !session.instanceId().equals(preview.instanceId())) {
            return;
        }

        StageDirectorSpec.Segment segment = ClientDirectorPreview.currentSegment();
        if (segment == null) {
            return;
        }
        BlockPos originBlock = session.stageOrigin();
        Vec3 origin = Vec3.atLowerCornerOf(originBlock);
        AABB arenaBounds = session.boundary().bounds(originBlock);
        Vec3 cameraPos = camera.getPosition();
        int displayTick = ClientDirectorPreview.displayTick();
        String selectedId = ClientDirectorPreview.selectedEventId();
        String hoveredId = DirectorGizmoController.hoveredEventId();

        poseStack.pushPose();
        poseStack.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4f matrix = poseStack.last().pose();

        // 1. Trigger boxes and planes
        for (StageDirectorSpec.TriggerSpec trigger : segment.triggers()) {
            if (trigger.kind() == StageDirectorSpec.TriggerSpec.Kind.BOX) {
                AABB box = new AABB(
                        origin.x + trigger.min().x, origin.y + trigger.min().y, origin.z + trigger.min().z,
                        origin.x + trigger.max().x, origin.y + trigger.max().y, origin.z + trigger.max().z);
                drawFilledBox(matrix, box, 0.15F, 0.80F, 0.95F, 0.14F);
                drawBoxOutline(matrix, box, 0.06F, 0.35F, 0.50F, 0.85F);
            } else {
                drawPlane(matrix, arenaBounds, origin, trigger.axis(), trigger.value(),
                        0.95F, 0.72F, 0.12F, 0.16F, 0.90F);
            }
        }

        // 2. Entity / event spawn markers: solid shaded octahedron + dark outline + floor pad + solid facing arrow
        Vec3 selectedWorldPos = null;
        for (StageDirectorSpec.EventSpec event : segment.events()) {
            Vec3 worldPos = origin.add(ClientDirectorPreview.effectiveEventPos(event));
            boolean isSelected = event.id().equals(selectedId);
            boolean isHovered = event.id().equals(hoveredId);
            float alpha = isSelected ? 0.98F : timeFilterAlpha(displayTick, event.atTick(), event.endTick());
            float outlineAlpha = Math.min(1.0F, alpha + 0.12F);
            float[] rgb = colorForEvent(event);
            double radius = (event.role() == StageDirectorSpec.EventSpec.Role.BOSS
                    || event.role() == StageDirectorSpec.EventSpec.Role.OBJECTIVE) ? 0.68D : 0.46D;

            // Solid shaded octahedron crystal
            drawSolidOctahedron(matrix, worldPos, radius, rgb[0], rgb[1], rgb[2], alpha);
            // High-contrast dark outline (or bright gold selection/hover halo)
            if (isSelected) {
                drawOctahedronOutline(matrix, worldPos, radius * 1.16D, 1.0F, 0.95F, 0.25F, 0.98F);
                drawOctahedronOutline(matrix, worldPos, radius * 1.03D, 0.05F, 0.07F, 0.11F, 1.0F);
                selectedWorldPos = worldPos;
            } else if (isHovered) {
                drawOctahedronOutline(matrix, worldPos, radius * 1.12D, 1.0F, 1.0F, 1.0F, 0.95F);
                drawOctahedronOutline(matrix, worldPos, radius * 1.025D, 0.05F, 0.07F, 0.11F, outlineAlpha);
            } else {
                drawOctahedronOutline(matrix, worldPos, radius * 1.025D, 0.05F, 0.07F, 0.11F, outlineAlpha);
            }

            // Drop-line to arena floor + solid landing pad marker
            Vec3 floorPos = new Vec3(worldPos.x, arenaBounds.minY + 0.03D, worldPos.z);
            drawLine(matrix, worldPos.add(0, -radius, 0), floorPos,
                    0.06F, 0.08F, 0.12F, alpha * 0.65F);
            drawFloorPad(matrix, floorPos, radius * 0.55D, rgb[0], rgb[1], rgb[2], alpha * 0.65F);

            // Solid 3D facing cone/arrow pointing in spawn look direction
            Vec3 forward = lookVec(event.yaw(), event.pitch());
            drawFacingArrow(matrix, worldPos.add(forward.scale(radius * 1.15D)), forward,
                    radius * 1.35D, radius * 0.36D, rgb[0], rgb[1], rgb[2], alpha);
        }

        // 2b. Distance-scaled 3D RGB Axis Gizmo on selected event point
        if (selectedWorldPos != null) {
            drawAxisGizmo(matrix, selectedWorldPos, cameraPos);
        }

        // 3. LOD Flight preview: warm gold/orange ribbon track + tilting 3D camera frustum playhead
        renderFlightPreview(matrix, arenaBounds, partialTick);

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        poseStack.popPose();

        // 4. External SPI 3D previews (e.g. YH Shooter trajectories & simulated danmaku) in clean GL state
        StageDirectorPreviewSpi.renderAll(poseStack, camera, partialTick,
                preview.instanceId(), originBlock, segment, displayTick, preview.paused(), selectedId);
    }

    private static void renderFlightPreview(Matrix4f matrix, AABB arenaBounds, float partialTick) {
        List<StageFlightPose> samples = StageFlightController.sampleActivePath(48);
        if (samples.size() < 2) {
            return;
        }
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (StageFlightPose pose : samples) {
            Vec3 p = pose.positionOffset();
            minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y);
            minZ = Math.min(minZ, p.z); maxZ = Math.max(maxZ, p.z);
        }
        double span = Math.max(Math.max(maxX - minX, maxY - minY), Math.max(maxZ - minZ, 1.0D));
        double arenaMinDim = Math.min(Math.min(arenaBounds.getXsize(), arenaBounds.getYsize()), arenaBounds.getZsize());
        double fitSize = Math.max(4.0D, arenaMinDim * 0.55D);
        double scale = Math.min(1.0D, fitSize / span);
        Vec3 pathCenter = new Vec3((minX + maxX) * 0.5D, (minY + maxY) * 0.5D, (minZ + maxZ) * 0.5D);
        Vec3 arenaCenter = new Vec3(
                (arenaBounds.minX + arenaBounds.maxX) * 0.5D,
                arenaBounds.minY + arenaBounds.getYsize() * 0.68D,
                (arenaBounds.minZ + arenaBounds.maxZ) * 0.5D);

        Vec3[] mapped = new Vec3[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            mapped[i] = mapPathPoint(samples.get(i).positionOffset(), pathCenter, arenaCenter, scale);
        }

        // Solid warm gold -> orange track ribbon so it reads clearly in daylight and differs from entity crystals
        double halfWidth = 0.14D;
        BufferBuilder ribbon = Tesselator.getInstance().getBuilder();
        ribbon.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < mapped.length - 1; i++) {
            Vec3 a = mapped[i];
            Vec3 b = mapped[i + 1];
            Vec3 seg = b.subtract(a);
            if (seg.lengthSqr() < 1e-8D) {
                continue;
            }
            Vec3 side = ribbonSide(seg).scale(halfWidth);
            float t = i / (float) (mapped.length - 1);
            float r = 1.0F;
            float g = 0.86F - 0.42F * t;
            float bl = 0.14F - 0.08F * t;
            emitQuad(ribbon, matrix,
                    a.x - side.x, a.y - side.y, a.z - side.z,
                    a.x + side.x, a.y + side.y, a.z + side.z,
                    b.x + side.x, b.y + side.y, b.z + side.z,
                    b.x - side.x, b.y - side.y, b.z - side.z,
                    r, g, bl, 0.78F);
        }
        BufferUploader.drawWithShader(ribbon.end());

        // Dark charcoal edge rails framing the ribbon for sharp daytime visibility
        BufferBuilder rails = Tesselator.getInstance().getBuilder();
        rails.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < mapped.length - 1; i++) {
            Vec3 a = mapped[i];
            Vec3 b = mapped[i + 1];
            Vec3 seg = b.subtract(a);
            if (seg.lengthSqr() < 1e-8D) {
                continue;
            }
            Vec3 side = ribbonSide(seg).scale(halfWidth);
            emitLine(rails, matrix, a.add(side), b.add(side), 0.10F, 0.08F, 0.05F, 0.90F);
            emitLine(rails, matrix, a.subtract(side), b.subtract(side), 0.10F, 0.08F, 0.05F, 0.90F);
            // Periodic directional chevron ticks along the flight track
            if (i > 0 && i % 6 == 0) {
                Vec3 dir = seg.normalize();
                Vec3 tip = a.add(dir.scale(0.32D));
                emitLine(rails, matrix, a.add(side.scale(1.6D)), tip, 0.12F, 0.08F, 0.04F, 0.95F);
                emitLine(rails, matrix, a.subtract(side.scale(1.6D)), tip, 0.12F, 0.08F, 0.04F, 0.95F);
            }
        }
        BufferUploader.drawWithShader(rails.end());

        // Playhead: distinct 3D Camera Frustum Pyramid (NOT a diamond!) showing yaw/pitch/roll orientation
        StageFlightPose current = StageFlightController.currentPose(partialTick);
        if (current != null) {
            Vec3 head = mapPathPoint(current.positionOffset(), pathCenter, arenaCenter, scale);
            drawCameraFrustum(matrix, head, current.yaw(), current.pitch(), current.roll());
        }

        // CMDCam keyframe node markers (anchor-relative, matching StageFlightPath 1:1)
        StageDirectorSpec.FlightClip activeClip = ClientDirectorPreview.selectedFlightClip();
        if (activeClip != null && activeClip.flight().kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES
                && activeClip.flight().keyframes() != null) {
            var kfs = activeClip.flight().keyframes().points();
            if (!kfs.isEmpty()) {
                int selIdx = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), kfs.size() - 1);
                for (int i = 0; i < kfs.size(); i++) {
                    var kf = kfs.get(i);
                    Vec3 rel = new Vec3(kf.x(), kf.y(), kf.z());
                    Vec3 node = mapPathPoint(rel, pathCenter, arenaCenter, scale);
                    boolean isSel = (i == selIdx);
                    drawSolidOctahedron(matrix, node, isSel ? 0.42D : 0.28D,
                            isSel ? 0.35F : 1.00F, isSel ? 0.96F : 0.80F, isSel ? 1.00F : 0.22F,
                            isSel ? 0.96F : 0.88F);
                    if (isSel) {
                        drawCameraFrustum(matrix, node,
                                (float) kf.yaw(), (float) kf.pitch(), (float) kf.roll());
                    }
                }
            }
        }
    }

    private static void drawCameraFrustum(Matrix4f matrix, Vec3 apex, float yawDeg, float pitchDeg, float rollDeg) {
        Vec3 forward = lookVec(yawDeg, pitchDeg).normalize();
        Vec3 worldUp = Math.abs(forward.y) > 0.95D ? new Vec3(0, 0, 1) : new Vec3(0, 1, 0);
        Vec3 right0 = forward.cross(worldUp).normalize();
        Vec3 up0 = right0.cross(forward).normalize();

        double rollRad = Math.toRadians(rollDeg);
        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        Vec3 right = right0.scale(cosR).add(up0.scale(sinR));
        Vec3 up = up0.scale(cosR).subtract(right0.scale(sinR));

        double depth = 1.35D;
        double halfW = 0.62D;
        double halfH = 0.38D;
        Vec3 center = apex.add(forward.scale(depth));
        Vec3 tl = center.subtract(right.scale(halfW)).add(up.scale(halfH));
        Vec3 tr = center.add(right.scale(halfW)).add(up.scale(halfH));
        Vec3 br = center.add(right.scale(halfW)).subtract(up.scale(halfH));
        Vec3 bl = center.subtract(right.scale(halfW)).subtract(up.scale(halfH));

        // Translucent warm-gold frustum faces + bright top "UP" fin to make roll banking obvious
        BufferBuilder faces = Tesselator.getInstance().getBuilder();
        faces.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        emitTriangle(faces, matrix, apex, tl, tr, 1.0F, 0.92F, 0.25F, 0.65F);
        emitTriangle(faces, matrix, apex, tr, br, 0.96F, 0.72F, 0.14F, 0.55F);
        emitTriangle(faces, matrix, apex, br, bl, 0.85F, 0.55F, 0.10F, 0.55F);
        emitTriangle(faces, matrix, apex, bl, tl, 0.96F, 0.72F, 0.14F, 0.55F);
        // Upward roll-fin triangle sitting above top edge of lens frame
        Vec3 finLeft = tl.lerp(tr, 0.28D);
        Vec3 finRight = tl.lerp(tr, 0.72D);
        Vec3 finTip = tl.lerp(tr, 0.50D).add(up.scale(0.32D));
        emitTriangle(faces, matrix, finLeft, finRight, finTip, 1.0F, 0.98F, 0.55F, 0.92F);
        BufferUploader.drawWithShader(faces.end());

        // Crisp dark camera wireframe
        BufferBuilder lines = Tesselator.getInstance().getBuilder();
        lines.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        float or = 0.05F, og = 0.05F, ob = 0.07F, oa = 0.96F;
        emitLine(lines, matrix, apex, tl, or, og, ob, oa);
        emitLine(lines, matrix, apex, tr, or, og, ob, oa);
        emitLine(lines, matrix, apex, br, or, og, ob, oa);
        emitLine(lines, matrix, apex, bl, or, og, ob, oa);
        emitLine(lines, matrix, tl, tr, or, og, ob, oa);
        emitLine(lines, matrix, tr, br, or, og, ob, oa);
        emitLine(lines, matrix, br, bl, or, og, ob, oa);
        emitLine(lines, matrix, bl, tl, or, og, ob, oa);
        emitLine(lines, matrix, finLeft, finTip, or, og, ob, oa);
        emitLine(lines, matrix, finRight, finTip, or, og, ob, oa);
        BufferUploader.drawWithShader(lines.end());
    }

    private static Vec3 ribbonSide(Vec3 seg) {
        Vec3 dir = seg.normalize();
        Vec3 up = Math.abs(dir.y) > 0.92D ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        return dir.cross(up).normalize();
    }

    private static Vec3 mapPathPoint(Vec3 point, Vec3 pathCenter, Vec3 arenaCenter, double scale) {
        return arenaCenter.add(point.subtract(pathCenter).scale(scale));
    }

    private static float timeFilterAlpha(int displayTick, int atTick, int endTick) {
        if (displayTick >= atTick - 10 && displayTick <= endTick + 40) {
            return 0.94F; // Active window: solid & bold
        }
        if (displayTick < atTick) {
            return 0.68F; // Upcoming: clearly readable solid
        }
        return 0.34F; // Past: muted ghost
    }

    private static void drawAxisGizmo(Matrix4f matrix, Vec3 origin, Vec3 cameraPos) {
        double scale = DirectorGizmoController.gizmoScale(origin, cameraPos);
        double shaftStart = 0.35D * scale;
        double shaftEnd = 1.85D * scale;
        double tipLen = 0.42D * scale;
        double tipHalf = 0.15D * scale;
        double barHalf = 0.045D * scale;
        DirectorGizmoController.Axis active = DirectorGizmoController.draggingAxis() != null
                ? DirectorGizmoController.draggingAxis() : DirectorGizmoController.hoveredAxis();

        drawSingleAxis(matrix, origin, DirectorGizmoController.Axis.X, shaftStart, shaftEnd, tipLen, tipHalf, barHalf,
                active == DirectorGizmoController.Axis.X, 0.98F, 0.22F, 0.24F);
        drawSingleAxis(matrix, origin, DirectorGizmoController.Axis.Y, shaftStart, shaftEnd, tipLen, tipHalf, barHalf,
                active == DirectorGizmoController.Axis.Y, 0.20F, 0.94F, 0.34F);
        drawSingleAxis(matrix, origin, DirectorGizmoController.Axis.Z, shaftStart, shaftEnd, tipLen, tipHalf, barHalf,
                active == DirectorGizmoController.Axis.Z, 0.24F, 0.56F, 1.0F);
    }

    private static void drawSingleAxis(Matrix4f matrix, Vec3 origin, DirectorGizmoController.Axis axis,
                                       double start, double end, double tipLen, double tipHalf, double barHalf,
                                       boolean highlighted, float r, float g, float b) {
        float cr = highlighted ? 1.0F : r;
        float cg = highlighted ? 0.96F : g;
        float cb = highlighted ? 0.25F : b;
        Vec3 dir = axis.dir();
        Vec3 upRef = Math.abs(dir.y) > 0.9D ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 s1 = dir.cross(upRef).normalize().scale(barHalf);
        Vec3 s2 = s1.cross(dir).normalize().scale(barHalf);
        Vec3 a = origin.add(dir.scale(start));
        Vec3 bPos = origin.add(dir.scale(end));

        // Solid cross-ribbon shaft so it's thick and visible from any angle
        BufferBuilder quads = Tesselator.getInstance().getBuilder();
        quads.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        emitQuad(quads, matrix,
                a.x - s1.x, a.y - s1.y, a.z - s1.z,
                a.x + s1.x, a.y + s1.y, a.z + s1.z,
                bPos.x + s1.x, bPos.y + s1.y, bPos.z + s1.z,
                bPos.x - s1.x, bPos.y - s1.y, bPos.z - s1.z,
                cr, cg, cb, 0.95F);
        emitQuad(quads, matrix,
                a.x - s2.x, a.y - s2.y, a.z - s2.z,
                a.x + s2.x, a.y + s2.y, a.z + s2.z,
                bPos.x + s2.x, bPos.y + s2.y, bPos.z + s2.z,
                bPos.x - s2.x, bPos.y - s2.y, bPos.z - s2.z,
                cr, cg, cb, 0.95F);
        BufferUploader.drawWithShader(quads.end());

        // Solid arrowhead cone + dark outline
        drawFacingArrow(matrix, bPos, dir, tipLen, tipHalf, cr, cg, cb, 0.98F);
    }

    private static float[] colorForEvent(StageDirectorSpec.EventSpec event) {
        return switch (event.kind()) {
            case CUE -> new float[]{0.72F, 0.25F, 1.0F};
            case COMMAND -> new float[]{0.14F, 0.86F, 0.38F};
            case SPAWN_ENTITY -> switch (event.role()) {
                case MOB -> new float[]{0.10F, 0.66F, 1.0F};
                case BOSS -> new float[]{1.0F, 0.16F, 0.24F};
                case OBJECTIVE -> new float[]{1.0F, 0.36F, 0.12F};
            };
        };
    }

    private static Vec3 lookVec(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitch);
        return new Vec3(-Math.sin(yaw) * cosPitch, -Math.sin(pitch), Math.cos(yaw) * cosPitch);
    }

    private static void drawSolidOctahedron(Matrix4f matrix, Vec3 center, double r,
                                            float red, float green, float blue, float alpha) {
        Vec3 top = center.add(0, r, 0);
        Vec3 bottom = center.add(0, -r, 0);
        Vec3[] ring = {
                center.add(r, 0, 0),
                center.add(0, 0, r),
                center.add(-r, 0, 0),
                center.add(0, 0, -r)
        };
        float[] topShade = {1.05F, 0.95F, 0.88F, 0.98F};
        float[] botShade = {0.72F, 0.64F, 0.58F, 0.68F};

        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 4; i++) {
            Vec3 cur = ring[i];
            Vec3 next = ring[(i + 1) % 4];
            float ts = topShade[i];
            float bs = botShade[i];
            emitTriangle(builder, matrix, top, cur, next,
                    clampColor(red * ts), clampColor(green * ts), clampColor(blue * ts), alpha);
            emitTriangle(builder, matrix, bottom, next, cur,
                    clampColor(red * bs), clampColor(green * bs), clampColor(blue * bs), alpha);
        }
        BufferUploader.drawWithShader(builder.end());
    }

    private static void drawOctahedronOutline(Matrix4f matrix, Vec3 center, double r,
                                              float red, float green, float blue, float alpha) {
        Vec3 top = center.add(0, r, 0);
        Vec3 bottom = center.add(0, -r, 0);
        Vec3[] ring = {
                center.add(r, 0, 0),
                center.add(0, 0, r),
                center.add(-r, 0, 0),
                center.add(0, 0, -r)
        };
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 4; i++) {
            Vec3 cur = ring[i];
            Vec3 next = ring[(i + 1) % 4];
            emitLine(builder, matrix, top, cur, red, green, blue, alpha);
            emitLine(builder, matrix, bottom, cur, red, green, blue, alpha);
            emitLine(builder, matrix, cur, next, red, green, blue, alpha);
        }
        BufferUploader.drawWithShader(builder.end());
    }

    private static void drawFacingArrow(Matrix4f matrix, Vec3 base, Vec3 forward,
                                        double length, double halfBase,
                                        float red, float green, float blue, float alpha) {
        Vec3 dir = forward.normalize();
        Vec3 upRef = Math.abs(dir.y) > 0.92D ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 right = dir.cross(upRef).normalize().scale(halfBase);
        Vec3 up = right.cross(dir).normalize().scale(halfBase);
        Vec3 tip = base.add(dir.scale(length));
        Vec3[] corners = {
                base.add(right),
                base.add(up),
                base.subtract(right),
                base.subtract(up)
        };

        BufferBuilder tris = Tesselator.getInstance().getBuilder();
        tris.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 4; i++) {
            float shade = (i % 2 == 0) ? 1.0F : 0.78F;
            emitTriangle(tris, matrix, tip, corners[i], corners[(i + 1) % 4],
                    clampColor(red * shade), clampColor(green * shade), clampColor(blue * shade), alpha);
        }
        BufferUploader.drawWithShader(tris.end());

        BufferBuilder lines = Tesselator.getInstance().getBuilder();
        lines.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 4; i++) {
            emitLine(lines, matrix, tip, corners[i], 0.05F, 0.07F, 0.11F, Math.min(1.0F, alpha + 0.1F));
            emitLine(lines, matrix, corners[i], corners[(i + 1) % 4], 0.05F, 0.07F, 0.11F, Math.min(1.0F, alpha + 0.1F));
        }
        BufferUploader.drawWithShader(lines.end());
    }

    private static void drawFloorPad(Matrix4f matrix, Vec3 center, double r,
                                     float red, float green, float blue, float alpha) {
        BufferBuilder quads = Tesselator.getInstance().getBuilder();
        quads.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        emitQuad(quads, matrix,
                center.x - r, center.y, center.z - r,
                center.x + r, center.y, center.z - r,
                center.x + r, center.y, center.z + r,
                center.x - r, center.y, center.z + r,
                red, green, blue, alpha);
        BufferUploader.drawWithShader(quads.end());
    }

    private static void drawLine(Matrix4f matrix, Vec3 a, Vec3 b, float r, float g, float bl, float alpha) {
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        builder.vertex(matrix, (float) a.x, (float) a.y, (float) a.z).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) b.x, (float) b.y, (float) b.z).color(r, g, bl, alpha).endVertex();
        BufferUploader.drawWithShader(builder.end());
    }

    private static void drawBoxOutline(Matrix4f matrix, AABB b, float r, float g, float bl, float alpha) {
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        Vec3 p000 = new Vec3(b.minX, b.minY, b.minZ);
        Vec3 p100 = new Vec3(b.maxX, b.minY, b.minZ);
        Vec3 p010 = new Vec3(b.minX, b.maxY, b.minZ);
        Vec3 p110 = new Vec3(b.maxX, b.maxY, b.minZ);
        Vec3 p001 = new Vec3(b.minX, b.minY, b.maxZ);
        Vec3 p101 = new Vec3(b.maxX, b.minY, b.maxZ);
        Vec3 p011 = new Vec3(b.minX, b.maxY, b.maxZ);
        Vec3 p111 = new Vec3(b.maxX, b.maxY, b.maxZ);
        emitLine(builder, matrix, p000, p100, r, g, bl, alpha);
        emitLine(builder, matrix, p100, p101, r, g, bl, alpha);
        emitLine(builder, matrix, p101, p001, r, g, bl, alpha);
        emitLine(builder, matrix, p001, p000, r, g, bl, alpha);
        emitLine(builder, matrix, p010, p110, r, g, bl, alpha);
        emitLine(builder, matrix, p110, p111, r, g, bl, alpha);
        emitLine(builder, matrix, p111, p011, r, g, bl, alpha);
        emitLine(builder, matrix, p011, p010, r, g, bl, alpha);
        emitLine(builder, matrix, p000, p010, r, g, bl, alpha);
        emitLine(builder, matrix, p100, p110, r, g, bl, alpha);
        emitLine(builder, matrix, p101, p111, r, g, bl, alpha);
        emitLine(builder, matrix, p001, p011, r, g, bl, alpha);
        BufferUploader.drawWithShader(builder.end());
    }

    private static void drawFilledBox(Matrix4f matrix, AABB b, float r, float g, float bl, float alpha) {
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        emitQuad(builder, matrix, b.minX, b.minY, b.minZ, b.maxX, b.minY, b.minZ,
                b.maxX, b.minY, b.maxZ, b.minX, b.minY, b.maxZ, r, g, bl, alpha);
        emitQuad(builder, matrix, b.minX, b.maxY, b.minZ, b.maxX, b.maxY, b.minZ,
                b.maxX, b.maxY, b.maxZ, b.minX, b.maxY, b.maxZ, r, g, bl, alpha);
        emitQuad(builder, matrix, b.minX, b.minY, b.minZ, b.maxX, b.minY, b.minZ,
                b.maxX, b.maxY, b.minZ, b.minX, b.maxY, b.minZ, r, g, bl, alpha);
        emitQuad(builder, matrix, b.minX, b.minY, b.maxZ, b.maxX, b.minY, b.maxZ,
                b.maxX, b.maxY, b.maxZ, b.minX, b.maxY, b.maxZ, r, g, bl, alpha);
        emitQuad(builder, matrix, b.minX, b.minY, b.minZ, b.minX, b.minY, b.maxZ,
                b.minX, b.maxY, b.maxZ, b.minX, b.maxY, b.minZ, r, g, bl, alpha);
        emitQuad(builder, matrix, b.maxX, b.minY, b.minZ, b.maxX, b.minY, b.maxZ,
                b.maxX, b.maxY, b.maxZ, b.maxX, b.maxY, b.minZ, r, g, bl, alpha);
        BufferUploader.drawWithShader(builder.end());
    }

    private static void drawPlane(Matrix4f matrix, AABB arena, Vec3 origin, String axis, double localValue,
                                  float r, float g, float bl, float fillAlpha, float lineAlpha) {
        BufferBuilder quads = Tesselator.getInstance().getBuilder();
        quads.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        BufferBuilder lines = Tesselator.getInstance().getBuilder();
        double x0 = arena.minX, x1 = arena.maxX, y0 = arena.minY, y1 = arena.maxY, z0 = arena.minZ, z1 = arena.maxZ;
        if ("x".equals(axis)) {
            double x = origin.x + localValue;
            emitQuad(quads, matrix, x, y0, z0, x, y1, z0, x, y1, z1, x, y0, z1, r, g, bl, fillAlpha);
            BufferUploader.drawWithShader(quads.end());
            lines.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
            emitLine(lines, matrix, new Vec3(x, y0, z0), new Vec3(x, y1, z0), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x, y1, z0), new Vec3(x, y1, z1), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x, y1, z1), new Vec3(x, y0, z1), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x, y0, z1), new Vec3(x, y0, z0), r, g, bl, lineAlpha);
            BufferUploader.drawWithShader(lines.end());
        } else if ("y".equals(axis)) {
            double y = origin.y + localValue;
            emitQuad(quads, matrix, x0, y, z0, x1, y, z0, x1, y, z1, x0, y, z1, r, g, bl, fillAlpha);
            BufferUploader.drawWithShader(quads.end());
            lines.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
            emitLine(lines, matrix, new Vec3(x0, y, z0), new Vec3(x1, y, z0), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x1, y, z0), new Vec3(x1, y, z1), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x1, y, z1), new Vec3(x0, y, z1), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x0, y, z1), new Vec3(x0, y, z0), r, g, bl, lineAlpha);
            BufferUploader.drawWithShader(lines.end());
        } else {
            double z = origin.z + localValue;
            emitQuad(quads, matrix, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, r, g, bl, fillAlpha);
            BufferUploader.drawWithShader(quads.end());
            lines.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
            emitLine(lines, matrix, new Vec3(x0, y0, z), new Vec3(x1, y0, z), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x1, y0, z), new Vec3(x1, y1, z), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x1, y1, z), new Vec3(x0, y1, z), r, g, bl, lineAlpha);
            emitLine(lines, matrix, new Vec3(x0, y1, z), new Vec3(x0, y0, z), r, g, bl, lineAlpha);
            BufferUploader.drawWithShader(lines.end());
        }
    }

    private static float clampColor(float v) {
        return Math.max(0.0F, Math.min(1.0F, v));
    }

    private static void emitLine(BufferBuilder builder, Matrix4f matrix, Vec3 a, Vec3 b,
                                 float r, float g, float bl, float alpha) {
        builder.vertex(matrix, (float) a.x, (float) a.y, (float) a.z).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) b.x, (float) b.y, (float) b.z).color(r, g, bl, alpha).endVertex();
    }

    private static void emitTriangle(BufferBuilder builder, Matrix4f matrix, Vec3 a, Vec3 b, Vec3 c,
                                     float r, float g, float bl, float alpha) {
        builder.vertex(matrix, (float) a.x, (float) a.y, (float) a.z).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) b.x, (float) b.y, (float) b.z).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) c.x, (float) c.y, (float) c.z).color(r, g, bl, alpha).endVertex();
    }

    private static void emitQuad(BufferBuilder builder, Matrix4f matrix,
                                 double x0, double y0, double z0, double x1, double y1, double z1,
                                 double x2, double y2, double z2, double x3, double y3, double z3,
                                 float r, float g, float bl, float alpha) {
        builder.vertex(matrix, (float) x0, (float) y0, (float) z0).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) x1, (float) y1, (float) z1).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) x2, (float) y2, (float) z2).color(r, g, bl, alpha).endVertex();
        builder.vertex(matrix, (float) x3, (float) y3, (float) z3).color(r, g, bl, alpha).endVertex();
    }
}
