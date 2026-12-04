package com.example.gharpuztranslator;

/**
 * Shared, thread-safe snapshot of the hardsub translate &amp; cover job
 * state (v1.1). HardsubService writes it; HardsubActivity polls it to
 * mirror progress in the UI. Same pattern as PipelineState.
 */
public class HardsubState {

    public static final int STAGE_IDLE = 0;
    public static final int STAGE_PROBING = 1;
    public static final int STAGE_OCR = 2;
    public static final int STAGE_TRANSLATING = 3;
    public static final int STAGE_SAMPLE_DONE = 4;
    public static final int STAGE_REVIEW_READY = 5;
    public static final int STAGE_BURNING = 6;
    public static final int STAGE_DONE = 7;
    public static final int STAGE_ERROR = 8;
    public static final int STAGE_CANCELLED = 9;

    public static final HardsubState INSTANCE = new HardsubState();

    public volatile boolean running = false;
    public volatile int stage = STAGE_IDLE;
    /** 0..100, or -1 for indeterminate. */
    public volatile int progressPct = -1;
    /** Detail such as "42٪" or "3 از 12" (already localized by the service). */
    public volatile String progressText = "";
    /** Estimated seconds remaining for the current stage, -1 when unknown. */
    public volatile long etaSeconds = -1;
    /** Saved output video file name when the burn finished. */
    public volatile String resultName = "";
    /** Saved output video size in bytes, -1 when unknown. */
    public volatile long resultSize = -1;
    /** SAF document Uri (as text) of the finished video, for Open / Share. */
    public volatile String resultUri = "";
    /** Localized error message when stage == STAGE_ERROR. */
    public volatile String errorText = "";
    /** First sample cues as text ("MM:SS.mmm text" per line) after a sample read. */
    public volatile String samplePreview = "";
    /** Number of cues found by the sample read. */
    public volatile int sampleCueCount = 0;
    /** Absolute path of the translated SRT waiting for review / burn. */
    public volatile String reviewSrtPath = "";
    /** Absolute path of the saved cover-box file (PatchCueStore format). */
    public volatile String patchPath = "";
    /** Display name of the video the current job works on. */
    public volatile String videoName = "";
    /** Incremented on every state change so the UI can cheaply detect updates. */
    public volatile int version = 0;
    /** When the current stage started (for the ETA estimate). */
    public volatile long stageStartMs = 0;
    /** Overall progress percent at which the current stage started. */
    public volatile int stageStartPct = 0;

    private HardsubState() {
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
        resultName = "";
        resultSize = -1;
        resultUri = "";
        errorText = "";
        samplePreview = "";
        sampleCueCount = 0;
        reviewSrtPath = "";
        patchPath = "";
        videoName = "";
        stageStartMs = 0;
        stageStartPct = 0;
        version++;
    }
}
