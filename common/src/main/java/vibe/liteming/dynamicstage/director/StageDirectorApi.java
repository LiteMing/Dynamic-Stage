package vibe.liteming.dynamicstage.director;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

import java.util.UUID;

/**
 * Explicit public Java / KubeJS API for controlling and synchronizing Stage Directors.
 * All methods must be invoked on the server thread.
 */
public final class StageDirectorApi {

    private StageDirectorApi() {
    }

    public static int getApiVersion() {
        return 1;
    }

    /**
     * Marks a director-spawned entity as defeated. External combat systems that defeat mobs
     * without vanilla death (e.g. STG beaten state) should call this explicitly.
     */
    public static boolean markEntityDefeated(Entity entity) {
        if (entity == null || entity.level().isClientSide()) {
            return false;
        }
        return StageDirectorManager.markEntityDefeated(entity.getServer(), entity.getUUID());
    }

    public static boolean markEntityDefeated(MinecraftServer server, UUID entityUuid) {
        return StageDirectorManager.markEntityDefeated(server, entityUuid);
    }

    /**
     * Registers an externally spawned entity (e.g. from a CUE handler) under the active segment
     * so it participates in CLEARED / OBJECTIVE_DEFEATED advancement and automatic cleanup on
     * restart, seek, jump, or stop. {@code role} accepts "mob", "boss", or "objective".
     */
    public static boolean registerTrackedEntity(MinecraftServer server, UUID instanceId,
                                                UUID entityUuid, String eventId, String role) {
        return StageDirectorManager.registerTrackedEntity(server, instanceId, entityUuid, eventId, role);
    }

    /**
     * Appends an external diagnostic event (e.g. MBM music CUE receipt or YH combat fact) to
     * the active or most recent stage run telemetry timeline.
     */
    public static boolean recordTelemetry(UUID instanceId, String kind, String detailJson) {
        return StageDirectorTelemetry.recordExternal(instanceId, kind, detailJson);
    }

    public static boolean sendSignal(MinecraftServer server, UUID instanceId, String signal) {
        return StageDirectorManager.sendSignal(server, instanceId, signal);
    }

    public static boolean jumpToSegment(MinecraftServer server, UUID instanceId, String segmentId) {
        return StageDirectorManager.jumpToSegment(server, instanceId, segmentId);
    }

    public static boolean pause(MinecraftServer server, UUID instanceId) {
        return StageDirectorManager.pause(server, instanceId);
    }

    public static boolean resume(MinecraftServer server, UUID instanceId) {
        return StageDirectorManager.resume(server, instanceId);
    }

    public static boolean restart(MinecraftServer server, UUID instanceId) {
        return StageDirectorManager.restart(server, instanceId);
    }

    public static boolean seek(MinecraftServer server, UUID instanceId, int tick) {
        return StageDirectorManager.seek(server, instanceId, tick);
    }

    public static String getStatusJson(MinecraftServer server, UUID instanceId) {
        return StageDirectorManager.statusJson(server, instanceId);
    }
}
