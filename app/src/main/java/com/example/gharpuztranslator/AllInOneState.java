package com.example.gharpuztranslator;

/**
 * Shared, thread-safe snapshot of the all-in-one job state (v1.1
 * Feature 3). AllInOneService writes it; AllInOneActivity polls it to
 * mirror the stage checklist and progress in the UI. Mirrors
 * PipelineState.
 */
public class AllInOneState {

    // Stages (index into stageStatus).
    public static final int STAGE_PROBE = 0;
    public static final int STAGE_GET_TEXT = 1;
    public static final int STAGE_TRANSLATE = 2;
    public static final int STAGE_REVIEW = 3;
    public static final int STAGE_BUILD = 4;

    // Per-stage status.
    public static final int SS_PENDING = 0;
    public static final int SS_ACTIVE = 1;
    public static final int SS_DONE = 2;
    public static final int SS_SKIPPED = 3;
    public static final int SS_ERROR = 4;

    // Overall job state.
    public static final int OS_IDLE = 0;
    public static final int OS_RUNNING = 1;
    public static final int OS_DONE = 2;
    public static final int OS_ERROR = 3;
    public static final int OS_CANCELLED = 4;

    // What the service is waiting for the user to review.
    public static final int REVIEW_NONE = 0;
    public static final int REVIEW_TIMELINE = 1;
    public static final int REVIEW_ONSCREEN = 2;

    public static final AllInOneState INSTANCE = new AllInOneState();

    public volatile boolean running = false;
    public volatile int overall = OS_IDLE;
    public volatile int[] stageStatus = new int[5];
    public volatile int currentStage = STAGE_PROBE;
    /** 0..100, or -1 for indeterminate. */
    public volatile int progressPct = -1;
    /** Detail such as "3 از 12" (already localized by the service). */
    public volatile String progressText = "";
    /** Estimated seconds remaining for the current stage, -1 when unknown. */
    public volatile long etaSeconds = -1;
    /** Localized error message when overall == OS_ERROR. */
    public volatile String errorText = "";
    /** Output file name when finished. */
    public volatile String resultName = "";
    /** Output size in bytes when finished, -1 when unknown. */
    public volatile long resultSize = -1;
    /** Output document Uri string ("" for an SRT-only result). */
    public volatile String resultUri = "";
    /** In-app SRT file the review editor edits (absolute path). */
    public volatile String srtPath = "";
    public volatile String srtName = "";
    /** On-screen patches file for the review screen (absolute path). */
    public volatile String patchPath = "";
    public volatile String videoName = "";
    public volatile String videoUri = "";
    /** REVIEW_* while the service waits for the user's review. */
    public volatile int reviewKind = REVIEW_NONE;
    /** 0 = undecided, 1 = continue, 2 = cancel the job. */
    public volatile int reviewDecision = 0;
    /** Incremented on every state change so the UI can cheaply detect updates. */
    public volatile int version = 0;
    /** Wall-clock start of the current stage (ETA base). */
    public volatile long stageStartMs = 0;
    /** Progress percent at the start of the current stage (ETA base). */
    public volatile int stageStartPct = 0;

    private AllInOneState() {
    }

    public synchronized void touch() {
        version++;
    }

    public synchronized void reset() {
        running = false;
        overall = OS_IDLE;
        stageStatus = new int[5];
        currentStage = STAGE_PROBE;
        progressPct = -1;
        progressText = "";
        etaSeconds = -1;
        errorText = "";
        resultName = "";
        resultSize = -1;
        resultUri = "";
        srtPath = "";
        srtName = "";
        patchPath = "";
        videoName = "";
        videoUri = "";
        reviewKind = REVIEW_NONE;
        reviewDecision = 0;
        stageStartMs = 0;
        stageStartPct = 0;
        overallPct = 0;
        stagePct = -1;
        version++;
    }

    /** Sets one stage's status and notifies the UI poller. */
    public synchronized void setStage(int stage, int status) {
        if (stage >= 0 && stage < stageStatus.length) {
            stageStatus[stage] = status;
        }
        version++;
    }

    /** v1.0: share of the whole job per stage (probe, text, translate, review, build). */
    private static final float[] WEIGHTS = {2f, 55f, 18f, 0f, 25f};
    private int stagePct = -1;
    private int overallPct = 0;

    private static float base(int stage) {
        float b = 0;
        for (int i = 0; i < stage && i < WEIGHTS.length; i++) {
            b += WEIGHTS[i];
        }
        return b;
    }

    /** Marks a stage active and restarts its ETA clock. */
    public synchronized void beginStage(int stage, String text) {
        currentStage = stage;
        if (stage >= 0 && stage < stageStatus.length) {
            stageStatus[stage] = SS_ACTIVE;
        }
        stageStartMs = System.currentTimeMillis();
        stageStartPct = 0;
        stagePct = -1;
        if (stage == STAGE_PROBE) {
            overallPct = 0;
        }
        overallPct = Math.max(overallPct, Math.round(base(stage)));
        progressPct = overallPct;
        progressText = text != null ? text : "";
        etaSeconds = -1;
        version++;
    }

    /**
     * Updates progress. {@code pct} is the progress inside the current
     * stage (0..100, -1 unknown). The bar shows the weighted overall
     * value, which never moves back; the ETA is for the current stage
     * (measured from its start, so a pause for review is not counted).
     */
    public synchronized void updateProgress(int pct, String text) {
        if (pct >= 0 && pct < stagePct) {
            pct = stagePct; // monotonic inside a stage
        }
        if (pct >= 0) {
            stagePct = pct;
            int st = Math.max(0, Math.min(WEIGHTS.length - 1, currentStage));
            int overall = Math.round(base(st) + WEIGHTS[st] * pct / 100f);
            overallPct = Math.max(overallPct, Math.min(100, overall));
        }
        progressPct = overallPct;
        progressText = text != null ? text : "";
        if (pct > 2 && pct < 100) {
            long elapsedMs = System.currentTimeMillis() - stageStartMs;
            if (elapsedMs > 3000) {
                etaSeconds = (elapsedMs / 1000) * (100 - pct) / pct;
            }
        } else if (pct >= 100) {
            etaSeconds = 0;
        } else {
            etaSeconds = -1;
        }
        version++;
    }
}
