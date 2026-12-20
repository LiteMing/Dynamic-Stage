package vibe.liteming.dynamicstage.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import vibe.liteming.dynamicstage.stage.StageClientScene;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Bounded S2C snapshot for OP editors who enabled 3D preview or opened the AUI Director Studio.
 * Carries the full GZIP-compressed canonical StageDirectorSpec JSON plus live playback and scene
 * metadata as a single source of truth (sent only on state transitions/edits, never 20Hz).
 */
public record StageDirectorStatePacket(
        boolean enabled,
        UUID instanceId,
        String stageId,
        String segmentId,
        int segmentTick,
        long serverGameTime,
        boolean paused,
        boolean running,
        String directorJson,
        ResourceLocation lodPackId,
        BlockPos lodAnchor,
        float lodBlurRadius,
        StageClientScene.SkyMode skyMode,
        long dayTime,
        List<String> libraryFlights,
        float lodMovementScale,
        int boundaryWidth,
        int boundaryDepth,
        int boundaryHeight,
        int boundaryColor,
        boolean boundaryBarrier,
        boolean confineEntities
) {
    public static final int MAX_COMPRESSED_BYTES = 28 * 1024;
    public static final int MAX_UNCOMPRESSED_BYTES = 256 * 1024;
    public static final int MAX_LIBRARY_FLIGHTS = 128;

    public StageDirectorStatePacket(
            boolean enabled,
            UUID instanceId,
            String stageId,
            String segmentId,
            int segmentTick,
            long serverGameTime,
            boolean paused,
            boolean running,
            String directorJson,
            ResourceLocation lodPackId,
            BlockPos lodAnchor,
            float lodBlurRadius,
            StageClientScene.SkyMode skyMode,
            long dayTime,
            List<String> libraryFlights
    ) {
        this(enabled, instanceId, stageId, segmentId, segmentTick, serverGameTime, paused, running,
                directorJson, lodPackId, lodAnchor, lodBlurRadius, skyMode, dayTime, libraryFlights,
                1.0F, 60, 60, 18, -1, true, true);
    }

    public StageDirectorStatePacket {
        if (instanceId == null) instanceId = new UUID(0L, 0L);
        stageId = stageId == null ? "" : stageId;
        segmentId = segmentId == null ? "" : segmentId;
        directorJson = directorJson == null ? "" : directorJson;
        if (lodPackId == null) lodPackId = new ResourceLocation("dynamicstage", "none");
        if (lodAnchor == null) lodAnchor = BlockPos.ZERO;
        if (skyMode == null) skyMode = StageClientScene.SkyMode.OVERWORLD;
        if (libraryFlights == null) libraryFlights = List.of();
        if (libraryFlights.size() > MAX_LIBRARY_FLIGHTS) {
            libraryFlights = libraryFlights.subList(0, MAX_LIBRARY_FLIGHTS);
        }
        libraryFlights = List.copyOf(libraryFlights);
        if (!Float.isFinite(lodMovementScale)) {
            lodMovementScale = 1.0F;
        }
        lodMovementScale = Math.max(StageClientScene.MIN_LOD_MOVEMENT_SCALE,
                Math.min(StageClientScene.MAX_LOD_MOVEMENT_SCALE, lodMovementScale));
    }

    public static StageDirectorStatePacket disabled() {
        return new StageDirectorStatePacket(false, new UUID(0L, 0L), "", "", 0, 0L,
                false, false, "", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                0.0F, StageClientScene.SkyMode.OVERWORLD, 6000L, List.of(), 1.0F, 60, 60, 18, -1, true, true);
    }

    public static void encode(StageDirectorStatePacket packet, FriendlyByteBuf buf) {
        buf.writeBoolean(packet.enabled);
        if (!packet.enabled) {
            return;
        }
        buf.writeUUID(packet.instanceId);
        buf.writeUtf(packet.stageId, 128);
        buf.writeUtf(packet.segmentId, 64);
        buf.writeVarInt(packet.segmentTick);
        buf.writeLong(packet.serverGameTime);
        buf.writeBoolean(packet.paused);
        buf.writeBoolean(packet.running);
        buf.writeByteArray(compressBounded(packet.directorJson));
        buf.writeResourceLocation(packet.lodPackId);
        buf.writeBlockPos(packet.lodAnchor);
        buf.writeFloat(packet.lodBlurRadius);
        buf.writeEnum(packet.skyMode);
        buf.writeLong(packet.dayTime);
        buf.writeVarInt(packet.libraryFlights.size());
        for (String flight : packet.libraryFlights) {
            buf.writeUtf(flight, 64);
        }
        buf.writeFloat(packet.lodMovementScale);
        buf.writeVarInt(packet.boundaryWidth);
        buf.writeVarInt(packet.boundaryDepth);
        buf.writeVarInt(packet.boundaryHeight);
        buf.writeInt(packet.boundaryColor);
        buf.writeBoolean(packet.boundaryBarrier);
        buf.writeBoolean(packet.confineEntities);
    }

    public static StageDirectorStatePacket decode(FriendlyByteBuf buf) {
        boolean enabled = buf.readBoolean();
        if (!enabled) {
            return disabled();
        }
        UUID instanceId = buf.readUUID();
        String stageId = buf.readUtf(128);
        String segmentId = buf.readUtf(64);
        int segmentTick = buf.readVarInt();
        long serverGameTime = buf.readLong();
        boolean paused = buf.readBoolean();
        boolean running = buf.readBoolean();
        String directorJson = decompressBounded(buf.readByteArray(MAX_COMPRESSED_BYTES));
        ResourceLocation lodPackId = buf.readResourceLocation();
        BlockPos lodAnchor = buf.readBlockPos();
        float lodBlurRadius = buf.readFloat();
        StageClientScene.SkyMode skyMode = buf.readEnum(StageClientScene.SkyMode.class);
        long dayTime = buf.readLong();
        int flightCount = buf.readVarInt();
        if (flightCount < 0 || flightCount > MAX_LIBRARY_FLIGHTS) {
            throw new IllegalArgumentException("Invalid library flight count: " + flightCount);
        }
        List<String> flights = new ArrayList<>(flightCount);
        for (int i = 0; i < flightCount; i++) {
            flights.add(buf.readUtf(64));
        }
        float movementScale = buf.readFloat();
        int bdW = buf.readVarInt();
        int bdD = buf.readVarInt();
        int bdH = buf.readVarInt();
        int bdColor = buf.readInt();
        boolean bdBarrier = buf.readBoolean();
        boolean confine = buf.readBoolean();
        return new StageDirectorStatePacket(true, instanceId, stageId, segmentId, segmentTick,
                serverGameTime, paused, running, directorJson, lodPackId, lodAnchor,
                lodBlurRadius, skyMode, dayTime, flights, movementScale,
                bdW, bdD, bdH, bdColor, bdBarrier, confine);
    }

    public static byte[] compressBounded(String text) {
        if (text == null || text.isEmpty()) {
            return new byte[0];
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length > MAX_UNCOMPRESSED_BYTES) {
            throw new IllegalArgumentException("Director JSON exceeds uncompressed limit (" + raw.length + " bytes)");
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
            gzip.finish();
            byte[] compressed = out.toByteArray();
            if (compressed.length > MAX_COMPRESSED_BYTES) {
                throw new IllegalArgumentException("Compressed director JSON exceeds wire limit ("
                        + compressed.length + " bytes)");
            }
            return compressed;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to compress director JSON", e);
        }
    }

    public static String decompressBounded(byte[] compressed) {
        if (compressed == null || compressed.length == 0) {
            return "";
        }
        if (compressed.length > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("Compressed director JSON exceeds wire limit");
        }
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                total += read;
                if (total > MAX_UNCOMPRESSED_BYTES) {
                    throw new IllegalArgumentException("Decompressed director JSON exceeds maximum size");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("Malformed compressed director JSON", e);
        }
    }
}
