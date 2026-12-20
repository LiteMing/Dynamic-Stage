package vibe.liteming.dynamicstage.network;

import net.minecraft.network.FriendlyByteBuf;
import vibe.liteming.dynamicstage.flight.StageFlightCodec;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageClientScene;


/** S2C authorized CMDCam scene and server monotonic playback epoch. */
public record StageFlightPacket(String stageId, String flightHash, long startGameTime,
                                long durationMillis, byte[] sceneJson,
                                StageClientScene.Transition transition, int transitionTicks,
                                long serverNow) {

    public StageFlightPacket(String stageId, String flightHash, long startGameTime,
                             long durationMillis, byte[] sceneJson) {
        this(stageId, flightHash, startGameTime, durationMillis, sceneJson,
                StageClientScene.Transition.INSTANT, 0, startGameTime);
    }

    public StageFlightPacket(String stageId, String flightHash, long startGameTime,
                             long durationMillis, byte[] sceneJson,
                             StageClientScene.Transition transition, int transitionTicks) {
        this(stageId, flightHash, startGameTime, durationMillis, sceneJson,
                transition, transitionTicks, startGameTime);
    }

    public StageFlightPacket {
        sceneJson = sceneJson.clone();
        if (transition == null || transitionTicks < 0 || transitionTicks > StageClientScene.MAX_TRANSITION_TICKS
                || (transition == StageClientScene.Transition.INSTANT && transitionTicks != 0)) {
            throw new IllegalArgumentException("Invalid flight transition");
        }
    }

    public static StageFlightPacket active(StageSession session, byte[] sceneJson, long serverNow) {
        return new StageFlightPacket(session.stageId(), session.flightHash(), session.flightStartGameTime(),
                session.flightDurationMillis(), sceneJson, StageClientScene.Transition.INSTANT, 0, serverNow);
    }

    public static StageFlightPacket active(StageSession session, byte[] sceneJson,
                                           StageClientScene.Transition transition, int transitionTicks,
                                           long serverNow) {
        return new StageFlightPacket(session.stageId(), session.flightHash(), session.flightStartGameTime(),
                session.flightDurationMillis(), sceneJson, transition, transitionTicks, serverNow);
    }

    public static StageFlightPacket clear(String stageId, StageClientScene.Transition transition, int transitionTicks) {
        return new StageFlightPacket(stageId, "", -1L, 0L, new byte[0], transition, transitionTicks, 0L);
    }

    public boolean active() {
        return !flightHash.isEmpty();
    }

    @Override
    public byte[] sceneJson() {
        return sceneJson.clone();
    }

    public static void encode(StageFlightPacket packet, FriendlyByteBuf buf) {
        buf.writeUtf(packet.stageId, 128);
        buf.writeBoolean(packet.active());
        if (packet.active()) {
            buf.writeUtf(packet.flightHash, 64);
            buf.writeVarLong(packet.startGameTime);
            buf.writeVarLong(packet.durationMillis);
            buf.writeByteArray(packet.sceneJson);
            buf.writeVarLong(packet.serverNow);
        }
        buf.writeEnum(packet.transition);
        buf.writeVarInt(packet.transitionTicks);
    }

    public static StageFlightPacket decode(FriendlyByteBuf buf) {
        String stageId = buf.readUtf(128);
        if (!buf.readBoolean()) {
            return clear(stageId, buf.readEnum(StageClientScene.Transition.class), buf.readVarInt());
        }
        String hash = buf.readUtf(64);
        long start = buf.readVarLong();
        long duration = buf.readVarLong();
        byte[] json = buf.readByteArray(StageFlightCodec.MAX_BYTES);
        long serverNow = buf.readVarLong();
        return new StageFlightPacket(stageId, hash, start, duration, json,
                buf.readEnum(StageClientScene.Transition.class), buf.readVarInt(), serverNow);
    }

}
