package com.example.gharpuztranslator;

import android.net.Uri;

/** Shared state of the editor's video export (service → editor UI). */
public final class EditorExportState {

    public static final int STAGE_IDLE = 0;
    public static final int STAGE_RUNNING = 1;
    public static final int STAGE_DONE = 2;
    public static final int STAGE_ERROR = 3;
    public static final int STAGE_CANCELLED = 4;

    public static final EditorExportState INSTANCE = new EditorExportState();

    public volatile boolean running = false;
    public volatile int stage = STAGE_IDLE;
    /** 0..100, -1 = indeterminate. */
    public volatile int pct = 0;
    public volatile long etaSec = -1;
    public volatile String text = "";
    public volatile String message = "";
    public volatile Uri outputUri;
    public volatile String outputLabel = "";
    public volatile String outputName = "";
    public volatile long version = 0;

    private EditorExportState() {
    }

    public synchronized void begin() {
        running = true;
        stage = STAGE_RUNNING;
        pct = 0;
        etaSec = -1;
        text = "";
        message = "";
        outputUri = null;
        outputLabel = "";
        outputName = "";
        version++;
    }

    public synchronized void setText(String t) {
        text = t == null ? "" : t;
        version++;
    }

    public synchronized void touch() {
        version++;
    }

    public synchronized void finish(int finalStage, String msg) {
        running = false;
        stage = finalStage;
        message = msg == null ? "" : msg;
        version++;
    }

    /** Called by the editor after it has shown a finished result. */
    public synchronized void acknowledge() {
        if (!running) {
            stage = STAGE_IDLE;
            version++;
        }
    }
}
