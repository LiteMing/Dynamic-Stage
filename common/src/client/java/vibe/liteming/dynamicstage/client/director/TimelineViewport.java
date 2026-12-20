package vibe.liteming.dynamicstage.client.director;

/**
 * Pure, headless zoom & pan viewport model for the Director Studio multi-track timeline.
 *
 * <p>Maps timeline ticks {@code [viewStartTick, viewEndTick]} linearly onto {@code [0%, 100%]}
 * of the track lane width without any fake minimum-width distortion. Supports mouse-anchored
 * zoom, horizontal panning, fit-all reset, and adaptive human-friendly ruler tick intervals.</p>
 */
public final class TimelineViewport {

    public static final int MIN_SPAN_TICKS = 40; // 2.0 seconds minimum window at max zoom
    private static final int[] RULER_STEPS = {
            5, 10, 20, 40, 60, 100, 200, 300, 400, 600, 1200, 2400, 3600, 6000
    };

    private int totalTicks = 600;
    private double viewStartTick = 0.0D;
    private double viewSpanTicks = 600.0D;
    private boolean userZoomed = false;

    public int totalTicks() {
        return totalTicks;
    }

    public double viewStartTick() {
        return viewStartTick;
    }

    public double viewSpanTicks() {
        return viewSpanTicks;
    }

    public double viewEndTick() {
        return viewStartTick + viewSpanTicks;
    }

    public boolean isZoomed() {
        return totalTicks > MIN_SPAN_TICKS && viewSpanTicks < totalTicks - 0.5D;
    }

    public double zoomLevel() {
        if (viewSpanTicks <= 0.0D) return 1.0D;
        return Math.max(1.0D, totalTicks / viewSpanTicks);
    }

    /** Updates total timeline extent; preserves user's zoom window when already zoomed in, or fits all otherwise. */
    public void setTotalTicks(int newTotalTicks) {
        int clampedTotal = Math.max(MIN_SPAN_TICKS, newTotalTicks);
        if (clampedTotal == this.totalTicks) {
            return;
        }
        this.totalTicks = clampedTotal;
        if (!userZoomed) {
            fitAll();
        } else {
            clampWindow();
        }
    }

    public void fitAll() {
        this.viewStartTick = 0.0D;
        this.viewSpanTicks = Math.max(MIN_SPAN_TICKS, totalTicks);
        this.userZoomed = false;
    }

    /**
     * Zooms the viewport around {@code anchorFraction} in {@code [0, 1]} so the tick under the cursor stays fixed.
     * {@code spanFactor < 1.0} zooms IN (narrower window); {@code spanFactor > 1.0} zooms OUT (wider window).
     */
    public void zoomAroundFraction(double anchorFraction, double spanFactor) {
        double frac = Math.max(0.0D, Math.min(1.0D, anchorFraction));
        double anchorTick = viewStartTick + frac * viewSpanTicks;
        double minSpan = Math.min(MIN_SPAN_TICKS, totalTicks);
        double nextSpan = Math.max(minSpan, Math.min(totalTicks, viewSpanTicks * spanFactor));
        if (nextSpan >= totalTicks - 0.5D) {
            fitAll();
            return;
        }
        this.viewSpanTicks = nextSpan;
        this.viewStartTick = anchorTick - frac * nextSpan;
        this.userZoomed = true;
        clampWindow();
    }

    public void panByTicks(double deltaTicks) {
        if (!isZoomed()) return;
        this.viewStartTick += deltaTicks;
        clampWindow();
    }

    /** Sets horizontal pan position from a normalized {@code [0, 1]} scrollbar fraction. */
    public void setPanFraction(double fraction) {
        double maxStart = Math.max(0.0D, totalTicks - viewSpanTicks);
        this.viewStartTick = Math.max(0.0D, Math.min(1.0D, fraction)) * maxStart;
        clampWindow();
    }

    public double panFraction() {
        double maxStart = totalTicks - viewSpanTicks;
        if (maxStart <= 0.5D) return 0.0D;
        return Math.max(0.0D, Math.min(1.0D, viewStartTick / maxStart));
    }

    /** Gently scrolls the window if {@code tick} moves outside the currently visible range. */
    public boolean ensureTickVisible(int tick) {
        if (!isZoomed()) return false;
        double margin = viewSpanTicks * 0.08D;
        if (tick < viewStartTick + margin) {
            viewStartTick = tick - margin;
            clampWindow();
            return true;
        }
        if (tick > viewEndTick() - margin) {
            viewStartTick = tick - viewSpanTicks + margin;
            clampWindow();
            return true;
        }
        return false;
    }

    /** Converts an absolute tick into a percentage {@code [0..100]} inside the current visible window. */
    public double tickToPercent(double tick) {
        if (viewSpanTicks <= 0.0D) return 0.0D;
        return ((tick - viewStartTick) / viewSpanTicks) * 100.0D;
    }

    /** Converts a duration in ticks into its exact proportional width percentage inside the current window. */
    public double spanToPercent(double spanTicks) {
        if (viewSpanTicks <= 0.0D) return 0.0D;
        return (Math.max(0.0D, spanTicks) / viewSpanTicks) * 100.0D;
    }

    /** Converts a pointer fraction {@code [0..1]} across a track lane into an absolute tick clamped to {@code [0, totalTicks]}. */
    public int fractionToTick(double fraction) {
        double raw = viewStartTick + fraction * viewSpanTicks;
        return Math.max(0, Math.min(totalTicks, (int) Math.round(raw)));
    }

    public boolean isRangeVisible(double startTick, double endTick) {
        return endTick >= viewStartTick && startTick <= viewEndTick();
    }

    public boolean isPointVisible(double tick) {
        return tick >= viewStartTick - viewSpanTicks * 0.02D
                && tick <= viewEndTick() + viewSpanTicks * 0.02D;
    }

    /** Selects a clean human-readable ruler tick step targeting roughly {@code targetMarks} divisions. */
    public int chooseRulerStep(int targetMarks) {
        int desired = Math.max(1, (int) Math.ceil(viewSpanTicks / Math.max(2, targetMarks)));
        for (int step : RULER_STEPS) {
            if (step >= desired) {
                return step;
            }
        }
        return RULER_STEPS[RULER_STEPS.length - 1];
    }

    private void clampWindow() {
        double minSpan = Math.min(MIN_SPAN_TICKS, totalTicks);
        this.viewSpanTicks = Math.max(minSpan, Math.min(totalTicks, viewSpanTicks));
        double maxStart = Math.max(0.0D, totalTicks - viewSpanTicks);
        this.viewStartTick = Math.max(0.0D, Math.min(maxStart, viewStartTick));
        if (viewSpanTicks >= totalTicks - 0.5D) {
            this.userZoomed = false;
            this.viewStartTick = 0.0D;
        }
    }
}
