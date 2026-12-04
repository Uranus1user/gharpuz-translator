package com.example.gharpuztranslator;

/**
 * Live state of the on-screen-text job (v1.1 feature 4), shared between
 * OnScreenService and whichever screen started it (Pipeline / Attach),
 * mirroring PipelineState.
 */
public final class OnScreenState {

    public static final OnScreenState INSTANCE = new OnScreenState();

    public static final int STAGE_IDLE = 0;
    public static final int STAGE_PROBING = 1;
    public static final int STAGE_OCR = 2;
    public static final int STAGE_TRANSLATING = 3;
    public static final int STAGE_READY = 4;
    public static final int STAGE_ERROR = 5;
    public static final int STAGE_CANCELLED = 6;

    public volatile boolean running;
    public volatile int stage = STAGE_IDLE;
    public volatile int progressPct;
    public volatile String progressText = "";
    public volatile String errorText = "";
    /** PatchCueStore file with the translated patches (when READY). */
    public volatile String patchPath = "";
    public volatile int cueCount;
    public volatile int version;

    private OnScreenState() {
    }

    public void touch() {
        version++;
    }

    public void reset() {
        running = false;
        stage = STAGE_IDLE;
        progressPct = 0;
        progressText = "";
        errorText = "";
        patchPath = "";
        cueCount = 0;
        touch();
    }
}
