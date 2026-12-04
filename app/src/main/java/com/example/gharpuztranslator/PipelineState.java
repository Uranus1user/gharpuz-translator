package com.example.gharpuztranslator;

/**
 * Shared, thread-safe snapshot of the background pipeline state.
 * PipelineService writes it; PipelineActivity polls it to mirror progress in the UI.
 */
public class PipelineState {

    public static final int STAGE_IDLE = 0;
    public static final int STAGE_DOWNLOADING = 1;
    public static final int STAGE_EXTRACTING = 2;
    public static final int STAGE_TRANSCRIBING = 3;
    public static final int STAGE_TRANSLATING = 4;
    public static final int STAGE_SAVING = 5;
    public static final int STAGE_DONE = 6;
    public static final int STAGE_ERROR = 7;
    public static final int STAGE_CANCELLED = 8;

    public static final PipelineState INSTANCE = new PipelineState();

    public volatile boolean running = false;
    /** True when the current job is a standalone model download. */
    public volatile boolean downloadOnly = false;
    public volatile int stage = STAGE_IDLE;
    /** 0..100, or -1 for indeterminate. */
    public volatile int progressPct = -1;
    /** Detail such as "3 از 12" (already localized by the service). */
    public volatile String progressText = "";
    /** Estimated seconds remaining for the current stage, -1 when unknown. */
    public volatile long etaSeconds = -1;
    /** Model file name while downloading (so the UI can update its row). */
    public volatile String modelFileName = "";
    /** Saved subtitle file name when finished. */
    public volatile String resultName = "";
    /** Localized error message when stage == STAGE_ERROR. */
    public volatile String errorText = "";
    /** Incremented on every state change so the UI can cheaply detect updates. */
    public volatile long version = 0;

    // v1.1: thermal (phone-hot) pause. Set by PipelineService when the
    // phone gets hot at a cue boundary; read by PipelineActivity, which
    // shows the dialog. The model is NEVER switched automatically — a
    // switch only happens when the user taps it in the dialog.
    public volatile boolean thermalHot = false;
    /** 0 = undecided, 1 = keep the current model, 2 = switch to a lighter
     * model, 3 = user went to download a lighter model (keep waiting). */
    public volatile int thermalDecision = 0;
    public static final int THERMAL_UNDECIDED = 0;
    public static final int THERMAL_KEEP = 1;
    public static final int THERMAL_SWITCH = 2;
    public static final int THERMAL_WAIT_DOWNLOAD = 3;
    /** Absolute path of the lighter model to switch to ("" when none). */
    public volatile String thermalLowerPath = "";
    /** True when the job runs on ML Kit (no model to switch to). */
    public volatile boolean thermalMlKit = false;

    private PipelineState() {
    }

    public synchronized void touch() {
        version++;
    }

    public synchronized void reset() {
        running = false;
        downloadOnly = false;
        stage = STAGE_IDLE;
        progressPct = -1;
        progressText = "";
        etaSeconds = -1;
        modelFileName = "";
        resultName = "";
        errorText = "";
        thermalHot = false;
        thermalDecision = THERMAL_UNDECIDED;
        thermalLowerPath = "";
        thermalMlKit = false;
        version++;
    }
}
