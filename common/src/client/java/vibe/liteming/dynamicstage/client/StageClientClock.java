package vibe.liteming.dynamicstage.client;

/**
 * Strictly monotonic client tick clock for stage LOD flight playback, Director Studio playhead
 * interpolation, and backdrop transitions.
 *
 * <p>Immune to {@code ClientboundSetTimePacket} resetting {@code ClientLevel.getGameTime()} back
 * to a frozen Overworld timestamp every 20 ticks (1 second).</p>
 */
public final class StageClientClock {

    private static long ticks;

    private StageClientClock() {
    }

    public static void tick(boolean paused) {
        if (!paused) {
            ticks++;
        }
    }

    public static long ticks() {
        return ticks;
    }

    static void resetForTest(long value) {
        ticks = Math.max(0L, value);
    }
}
