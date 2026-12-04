package com.example.gharpuztranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Foreground service for hardsub translate &amp; cover (v1.1):
 *  - SAMPLE: OCR only the first seconds so the user can see whether the
 *    burned-in texts are read correctly.
 *  - FULL: OCR the whole video, translate the cues, save a review SRT
 *    plus the cover boxes, then stop at REVIEW_READY.
 *  - BURN: re-read the (possibly edited) review SRT, match each cue to
 *    its saved cover box, and burn cover patches + translations into a
 *    new video with FFmpeg (CoverBurner).
 *
 * The user can stop it from the app or from the notification (confirm
 * dialog in the app, same rule as the pipeline). Swiping the app away
 * (onTaskRemoved) also stops it.
 */
public class HardsubService extends Service {

    // v1.0: cancel only THIS service's FFmpeg session (FFmpegKit.cancel()
    // without an id stopped every running FFmpeg job in the app).
    private volatile long v10SessionId = -1;

    private void cancelOwnFfmpeg() {
        long id = v10SessionId;
        try {
            if (id >= 0) {
                FFmpegKit.cancel(id);
            } else {
                FFmpegKit.cancel();
            }
        } catch (Throwable ignored) {
            // best effort
        }
    }

    public static final String ACTION_SAMPLE = "com.example.gharpuztranslator.HS_SAMPLE";
    public static final String ACTION_FULL = "com.example.gharpuztranslator.HS_FULL";
    public static final String ACTION_BURN = "com.example.gharpuztranslator.HS_BURN";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.HS_STOP";

    public static final String EXTRA_VIDEO_URI = "hs_video_uri";
    public static final String EXTRA_VIDEO_NAME = "hs_video_name";
    public static final String EXTRA_SRC_LANG = "hs_src_lang";
    public static final String EXTRA_TGT_LANG = "hs_tgt_lang";
    public static final String EXTRA_TRANSLATE_MODE = "hs_translate_mode";
    public static final String EXTRA_GGUF_PATH = "hs_gguf_path";
    public static final String EXTRA_GGUF_MODEL_ID = "hs_gguf_model_id";
    public static final String EXTRA_OPACITY = "hs_opacity";
    public static final String EXTRA_BOX_COLOR = "hs_box_color";
    public static final String EXTRA_TEXT_COLOR = "hs_text_color";
    public static final String EXTRA_FONT = "hs_font";
    public static final String EXTRA_POSITION = "hs_position";

    private static final String CHANNEL_ID = "hardsub";
    private static final int NOTIF_ID = 3001;
    private static final int NOTIF_DONE_ID = 3002;

    private Thread worker;
    private volatile boolean cancelFlag = false;
    private boolean pipeNotifs = true;
    private long jobStartMs = 0;
    private long lastNotifAt = 0;
    /** Video duration while burning (drives the statistics progress). */
    private volatile double burnDurationSec = -1;
    private Uri outputUri;
    private String outputName = "";

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // v1.0: answer EVERY start with startForeground() first (see
        // ForegroundCompat); starts that are ignored below then stop the
        // service again unless a job is running.
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());
        if (intent == null || (ACTION_STOP.equals(intent.getAction()) && !HardsubState.INSTANCE.running)) {
            if (intent != null) {
                cancelFlag = true;
            }
            if (!HardsubState.INSTANCE.running) {
                ForegroundCompat.stop(this);
            }
            return START_NOT_STICKY;
        }
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            cancelFlag = true;
            cancelOwnFfmpeg();
            HardsubState.INSTANCE.touch();
            return START_NOT_STICKY;
        }
        if (!ACTION_SAMPLE.equals(action) && !ACTION_FULL.equals(action)
                && !ACTION_BURN.equals(action)) {
            if (!HardsubState.INSTANCE.running) {
                ForegroundCompat.stop(this);
            }
            return START_NOT_STICKY;
        }
        if (HardsubState.INSTANCE.running) {
            // One job at a time; ignore extra start requests.
            return START_NOT_STICKY;
        }
        cancelFlag = false;
        pipeNotifs = AppPrefs.pipeNotifsEnabled(this);
        jobStartMs = System.currentTimeMillis();
        burnDurationSec = -1;
        outputUri = null;
        outputName = "";
        HardsubState state = HardsubState.INSTANCE;
        // BURN continues the FULL job: keep the review SRT + boxes that
        // the full run left in the state (reset() would wipe them).
        String keepSrt = state.reviewSrtPath;
        String keepPatch = state.patchPath;
        state.reset();
        if (ACTION_BURN.equals(action)) {
            state.reviewSrtPath = keepSrt;
            state.patchPath = keepPatch;
        }
        state.running = true;
        String videoName = intent.getStringExtra(EXTRA_VIDEO_NAME);
        state.videoName = videoName == null ? "" : videoName;
        state.stage = HardsubState.STAGE_PROBING;
        state.stageStartMs = System.currentTimeMillis();
        state.stageStartPct = 0;
        state.touch();

        // Must call startForeground promptly after startForegroundService.
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());

        final Intent jobIntent = intent;
        worker = new Thread(() -> runJob(jobIntent), "hardsub-worker");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // User fully closed the app: stop the process (explicit requirement).
        cancelFlag = true;
        cancelOwnFfmpeg();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        ForegroundCompat.release(this);
        cancelFlag = true;
        cancelOwnFfmpeg();
        stopForeground(true);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ jobs

    private void runJob(Intent intent) {
        HardsubState state = HardsubState.INSTANCE;
        try {
            String action = intent.getAction();
            if (ACTION_SAMPLE.equals(action)) {
                runSample(intent);
            } else if (ACTION_FULL.equals(action)) {
                runFull(intent);
            } else if (ACTION_BURN.equals(action)) {
                runBurn(intent);
            }
        } catch (Throwable t) {
            // Throwable, not Exception: a native-library failure
            // (UnsatisfiedLinkError) is an Error, and catching only
            // Exception would let it kill the app silently (the same
            // lesson AttachService learned).
            if (cancelFlag) {
                cancelled();
            } else if (t instanceof UnsatisfiedLinkError) {
                fail(getString(R.string.hs_err_native));
            } else {
                fail(getString(R.string.hs_err_generic)
                        + " (" + t.getClass().getSimpleName() + ")");
            }
        } finally {
            state.running = false;
            state.touch();
            stopForeground(true);
            stopSelf();
        }
    }

    private void runSample(Intent intent) {
        HardsubState state = HardsubState.INSTANCE;
        beginStage(HardsubState.STAGE_PROBING, -1);
        Uri videoUri = videoUriOf(intent);
        HardsubOcr.VideoInfo info = probeOrFail(videoUri);
        if (info == null) {
            if (cancelFlag) {
                cancelled();
            }
            return;
        }
        if (cancelFlag) {
            cancelled();
            return;
        }
        int scanArea = scanAreaFor(positionOf(intent));
        beginStage(HardsubState.STAGE_OCR, 0);
        updateProgress(0, getString(R.string.percent_format, 0));
        List<HardsubCue> cues;
        try {
            cues = HardsubOcr.runOcr(this, videoUri, info, scanArea, true,
                    pct -> updateProgress(pct, getString(R.string.percent_format, pct)),
                    () -> cancelFlag);
        } catch (Exception e) {
            if (cancelFlag) {
                cancelled();
            } else {
                fail(getString(R.string.hs_err_ocr_failed)
                        + " (" + e.getClass().getSimpleName() + ")");
            }
            return;
        }
        if (cancelFlag) {
            cancelled();
            return;
        }
        if (cues == null || cues.isEmpty()) {
            fail(getString(R.string.hs_err_no_cues));
            return;
        }
        state.sampleCueCount = cues.size();
        state.samplePreview = buildSamplePreview(cues);
        state.stage = HardsubState.STAGE_SAMPLE_DONE;
        state.progressPct = 100;
        state.progressText = getString(R.string.percent_format, 100);
        state.etaSeconds = -1;
        state.touch();
        postDoneNotification(getString(R.string.hs_notif_sample_title),
                getString(R.string.hs_notif_sample_text, cues.size()));
    }

    private void runFull(Intent intent) {
        HardsubState state = HardsubState.INSTANCE;
        String srcLang = langOf(intent.getStringExtra(EXTRA_SRC_LANG), "en");
        String tgtLang = langOf(intent.getStringExtra(EXTRA_TGT_LANG), "fa");
        int translateMode = intent.getIntExtra(EXTRA_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        String ggufPath = intent.getStringExtra(EXTRA_GGUF_PATH);
        String ggufModelId = intent.getStringExtra(EXTRA_GGUF_MODEL_ID);
        String videoName = state.videoName;

        beginStage(HardsubState.STAGE_PROBING, -1);
        Uri videoUri = videoUriOf(intent);
        HardsubOcr.VideoInfo info = probeOrFail(videoUri);
        if (info == null) {
            if (cancelFlag) {
                cancelled();
            }
            return;
        }
        if (cancelFlag) {
            cancelled();
            return;
        }
        int scanArea = scanAreaFor(positionOf(intent));
        beginStage(HardsubState.STAGE_OCR, 0);
        updateProgress(0, getString(R.string.percent_format, 0));
        List<HardsubCue> cues;
        try {
            // OCR fills 0..70% of the bar; translation fills 70..100%.
            cues = HardsubOcr.runOcr(this, videoUri, info, scanArea, false,
                    pct -> {
                        int mapped = pct * 70 / 100;
                        updateProgress(mapped, getString(R.string.percent_format, mapped));
                    },
                    () -> cancelFlag);
        } catch (Exception e) {
            if (cancelFlag) {
                cancelled();
            } else {
                fail(getString(R.string.hs_err_ocr_failed)
                        + " (" + e.getClass().getSimpleName() + ")");
            }
            return;
        }
        if (cancelFlag) {
            cancelled();
            return;
        }
        if (cues == null || cues.isEmpty()) {
            fail(getString(R.string.hs_err_no_cues));
            return;
        }

        beginStage(HardsubState.STAGE_TRANSLATING, 70);
        if (srcLang.equals(tgtLang)) {
            // Same language: keep the read texts as they are.
            for (HardsubCue cue : cues) {
                cue.translatedText = cue.text;
            }
            updateProgress(100, getString(R.string.progress_format, cues.size(), cues.size()));
        } else {
            updateProgress(70, getString(R.string.progress_format, 0, cues.size()));
            CueTranslator.Result result = CueTranslator.translateHardsubCues(
                    this, cues, translateMode, srcLang, tgtLang,
                    ggufPath, ggufModelId, AppPrefs.ggufFallbackEnabled(this),
                    (done, total) -> {
                        int mapped = 70 + (total > 0 ? done * 30 / total : 30);
                        updateProgress(mapped, getString(R.string.progress_format, done, total));
                    },
                    () -> cancelFlag);
            if (result.cancelled || cancelFlag) {
                cancelled();
                return;
            }
            if (result.failed) {
                fail(getString(R.string.hs_err_translate_failed));
                return;
            }
        }
        if (cancelFlag) {
            cancelled();
            return;
        }

        // Save the review SRT + the cover boxes, then stop at REVIEW_READY
        // so the user can check / edit the texts before the burn.
        String srtName = VideoOutput.baseName(videoName) + "_" + tgtLang + ".srt";
        try {
            String srt = SrtWriter.toSrt(cues, true);
            File saved = VideoOutput.saveSrt(this, srtName, srt);
            // filesDir, not cacheDir: HardsubOcr wipes its cache work
            // dir on every run, which would delete the review boxes.
            File boxesFile = new File(new File(getFilesDir(), "hardsub"), "boxes.txt");
            File parent = boxesFile.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            PatchCueStore.save(boxesFile, cues);
            state.reviewSrtPath = saved.getAbsolutePath();
            state.patchPath = boxesFile.getAbsolutePath();
        } catch (IOException e) {
            fail(getString(R.string.hs_err_save_failed));
            return;
        }
        state.stage = HardsubState.STAGE_REVIEW_READY;
        state.progressPct = 100;
        state.progressText = "";
        state.etaSeconds = -1;
        state.touch();
        postDoneNotification(getString(R.string.hs_notif_review_title),
                getString(R.string.hs_notif_review_text, srtName));
    }

    private void runBurn(Intent intent) {
        HardsubState state = HardsubState.INSTANCE;
        String srcLang = langOf(intent.getStringExtra(EXTRA_SRC_LANG), "en");
        String tgtLang = langOf(intent.getStringExtra(EXTRA_TGT_LANG), "fa");
        int translateMode = intent.getIntExtra(EXTRA_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        String ggufPath = intent.getStringExtra(EXTRA_GGUF_PATH);
        int opacity = intent.getIntExtra(EXTRA_OPACITY, AppPrefs.hsOpacity(this));
        if (opacity < 0) {
            opacity = 0;
        }
        if (opacity > 100) {
            opacity = 100;
        }
        String boxColor = intent.getStringExtra(EXTRA_BOX_COLOR);
        if (!AppPrefs.HS_BOX_WHITE.equals(boxColor)) {
            boxColor = AppPrefs.HS_BOX_BLACK;
        }
        String textColor = intent.getStringExtra(EXTRA_TEXT_COLOR);
        if (!AppPrefs.HS_TEXT_WHITE.equals(textColor)
                && !AppPrefs.HS_TEXT_YELLOW.equals(textColor)
                && !AppPrefs.HS_TEXT_CYAN.equals(textColor)
                && !AppPrefs.HS_TEXT_BLACK.equals(textColor)) {
            textColor = AppPrefs.HS_TEXT_WHITE;
        }
        String font = intent.getStringExtra(EXTRA_FONT);
        if (font == null || !AttachService.isKnownFont(font)) {
            font = AttachService.FONT_VAZIRMATN;
        }
        int position = positionOf(intent);
        String videoName = state.videoName;

        // --- reviewed cues: the SRT the user checked / edited -------------
        String reviewSrtPath = state.reviewSrtPath;
        String patchPath = state.patchPath;
        if (reviewSrtPath == null || reviewSrtPath.isEmpty()
                || !new File(reviewSrtPath).exists()) {
            fail(getString(R.string.hs_err_no_review));
            return;
        }
        String content = SrtWriter.readFile(new File(reviewSrtPath));
        List<SrtCue> parsed = SrtParser.parse(content);
        // fromSrtCues puts the SRT text lines into cue.text and any
        // translated lines into cue.translatedText. Our review SRT holds
        // the final texts in its text lines (SrtParser fills textLines
        // only), so displayText() returns exactly the reviewed text.
        List<HardsubCue> reviewed = SrtWriter.fromSrtCues(parsed);
        if (reviewed.isEmpty()) {
            fail(getString(R.string.hs_err_empty_srt));
            return;
        }
        // --- match each reviewed cue to its saved cover box ---------------
        List<HardsubCue> boxes = (patchPath == null || patchPath.isEmpty())
                ? new ArrayList<HardsubCue>()
                : PatchCueStore.load(new File(patchPath));
        boolean[] usedBox = new boolean[boxes.size()];
        for (HardsubCue cue : reviewed) {
            int bestIndex = -1;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < boxes.size(); i++) {
                if (usedBox[i]) {
                    continue;
                }
                long diff = Math.abs(boxes.get(i).startMs - cue.startMs);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestIndex = i;
                }
            }
            if (bestIndex >= 0 && bestDiff <= 1000) {
                HardsubCue box = boxes.get(bestIndex);
                cue.boxL = box.boxL;
                cue.boxT = box.boxT;
                cue.boxR = box.boxR;
                cue.boxB = box.boxB;
                cue.hasBox = box.hasBox;
                usedBox[bestIndex] = true;
            }
        }
        if (cancelFlag) {
            cancelled();
            return;
        }

        // --- probe (display size + duration for progress) ------------------
        beginStage(HardsubState.STAGE_PROBING, -1);
        Uri videoUri = videoUriOf(intent);
        HardsubOcr.VideoInfo info = probeOrFail(videoUri);
        if (info == null) {
            if (cancelFlag) {
                cancelled();
            }
            return;
        }
        int displayW = info.displayW;
        int displayH = info.displayH;
        if (displayW <= 0 || displayH <= 0) {
            fail(getString(R.string.hs_err_video_unreadable));
            return;
        }

        // --- font + ASS + drawbox chain ------------------------------------
        CoverBurner.FontSetup fontSetup = CoverBurner.prepareFonts(this, font);
        if (fontSetup == null || fontSetup.fontDir == null) {
            fail(getString(R.string.err_attach_font));
            return;
        }
        String ass = CoverBurner.buildCoverAss(reviewed, displayW, displayH,
                fontSetup.fontFamily, textColor, position);
        File assFile = new File(new File(getFilesDir(), "hardsub"), "cover.ass");
        try {
            SrtWriter.writeFile(assFile, ass);
        } catch (IOException e) {
            fail(getString(R.string.hs_err_save_failed));
            return;
        }
        String drawboxChain = CoverBurner.buildDrawboxChain(reviewed, displayW, displayH,
                boxColor, opacity / 100.0, position);

        // --- output file in the user-picked SAF folder ---------------------
        String folderStr = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_ATTACH_OUT_FOLDER, null);
        Uri treeUri = (folderStr == null || folderStr.isEmpty())
                ? null : Uri.parse(folderStr);
        outputName = VideoOutput.baseName(videoName) + "_hardsub_" + tgtLang + ".mp4";
        VideoOutput.OutTarget target = VideoOutput.createOutFile(
                this, treeUri, outputName, "video/mp4");
        if (target == null) {
            fail(getString(R.string.err_attach_out_folder));
            return;
        }
        outputUri = target.uri;

        // A FRESH SAF read parameter for the run: SAF parameters are
        // single-use (the probe already consumed its own).
        String safIn = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        if (safIn == null || safIn.isEmpty()) {
            fail(getString(R.string.hs_err_video_unreadable));
            return;
        }
        String[] command = CoverBurner.buildBurnCommand(safIn,
                assFile.getAbsolutePath(), fontSetup.fontDir.getAbsolutePath(),
                drawboxChain, target.safParam);

        beginStage(HardsubState.STAGE_BURNING, 0);
        burnDurationSec = info.durationSec;
        updateProgress(0, getString(R.string.percent_format, 0));

        final com.arthenica.ffmpegkit.StatisticsCallback v10Stats = (statistics -> {
            if (statistics == null || burnDurationSec <= 0) {
                return;
            }
            if (HardsubState.INSTANCE.stage != HardsubState.STAGE_BURNING) {
                return;
            }
            double doneMs = statistics.getTime();
            int pct = (int) Math.min(100,
                    Math.max(0, doneMs / (burnDurationSec * 1000.0) * 100));
            updateProgress(pct, getString(R.string.percent_format, pct));
        });

        FFmpegSession session = FFmpegSession.create(command, null, null, v10Stats);
        v10SessionId = session.getSessionId();
        FFmpegKitConfig.ffmpegExecute(session); // v1.0: per-session progress
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (cancelFlag || (rc != null && ReturnCode.isCancel(rc))) {
            cancelled();
            return;
        }
        if (rc == null || !ReturnCode.isSuccess(rc)) {
            String detail = VideoOutput.lastLogLines(session, 3);
            String message = getString(R.string.hs_err_burn_failed);
            if (!detail.isEmpty()) {
                message = message + "\n" + detail;
            }
            fail(message);
            return;
        }
        state.resultName = outputName;
        state.resultUri = target.uri.toString();
        state.resultSize = VideoOutput.querySize(this, target.uri);
        state.stage = HardsubState.STAGE_DONE;
        state.progressPct = 100;
        state.progressText = getString(R.string.percent_format, 100);
        state.etaSeconds = -1;
        // The finished file must survive: fail()/cancelled() delete the
        // partial output through outputUri, so clear it on success.
        outputUri = null;
        state.touch();
        String engineName;
        if (translateMode == PipelineService.TRANSLATE_MLKIT) {
            engineName = "ML Kit";
        } else if (ggufPath != null && !ggufPath.isEmpty()) {
            engineName = new File(ggufPath).getName();
        } else {
            engineName = "GGUF";
        }
        HistoryStore.add(this, HistoryStore.KIND_PIPELINE,
                videoName == null ? "" : videoName, engineName, srcLang, tgtLang,
                reviewed.size(), (System.currentTimeMillis() - jobStartMs) / 1000,
                new File(reviewSrtPath).getName());
        postDoneNotification(getString(R.string.hs_notif_done_title),
                getString(R.string.hs_notif_done_text, outputName));
    }

    // ---------------------------------------------------------------- helpers

    private Uri videoUriOf(Intent intent) {
        String uriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        if (uriStr == null || uriStr.isEmpty()) {
            return null;
        }
        return Uri.parse(uriStr);
    }

    private String langOf(String code, String fallback) {
        return code != null && LanguageList.isSupported(code) ? code : fallback;
    }

    private int positionOf(Intent intent) {
        int position = intent.getIntExtra(EXTRA_POSITION, AppPrefs.HS_POS_AUTO);
        if (position != AppPrefs.HS_POS_BOTTOM && position != AppPrefs.HS_POS_TOP) {
            return AppPrefs.HS_POS_AUTO;
        }
        return position;
    }

    /** Top position reads the whole frame; the others read the subtitle zone. */
    private int scanAreaFor(int position) {
        return position == AppPrefs.HS_POS_TOP
                ? HardsubOcr.SCAN_FULL_FRAME
                : HardsubOcr.SCAN_SUBTITLE_ZONE;
    }

    /**
     * Probes the video. Returns the info, or null when fail() was already
     * called (or when cancelled — the caller then calls cancelled()).
     */
    private HardsubOcr.VideoInfo probeOrFail(Uri videoUri) {
        if (videoUri == null) {
            fail(getString(R.string.err_no_video));
            return null;
        }
        HardsubOcr.VideoInfo info = HardsubOcr.probe(this, videoUri);
        if (cancelFlag) {
            return null;
        }
        if (info == null) {
            fail(getString(R.string.hs_err_video_unreadable));
            return null;
        }
        if (!info.hasVideo) {
            fail(getString(R.string.hs_err_no_video_stream));
            return null;
        }
        return info;
    }

    /** First sample cues as "MM:SS.mmm text" lines (lines joined with " / "). */
    private String buildSamplePreview(List<HardsubCue> cues) {
        StringBuilder sb = new StringBuilder();
        int count = Math.min(5, cues.size());
        for (int i = 0; i < count; i++) {
            HardsubCue cue = cues.get(i);
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(SrtWriter.formatShort(cue.startMs))
                    .append(" ")
                    .append(String.join(" / ", cue.lines()));
        }
        return sb.toString();
    }

    private void deletePartialOutput() {
        if (outputUri == null) {
            return;
        }
        VideoOutput.deleteOut(this, outputUri);
        outputUri = null;
    }

    // ------------------------------------------------------------- state/notif

    private void beginStage(int stage, int startPct) {
        HardsubState state = HardsubState.INSTANCE;
        state.stage = stage;
        state.stageStartMs = System.currentTimeMillis();
        state.stageStartPct = Math.max(0, startPct);
        state.progressPct = startPct;
        state.progressText = "";
        state.etaSeconds = -1;
        state.touch();
        refreshNotification(true);
    }

    private void updateProgress(int pct, String text) {
        HardsubState state = HardsubState.INSTANCE;
        // v1.0: never move the bar backwards inside a job.
        if (pct >= 0 && pct < state.progressPct) {
            pct = state.progressPct;
        }
        state.progressPct = pct;
        state.progressText = text != null ? text : "";
        if (pct > state.stageStartPct && pct < 100) {
            long elapsedSec = (System.currentTimeMillis() - state.stageStartMs) / 1000;
            state.etaSeconds = elapsedSec < 3 || pct - state.stageStartPct < 2 ? -1
                    : elapsedSec * (100 - pct) / (pct - state.stageStartPct);
        } else if (pct >= 100) {
            state.etaSeconds = 0;
        } else {
            state.etaSeconds = -1;
        }
        state.touch();
        refreshNotification(false);
    }

    private void fail(String message) {
        HardsubState state = HardsubState.INSTANCE;
        state.stage = HardsubState.STAGE_ERROR;
        state.errorText = message;
        state.etaSeconds = -1;
        state.touch();
        deletePartialOutput();
        postDoneNotification(getString(R.string.hs_notif_error_title), message);
    }

    private void cancelled() {
        HardsubState state = HardsubState.INSTANCE;
        state.stage = HardsubState.STAGE_CANCELLED;
        state.etaSeconds = -1;
        state.touch();
        deletePartialOutput();
    }

    private String stageText(int stage) {
        switch (stage) {
            case HardsubState.STAGE_PROBING:
                return getString(R.string.hs_stage_probing);
            case HardsubState.STAGE_OCR:
                return getString(R.string.hs_stage_ocr);
            case HardsubState.STAGE_TRANSLATING:
                return getString(R.string.hs_stage_translating);
            case HardsubState.STAGE_BURNING:
                return getString(R.string.hs_stage_burning);
            default:
                return getString(R.string.hs_notif_title);
        }
    }

    private void refreshNotification(boolean force) {
        if (!pipeNotifs) {
            // Notifications off in Settings: the mandatory foreground
            // notification stays as-is; no progress updates are posted.
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastNotifAt < 500) {
            return;
        }
        lastNotifAt = now;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildProgressNotification());
        }
    }

    private Notification buildProgressNotification() {
        HardsubState state = HardsubState.INSTANCE;
        Intent openIntent = new Intent(this, HardsubActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // The notification Stop action must NOT stop immediately: it opens
        // the app, which shows the same confirm dialog as the in-app button.
        Intent stopIntent = new Intent(this, HardsubActivity.class);
        stopIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        stopIntent.putExtra(HardsubActivity.EXTRA_CONFIRM_STOP, true);
        PendingIntent stopPi = PendingIntent.getActivity(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        StringBuilder text = new StringBuilder(stageText(state.stage));
        if (!state.progressText.isEmpty()) {
            text.append(" — ").append(state.progressText);
        }
        if (state.etaSeconds > 0) {
            text.append(" — ").append(getString(R.string.eta_format, formatEta(state.etaSeconds)));
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.hs_notif_title))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi);
        if (!pipeNotifs) {
            // Mandatory foreground notification only, minimized text;
            // progress and the Stop action stay in the app.
            return builder.build();
        }
        builder.setContentText(text.toString())
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text.toString()))
                .addAction(R.drawable.ic_stop, getString(R.string.btn_pipe_stop), stopPi);
        if (state.progressPct >= 0) {
            builder.setProgress(100, state.progressPct, false);
        } else {
            builder.setProgress(0, 0, true);
        }
        return builder.build();
    }

    private void postDoneNotification(String title, String text) {
        if (!pipeNotifs) {
            return;
        }
        Intent openIntent = new Intent(this, HardsubActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 2, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(contentPi)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_DONE_ID, notification);
        }
    }

    private String formatEta(long seconds) {
        if (seconds < 60) {
            return getString(R.string.dur_seconds, (int) seconds);
        }
        if (seconds < 3600) {
            return getString(R.string.dur_minutes, (int) (seconds / 60));
        }
        return getString(R.string.dur_hours_minutes,
                (int) (seconds / 3600), (int) ((seconds % 3600) / 60));
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.hs_notif_channel),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }
}
