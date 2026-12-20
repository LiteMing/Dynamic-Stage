package vibe.liteming.dynamicstage.stage;

import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * Strictly monotonic server tick clock for stage playback, flight epochs, and telemetry.
 *
 * <p>Unlike {@code ServerLevel.getGameTime()} (which in Minecraft 1.20.1 delegates non-overworld
 * dimensions to {@code overworldData.getGameTime()} and can freeze under time-stop mods such as
 * TimeClock while {@code stg_stage} continues ticking), {@link MinecraftServer#getTickCount()}
 * advances strictly by +1 on every server tick.</p>
 */
public final class StageClock {

    private StageClock() {
    }

    public static long serverNow(@Nullable MinecraftServer server) {
        return server == null ? 0L : Integer.toUnsignedLong(server.getTickCount());
    }
}
