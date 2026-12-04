package com.example.gharpuztranslator;

/**
 * Progress bookkeeping shared by the background jobs (v1.0).
 *
 * - Weighted stages: each stage owns a slice of 0..100 (for example
 *   extract 10, transcribe 70, translate 15, save 5), so one bar shows
 *   the whole job.
 * - Monotonic: the overall value never moves backwards inside a job.
 * - ETA: computed from the overall rate since the job started, smoothed
 *   so it does not jump around, and only shown once enough progress
 *   exists to make a sensible estimate.
 *
 * Not thread-safe by itself; callers use it from one worker thread or
 * guard it.
 */
public final class ProgressMeter {

    private final float[] weights;
    private final float[] starts;
    private int stage = 0;
    private float overall = 0f;
    private long startMs = System.currentTimeMillis();
    private double smoothedEta = -1;
    private long lastEtaAt = 0;

    /** @param weights relative stage weights (any positive numbers). */
    public ProgressMeter(float... weights) {
        float sum = 0;
        for (float w : weights) {
            sum += Math.max(0f, w);
        }
        if (sum <= 0) {
            sum = 1;
        }
        this.weights = new float[weights.length];
        this.starts = new float[weights.length];
        float acc = 0;
        for (int i = 0; i < weights.length; i++) {
            this.weights[i] = Math.max(0f, weights[i]) * 100f / sum;
            this.starts[i] = acc;
            acc += this.weights[i];
        }
    }

    public synchronized void restart() {
        stage = 0;
        overall = 0f;
        startMs = System.currentTimeMillis();
        smoothedEta = -1;
        lastEtaAt = 0;
    }

    /** Moves to stage {@code index}; overall jumps to the stage start. */
    public synchronized void beginStage(int index) {
        if (index < 0 || index >= weights.length) {
            return;
        }
        stage = index;
        overall = Math.max(overall, starts[index]);
    }

    /**
     * Reports progress inside the current stage (0..1). Values below
     * the last reported one are ignored (monotonic).
     */
    public synchronized void setStageFraction(double fraction) {
        if (Double.isNaN(fraction)) {
            return;
        }
        double f = Math.max(0, Math.min(1, fraction));
        float value = (float) (starts[stage] + weights[stage] * f);
        if (value > overall) {
            overall = Math.min(100f, value);
        }
    }

    /** Marks the current stage complete. */
    public synchronized void completeStage() {
        setStageFraction(1.0);
    }

    /** Overall 0..100 as an int (never decreases). */
    public synchronized int percent() {
        return (int) Math.floor(overall);
    }

    public synchronized float exactPercent() {
        return overall;
    }

    /**
     * Seconds remaining, or -1 while unknown (less than 2% done or
     * less than 3 s elapsed).
     */
    public synchronized long etaSeconds() {
        long now = System.currentTimeMillis();
        double elapsed = (now - startMs) / 1000.0;
        if (overall < 2f || elapsed < 3 || overall >= 100f) {
            return overall >= 100f ? 0 : -1;
        }
        double raw = elapsed * (100.0 - overall) / overall;
        if (smoothedEta < 0) {
            smoothedEta = raw;
        } else {
            // Count the smoothed value down by real time, then blend.
            double dt = (now - lastEtaAt) / 1000.0;
            double decayed = Math.max(0, smoothedEta - dt);
            smoothedEta = decayed * 0.7 + raw * 0.3;
        }
        lastEtaAt = now;
        return Math.round(smoothedEta);
    }

    /** "1:05" style text for an ETA in seconds ("" when unknown). */
    public static String formatEta(long seconds) {
        if (seconds < 0) {
            return "";
        }
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) {
            return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
    }
}
