package vibe.liteming.dynamicstage.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import vibe.liteming.dynamicstage.stage.StageClientScene;

/**
 * Typed OP-only C2S editing and transport packet for the 3D Gizmo and AUI Director Studio.
 * Uses sealed payload records so each action carries only the fields it actually needs.
 */
public record StageDirectorActionPacket(Payload payload) {

    public enum Action {
        REQUEST_STATE,
        SET_PREVIEW,
        SAVE_DIRECTOR,
        UPDATE_EVENT_TRANSFORM,
        TRANSPORT,
        UPDATE_SCENE,
        UPDATE_BOUNDARY
    }

    public enum TransportOp {
        NONE, START, STOP, PAUSE, RESUME, RESTART, JUMP, SEEK, PLAY_FROM_HERE
    }

    public sealed interface Payload permits
            RequestState, SetPreview, SaveDirector, UpdateEventTransform, Transport, UpdateScene, UpdateBoundary {
        Action action();
    }

    public record RequestState() implements Payload {
        public static final RequestState INSTANCE = new RequestState();
        @Override public Action action() { return Action.REQUEST_STATE; }
    }

    public record SetPreview(boolean enabled) implements Payload {
        @Override public Action action() { return Action.SET_PREVIEW; }
    }

    public record SaveDirector(String directorJson) implements Payload {
        public SaveDirector { directorJson = directorJson == null ? "" : directorJson; }
        @Override public Action action() { return Action.SAVE_DIRECTOR; }
    }

    public record UpdateEventTransform(String segmentId, String eventId, Vec3 pos,
                                       float yaw, float pitch, int tick) implements Payload {
        public UpdateEventTransform {
            segmentId = segmentId == null ? "" : segmentId;
            eventId = eventId == null ? "" : eventId;
            if (pos == null) pos = Vec3.ZERO;
        }
        @Override public Action action() { return Action.UPDATE_EVENT_TRANSFORM; }
    }

    public record Transport(TransportOp op, String segmentId, int tick) implements Payload {
        public Transport {
            if (op == null) op = TransportOp.NONE;
            segmentId = segmentId == null ? "" : segmentId;
        }
        @Override public Action action() { return Action.TRANSPORT; }
    }

    public record UpdateScene(BlockPos lodAnchor, float lodBlurRadius, StageClientScene.SkyMode skyMode,
                              long dayTime, float lodMovementScale) implements Payload {
        public UpdateScene {
            if (lodAnchor == null) lodAnchor = BlockPos.ZERO;
            if (skyMode == null) skyMode = StageClientScene.SkyMode.OVERWORLD;
        }
        @Override public Action action() { return Action.UPDATE_SCENE; }
    }

    public record UpdateBoundary(int width, int depth, int height, int color,
                                 boolean boundaryBarrier, boolean confineEntities) implements Payload {
        @Override public Action action() { return Action.UPDATE_BOUNDARY; }
    }

    public StageDirectorActionPacket {
        if (payload == null) throw new IllegalArgumentException("Payload cannot be null");
    }

    public Action action() {
        return payload.action();
    }

    public static StageDirectorActionPacket requestState() {
        return new StageDirectorActionPacket(RequestState.INSTANCE);
    }

    public static StageDirectorActionPacket setPreview(boolean enabled) {
        return new StageDirectorActionPacket(new SetPreview(enabled));
    }

    public static StageDirectorActionPacket saveDirector(String directorJson) {
        return new StageDirectorActionPacket(new SaveDirector(directorJson));
    }

    public static StageDirectorActionPacket updateEventTransform(String segmentId, String eventId,
                                                                 Vec3 pos, float yaw, float pitch, int atTick) {
        return new StageDirectorActionPacket(new UpdateEventTransform(segmentId, eventId, pos, yaw, pitch, atTick));
    }

    public static StageDirectorActionPacket transport(TransportOp op, String segmentId, int tick) {
        return new StageDirectorActionPacket(new Transport(op, segmentId, tick));
    }

    public static StageDirectorActionPacket updateScene(BlockPos anchor, float blurRadius,
                                                        StageClientScene.SkyMode skyMode, long dayTime) {
        return updateScene(anchor, blurRadius, skyMode, dayTime, -1.0F);
    }

    public static StageDirectorActionPacket updateScene(BlockPos anchor, float blurRadius,
                                                        StageClientScene.SkyMode skyMode, long dayTime,
                                                        float lodMovementScale) {
        return new StageDirectorActionPacket(new UpdateScene(anchor, blurRadius, skyMode, dayTime, lodMovementScale));
    }

    public static StageDirectorActionPacket updateBoundary(int width, int depth, int height, int color,
                                                           boolean boundaryBarrier, boolean confineEntities) {
        return new StageDirectorActionPacket(new UpdateBoundary(width, depth, height, color, boundaryBarrier, confineEntities));
    }

    public static void encode(StageDirectorActionPacket packet, FriendlyByteBuf buf) {
        Payload p = packet.payload;
        buf.writeEnum(p.action());
        if (p instanceof RequestState) {
            return;
        }
        if (p instanceof SetPreview sp) {
            buf.writeBoolean(sp.enabled());
        } else if (p instanceof SaveDirector sd) {
            buf.writeByteArray(StageDirectorStatePacket.compressBounded(sd.directorJson()));
        } else if (p instanceof UpdateEventTransform uet) {
            buf.writeUtf(uet.segmentId(), 64);
            buf.writeUtf(uet.eventId(), 64);
            buf.writeDouble(uet.pos().x);
            buf.writeDouble(uet.pos().y);
            buf.writeDouble(uet.pos().z);
            buf.writeFloat(uet.yaw());
            buf.writeFloat(uet.pitch());
            buf.writeVarInt(uet.tick());
        } else if (p instanceof Transport tr) {
            buf.writeEnum(tr.op());
            buf.writeUtf(tr.segmentId(), 64);
            buf.writeVarInt(tr.tick());
        } else if (p instanceof UpdateScene us) {
            buf.writeBlockPos(us.lodAnchor());
            buf.writeFloat(us.lodBlurRadius());
            buf.writeEnum(us.skyMode());
            buf.writeLong(us.dayTime());
            buf.writeFloat(us.lodMovementScale());
        } else if (p instanceof UpdateBoundary ub) {
            buf.writeVarInt(ub.width());
            buf.writeVarInt(ub.depth());
            buf.writeVarInt(ub.height());
            buf.writeInt(ub.color());
            buf.writeBoolean(ub.boundaryBarrier());
            buf.writeBoolean(ub.confineEntities());
        }
    }

    public static StageDirectorActionPacket decode(FriendlyByteBuf buf) {
        Action action = buf.readEnum(Action.class);
        return switch (action) {
            case REQUEST_STATE -> requestState();
            case SET_PREVIEW -> setPreview(buf.readBoolean());
            case SAVE_DIRECTOR -> saveDirector(StageDirectorStatePacket.decompressBounded(
                    buf.readByteArray(StageDirectorStatePacket.MAX_COMPRESSED_BYTES)));
            case UPDATE_EVENT_TRANSFORM -> updateEventTransform(
                    buf.readUtf(64),
                    buf.readUtf(64),
                    new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readVarInt());
            case TRANSPORT -> transport(buf.readEnum(TransportOp.class), buf.readUtf(64), buf.readVarInt());
            case UPDATE_SCENE -> updateScene(
                    buf.readBlockPos(),
                    buf.readFloat(),
                    buf.readEnum(StageClientScene.SkyMode.class),
                    buf.readLong(),
                    buf.readFloat());
            case UPDATE_BOUNDARY -> updateBoundary(
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readInt(),
                    buf.readBoolean(),
                    buf.readBoolean());
        };
    }
}
