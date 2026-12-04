package com.example.gharpuztranslator;

/**
 * Shared, thread-safe snapshot of the subtitle-attach job state (v6).
 * AttachService writes it; AttachActivity polls it to mirror progress
 * in the UI. Same pattern as PipelineState.
 */
public class AttachState {

    public static final int STAGE_IDLE = 0;
    public static final int STAGE_PROBING = 1;
    public static final int STAGE_RUNNING = 2;
    public static final int STAGE_DONE = 3;
    public static final int STAGE_ERROR = 4;
    public static final int STAGE_CANCELLED = 5;

    public static final AttachState INSTANCE = new AttachState();

    public volatile boolean running = false;
    public volatile int stage = STAGE_IDLE;
    /** 0..100, or -1 for indeterminate. */
    public volatile int progressPct = -1;
    /** Detail such as "42٪" (already localized by the service). */
    public volatile String progressText = "";
    /** Estimated seconds remaining, -1 when unknown. */
    public volatile long etaSeconds = -1;
    /** Video duration in seconds (from ffprobe), -1 when unknown. */
    public volatile double durationSec = -1;
    /** Saved output file name when finished. */
    public volatile String resultName = "";
    /** Saved output file size in bytes, -1 when unknown. */
    public volatile long resultSize = -1;
    /** Localized error message when stage == STAGE_ERROR. */
    public volatile String errorText = "";
    /** Incremented on every state change so the UI can cheaply detect updates. */
    public volatile long version = 0;

    private AttachState() {
    }

    public synchronized void touch() {
        version++;
    }

    public synchronized void reset() {
        running = false;
        stage = STAGE_IDLE;
        progressPct = -1;
        progressText = "";
        etaSeconds = -1;
        durationSec = -1;
        resultName = "";
        resultSize = -1;
        errorText = "";
        version++;
    }
}
