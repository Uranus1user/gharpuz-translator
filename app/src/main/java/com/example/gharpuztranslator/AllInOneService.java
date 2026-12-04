package com.example.gharpuztranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.StatFs;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.ffmpegkit.whisper.Whisper;
import dev.ffmpegkit.whisper.WhisperConfig;
import dev.ffmpegkit.whisper.WhisperModel;
import dev.ffmpegkit.whisper.WhisperResult;
import dev.ffmpegkit.whisper.WhisperSegment;

/**
 * Foreground service for the all-in-one section (v1.1 Feature 3):
 * probe → get text (embedded track / hardsub OCR / whisper speech) →
 * translate → optional review pause → build (soft attach / burn /
 * SRT only), with the Feature-4 on-screen-text pass (OCR → translate
 * → review → cover patches) folded into the build stage.
 *
 * Mirrors PipelineService (threading, notifications, whisper chunked
 * transcription, model download) and AttachService (FFmpeg SAF
 * handling, statistics progress, soft-mux command). The user can stop
 * it from the app or from the notification (confirm dialog in the
 * app). Swiping the app away (onTaskRemoved) also stops it.
 */
public class AllInOneService extends Service {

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

    public static final String ACTION_START = "com.example.gharpuztranslator.AIO_START";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.AIO_STOP";

    public static final String EXTRA_VIDEO_URI = "aio_video_uri";
    public static final String EXTRA_VIDEO_NAME = "aio_video_name";
    public static final String EXTRA_TYPE = "aio_type";
    public static final String EXTRA_STREAM_INDEX = "aio_stream_index";
    public static final String EXTRA_SRC_LANG = "aio_src_lang";
    public static final String EXTRA_TGT_LANG = "aio_tgt_lang";
    public static final String EXTRA_TRANSLATE_MODE = "aio_translate_mode";
    public static final String EXTRA_GGUF_PATH = "aio_gguf_path";
    public static final String EXTRA_GGUF_MODEL_ID = "aio_gguf_model_id";
    /** Whisper model file name (WhisperModelCatalog has no ids). */
    public static final String EXTRA_WHISPER_MODEL_ID = "aio_whisper_model_id";
    public static final String EXTRA_OUTPUT = "aio_output";
    public static final String EXTRA_CONTAINER = "aio_container";
    public static final String EXTRA_REVIEW = "aio_review";
    public static final String EXTRA_ONSCREEN = "aio_onscreen";
    public static final String EXTRA_SCAN_AREA = "aio_scan_area";

    private static final String CHANNEL_ID = "allinone";
    private static final int NOTIF_ID = 4001;
    private static final int NOTIF_DONE_ID = 4002;

    private static final int CHUNK_SECONDS = 300; // 5-minute transcription chunks
    private static final long CHUNK_BYTES = (long) CHUNK_SECONDS * AudioExtractor.TARGET_SAMPLE_RATE * 2;

    private Thread worker;
    private volatile boolean cancelFlag = false;
    private boolean notifsEnabled = true;
    private long jobStartMs = 0;
    private long lastNotifAt = 0;
    private double videoDurationSec = -1;
    private VideoOutput.OutTarget currentOut;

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
        if (intent == null || (ACTION_STOP.equals(intent.getAction()) && !AllInOneState.INSTANCE.running)) {
            if (intent != null) {
                cancelFlag = true;
            }
            if (!AllInOneState.INSTANCE.running) {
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
            AllInOneState.INSTANCE.touch();
            return START_NOT_STICKY;
        }
        if (AllInOneState.INSTANCE.running) {
            // One job at a time; ignore extra start requests.
            return START_NOT_STICKY;
        }
        cancelFlag = false;
        notifsEnabled = AppPrefs.pipeNotifsEnabled(this);
        jobStartMs = System.currentTimeMillis();
        videoDurationSec = -1;
        currentOut = null;
        AllInOneState state = AllInOneState.INSTANCE;
        state.reset();
        state.running = true;
        state.overall = AllInOneState.OS_RUNNING;
        state.videoUri = intent.getStringExtra(EXTRA_VIDEO_URI);
        state.videoName = intent.getStringExtra(EXTRA_VIDEO_NAME);
        state.touch();

        // Must call startForeground promptly after startForegroundService.
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());

        final Intent jobIntent = intent;
        worker = new Thread(() -> runJob(jobIntent), "allinone-worker");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // User fully closed the app: stop the process.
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

    // ------------------------------------------------------------------ job

    private void runJob(Intent intent) {
        AllInOneState state = AllInOneState.INSTANCE;
        try {
            runAllInOne(intent);
        } catch (CancelledSignal e) {
            // fail() may already have set the error state before the
            // signal was thrown; don't overwrite it with "cancelled".
            if (state.overall != AllInOneState.OS_ERROR) {
                cancelled();
            }
        } catch (Throwable t) {
            // Throwable, not Exception: a native-library failure
            // (UnsatisfiedLinkError) is an Error and must land on the
            // screen as a message instead of killing the app silently.
            if (cancelFlag) {
                cancelled();
            } else {
                fail(getString(R.string.aio_err_native)
                        + " (" + t.getClass().getSimpleName() + ")");
            }
        } finally {
            state.running = false;
            state.reviewKind = AllInOneState.REVIEW_NONE;
            state.touch();
            stopForeground(true);
            stopSelf();
        }
    }

    private void runAllInOne(Intent intent) throws Exception {
        AllInOneState state = AllInOneState.INSTANCE;
        String videoUriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        String videoName = intent.getStringExtra(EXTRA_VIDEO_NAME);
        if (videoName == null) {
            videoName = "";
        }
        int type = intent.getIntExtra(EXTRA_TYPE, AppPrefs.AIO_TYPE_HARDSUB);
        int streamIndex = intent.getIntExtra(EXTRA_STREAM_INDEX, -1);
        String srcLang = intent.getStringExtra(EXTRA_SRC_LANG);
        if (srcLang == null || (!"auto".equals(srcLang)
                && !LanguageList.isSupported(srcLang))) {
            srcLang = "auto";
        }
        String tgtLang = intent.getStringExtra(EXTRA_TGT_LANG);
        if (tgtLang == null || !LanguageList.isSupported(tgtLang)) {
            tgtLang = "fa";
        }
        int translateMode = intent.getIntExtra(EXTRA_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        String ggufPath = intent.getStringExtra(EXTRA_GGUF_PATH);
        String ggufModelId = intent.getStringExtra(EXTRA_GGUF_MODEL_ID);
        String whisperModelFile = intent.getStringExtra(EXTRA_WHISPER_MODEL_ID);
        int output = intent.getIntExtra(EXTRA_OUTPUT, AppPrefs.AIO_OUT_SOFT);
        String container = intent.getStringExtra(EXTRA_CONTAINER);
        if (!"mkv".equals(container)) {
            container = "mp4";
        }
        boolean reviewEnabled = intent.getBooleanExtra(EXTRA_REVIEW, true);
        boolean onScreen = intent.getBooleanExtra(EXTRA_ONSCREEN, false);
        int scanArea = intent.getIntExtra(EXTRA_SCAN_AREA,
                HardsubOcr.SCAN_FULL_FRAME);

        if (videoUriStr == null || videoUriStr.isEmpty()) {
            fail(getString(R.string.err_no_video));
            return;
        }
        Uri videoUri = Uri.parse(videoUriStr);

        File workDir = new File(getCacheDir(), "aio");
        if (!workDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            workDir.mkdirs();
        }
        File workSrt = new File(workDir, "work.srt");
        File boxesFile = new File(workDir, "boxes.txt");
        File patchesFile = new File(workDir, "patches.txt");
        File extractFile = new File(workDir, "extract.srt");
        File audioWav = new File(workDir, "audio.wav");
        File chunkWav = new File(workDir, "chunk.wav");
        File assFile = new File(workDir, "cover.ass");

        // ---------------------------------------------------------- probe
        beginStage(AllInOneState.STAGE_PROBE, "");
        HardsubOcr.VideoInfo info = HardsubOcr.probe(this, videoUri);
        if (info == null) {
            fail(getString(R.string.err_attach_probe));
            return;
        }
        if (!info.hasVideo) {
            fail(getString(R.string.aio_err_no_video_stream));
            return;
        }
        videoDurationSec = info.durationSec;
        HardsubOcr.SubStream chosenStream = null;
        if (type == AppPrefs.AIO_TYPE_SOFTSUB) {
            for (HardsubOcr.SubStream s : info.subStreams) {
                if (s.index == streamIndex) {
                    chosenStream = s;
                    break;
                }
            }
            if (chosenStream == null) {
                fail(getString(R.string.aio_err_stream_gone));
                return;
            }
            if (chosenStream.bitmap) {
                fail(getString(R.string.aio_err_bitmap_sub));
                return;
            }
        }
        state.setStage(AllInOneState.STAGE_PROBE, AllInOneState.SS_DONE);
        checkCancel();

        // ------------------------------------------------------- get text
        beginStage(AllInOneState.STAGE_GET_TEXT, "");
        List<SrtCue> cues;
        String resolvedSrcLang;
        if (type == AppPrefs.AIO_TYPE_SOFTSUB) {
            cues = extractSoftSub(videoUri, streamIndex, extractFile);
            if (cues == null) {
                return; // fail() already called
            }
            if ("auto".equals(srcLang)) {
                String mapped = mapStreamLang(chosenStream.language);
                if (mapped == null || !LanguageList.isSupported(mapped)) {
                    fail(getString(R.string.aio_err_pick_src_lang));
                    return;
                }
                resolvedSrcLang = mapped;
            } else {
                resolvedSrcLang = srcLang;
            }
        } else if (type == AppPrefs.AIO_TYPE_SPEECH) {
            cues = speechToCues(videoUri, whisperModelFile, srcLang,
                    audioWav, chunkWav);
            if (cues == null) {
                return; // fail() already called
            }
            // "auto" speech resolves to the Translate screen's source
            // language for translation (PipelineService does the same;
            // WhisperResult exposes no language getter we can rely on).
            resolvedSrcLang = "auto".equals(srcLang)
                    ? AppPrefs.getSourceLang(this) : srcLang;
        } else {
            cues = hardsubToCues(videoUri, info, boxesFile);
            if (cues == null) {
                return; // fail() already called
            }
            resolvedSrcLang = "auto".equals(srcLang) ? "en" : srcLang;
        }
        state.setStage(AllInOneState.STAGE_GET_TEXT, AllInOneState.SS_DONE);
        checkCancel();

        // ------------------------------------------------------ translate
        if (translateMode == PipelineService.TRANSLATE_NONE
                || resolvedSrcLang.equals(tgtLang)) {
            state.setStage(AllInOneState.STAGE_TRANSLATE, AllInOneState.SS_SKIPPED);
        } else {
            beginStage(AllInOneState.STAGE_TRANSLATE, "");
            CueTranslator.Result result = CueTranslator.translateSrtCues(
                    this, cues, translateMode, resolvedSrcLang, tgtLang,
                    ggufPath, ggufModelId, AppPrefs.ggufFallbackEnabled(this),
                    (done, total) -> {
                        int pct = total > 0 ? done * 100 / total : -1;
                        state.updateProgress(pct,
                                getString(R.string.progress_format, done, total));
                        refreshNotification(false);
                    },
                    () -> cancelFlag);
            if (result.cancelled || cancelFlag) {
                throw new CancelledSignal();
            }
            if (result.failed) {
                fail(getString(R.string.aio_err_translate_failed));
                return;
            }
            state.setStage(AllInOneState.STAGE_TRANSLATE, AllInOneState.SS_DONE);
        }
        checkCancel();

        // Save the working SRT: the in-app copy is the review file, so
        // timeline-editor edits write straight back into it.
        String srtContent = SrtParser.serialize(cues);
        String srtOutName = VideoOutput.baseName(videoName) + "_" + tgtLang + ".srt";
        File savedSrt;
        try {
            SrtWriter.writeFile(workSrt, srtContent);
            savedSrt = VideoOutput.saveSrt(this, srtOutName, srtContent);
        } catch (IOException e) {
            fail(getString(R.string.aio_err_save_failed));
            return;
        }
        state.srtPath = savedSrt.getAbsolutePath();
        state.srtName = srtOutName;
        state.touch();

        // --------------------------------------------------------- review
        if (!reviewEnabled) {
            state.setStage(AllInOneState.STAGE_REVIEW, AllInOneState.SS_SKIPPED);
        } else {
            beginStage(AllInOneState.STAGE_REVIEW,
                    getString(R.string.aio_waiting_review));
            state.reviewKind = AllInOneState.REVIEW_TIMELINE;
            state.reviewDecision = 0;
            state.touch();
            refreshNotification(true);
            waitForReview();
            String edited = SrtWriter.readFile(new File(state.srtPath));
            List<SrtCue> reread = SrtParser.parse(edited);
            if (!reread.isEmpty()) {
                cues = reread;
            }
            state.reviewKind = AllInOneState.REVIEW_NONE;
            state.setStage(AllInOneState.STAGE_REVIEW, AllInOneState.SS_DONE);
            state.touch();
        }
        checkCancel();

        // ---------------------------------------------------------- build
        beginStage(AllInOneState.STAGE_BUILD, "");
        List<HardsubCue> patches = new ArrayList<>();
        if (onScreen && type != AppPrefs.AIO_TYPE_HARDSUB) {
            patches = onScreenPass(videoUri, info, scanArea, translateMode,
                    resolvedSrcLang, tgtLang, ggufPath, ggufModelId,
                    patchesFile, reviewEnabled);
        }
        checkCancel();

        if (output == AppPrefs.AIO_OUT_SRT_ONLY
                && type != AppPrefs.AIO_TYPE_HARDSUB) {
            // Patches are intentionally not applied: they need a video
            // output (the activity hint explains this).
            state.resultName = state.srtName;
            state.resultSize = new File(state.srtPath).length();
            state.resultUri = "";
            state.setStage(AllInOneState.STAGE_BUILD, AllInOneState.SS_DONE);
            finishDone(videoName, translateMode, ggufPath,
                    resolvedSrcLang, tgtLang, cues.size());
            return;
        }

        String folderStr = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_ATTACH_OUT_FOLDER, null);
        if (folderStr == null || folderStr.isEmpty()) {
            fail(getString(R.string.err_attach_out_folder));
            return;
        }
        Uri treeUri = Uri.parse(folderStr);
        int displayW = info.displayW;
        int displayH = info.displayH;
        if (displayW <= 0 || displayH <= 0) {
            fail(getString(R.string.err_attach_probe));
            return;
        }
        SharedPreferences prefs = AppPrefs.prefs(this);
        int hsPosition = prefs.getInt(AppPrefs.KEY_HS_POSITION, AppPrefs.HS_POS_AUTO);
        String hsTextColor = prefs.getString(AppPrefs.KEY_HS_TEXT_COLOR,
                AppPrefs.HS_TEXT_WHITE);
        String hsBoxColor = prefs.getString(AppPrefs.KEY_HS_BOX_COLOR,
                AppPrefs.HS_BOX_BLACK);
        double hsOpacity = AppPrefs.hsOpacity(this) / 100.0;
        String base = VideoOutput.baseName(videoName);

        VideoOutput.OutTarget out;
        String[] command;
        if (type == AppPrefs.AIO_TYPE_HARDSUB) {
            // Cover-burn: match the reviewed cues back to the OCR boxes.
            List<HardsubCue> boxes = PatchCueStore.load(boxesFile);
            List<HardsubCue> matched = matchBoxes(cues, boxes);
            CoverBurner.FontSetup fs = CoverBurner.prepareFonts(this,
                    prefs.getString(AppPrefs.KEY_HS_FONT, AttachService.FONT_VAZIRMATN));
            if (fs == null) {
                fail(getString(R.string.err_attach_font));
                return;
            }
            String ass = CoverBurner.buildCoverAss(matched, displayW, displayH,
                    fs.fontFamily, hsTextColor, hsPosition);
            SrtWriter.writeFile(assFile, ass);
            String chain = CoverBurner.buildDrawboxChain(matched, displayW,
                    displayH, hsBoxColor, hsOpacity, hsPosition);
            out = VideoOutput.createOutFile(this, treeUri,
                    base + "_hardsub_" + tgtLang + "." + container,
                    "mp4".equals(container) ? "video/mp4" : "video/x-matroska");
            if (out == null) {
                fail(getString(R.string.err_attach_out_folder));
                return;
            }
            command = CoverBurner.buildBurnCommand(requireSaf(videoUri),
                    assFile.getAbsolutePath(), fontDirPath(fs), chain, out.safParam);
        } else if (output == AppPrefs.AIO_OUT_BURN) {
            CoverBurner.FontSetup fs = CoverBurner.prepareFonts(this,
                    prefs.getString(AppPrefs.KEY_ATTACH_FONT, AttachService.FONT_VAZIRMATN));
            if (fs == null) {
                fail(getString(R.string.err_attach_font));
                return;
            }
            int mainSize = prefs.getInt(AppPrefs.KEY_ATTACH_FONT_SIZE, 24);
            String mainColor = prefs.getString(AppPrefs.KEY_ATTACH_FONT_COLOR, "white");
            int mainOutline = prefs.getInt(AppPrefs.KEY_ATTACH_OUTLINE, 1);
            boolean mainTop = "top".equals(
                    prefs.getString(AppPrefs.KEY_ATTACH_POSITION, "bottom"));
            String ass = CoverBurner.buildCombinedAss(patches, cues,
                    displayW, displayH, fs.fontFamily, hsTextColor, hsPosition,
                    mainSize, mainColor, mainOutline, mainTop);
            SrtWriter.writeFile(assFile, ass);
            String chain = patches.isEmpty() ? ""
                    : CoverBurner.buildDrawboxChain(patches, displayW, displayH,
                            hsBoxColor, hsOpacity, hsPosition);
            out = VideoOutput.createOutFile(this, treeUri,
                    base + "_" + tgtLang + "." + container,
                    "mp4".equals(container) ? "video/mp4" : "video/x-matroska");
            if (out == null) {
                fail(getString(R.string.err_attach_out_folder));
                return;
            }
            command = CoverBurner.buildBurnCommand(requireSaf(videoUri),
                    assFile.getAbsolutePath(), fontDirPath(fs), chain, out.safParam);
        } else {
            // Soft attach.
            String mime = "mp4".equals(container) ? "video/mp4" : "video/x-matroska";
            out = VideoOutput.createOutFile(this, treeUri,
                    base + "_" + tgtLang + "." + container, mime);
            if (out == null) {
                fail(getString(R.string.err_attach_out_folder));
                return;
            }
            String softLang = prefs.getString(AppPrefs.KEY_ATTACH_SOFT_LANG, tgtLang);
            if (!LanguageList.isSupported(softLang)) {
                softLang = tgtLang;
            }
            String softTitle = prefs.getString(AppPrefs.KEY_ATTACH_SOFT_TITLE, "");
            if (!patches.isEmpty()) {
                CoverBurner.FontSetup fs = CoverBurner.prepareFonts(this,
                        prefs.getString(AppPrefs.KEY_ATTACH_FONT,
                                AttachService.FONT_VAZIRMATN));
                if (fs == null) {
                    VideoOutput.deleteOut(this, out.uri);
                    fail(getString(R.string.err_attach_font));
                    return;
                }
                String ass = CoverBurner.buildCoverAss(patches, displayW, displayH,
                        fs.fontFamily, hsTextColor, hsPosition);
                SrtWriter.writeFile(assFile, ass);
                String chain = CoverBurner.buildDrawboxChain(patches, displayW,
                        displayH, hsBoxColor, hsOpacity, hsPosition);
                command = CoverBurner.buildBurnWithSoftCommand(
                        requireSaf(videoUri), state.srtPath,
                        assFile.getAbsolutePath(), fontDirPath(fs), chain,
                        out.safParam, container, softLang, softTitle);
            } else {
                boolean isDefault = prefs.getBoolean(
                        AppPrefs.KEY_ATTACH_SOFT_DEFAULT, true);
                boolean forced = prefs.getBoolean(
                        AppPrefs.KEY_ATTACH_SOFT_FORCED, false);
                command = AttachService.buildSoftCommand(requireSaf(videoUri),
                        state.srtPath, out.safParam, container, softLang,
                        AttachService.sanitizeTitle(softTitle), isDefault, forced);
            }
        }
        currentOut = out;

        if (!executeBuild(command, out)) {
            return; // fail() already called (or cancelled)
        }
        state.resultName = out.name;
        state.resultSize = VideoOutput.querySize(this, out.uri);
        state.resultUri = out.uri.toString();
        state.setStage(AllInOneState.STAGE_BUILD, AllInOneState.SS_DONE);
        finishDone(videoName, translateMode, ggufPath,
                resolvedSrcLang, tgtLang, cues.size());
    }

    // ------------------------------------------------------------ get text

    /** Extracts the chosen embedded subtitle track to SRT cues. */
    private List<SrtCue> extractSoftSub(Uri videoUri, int streamIndex,
                                        File extractFile) throws CancelledSignal {
        AllInOneState state = AllInOneState.INSTANCE;
        state.updateProgress(-1, "");
        refreshNotification(true);
        String[] args = {"-y", "-i", requireSaf(videoUri),
                "-map", "0:" + streamIndex, "-c:s", "srt",
                extractFile.getAbsolutePath()};
        FFmpegSession session = FFmpegKit.executeWithArguments(args);
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (cancelFlag || (rc != null && ReturnCode.isCancel(rc))) {
            throw new CancelledSignal();
        }
        if (rc == null || !ReturnCode.isSuccess(rc)
                || !extractFile.exists() || extractFile.length() == 0) {
            String detail = VideoOutput.lastLogLines(session, 3);
            String message = getString(R.string.aio_err_extract_failed);
            if (!detail.isEmpty()) {
                message = message + "\n" + detail;
            }
            fail(message);
            return null;
        }
        List<SrtCue> cues = SrtParser.parse(SrtWriter.readFile(extractFile));
        if (cues.isEmpty()) {
            fail(getString(R.string.aio_err_no_cues_extracted));
            return null;
        }
        return cues;
    }

    /** OCRs the burned-in subtitles; saves their boxes for the cover burn. */
    private List<SrtCue> hardsubToCues(Uri videoUri, HardsubOcr.VideoInfo info,
                                       File boxesFile) throws Exception {
        AllInOneState state = AllInOneState.INSTANCE;
        List<HardsubCue> ocrCues;
        try {
            ocrCues = HardsubOcr.runOcr(this, videoUri, info,
                    HardsubOcr.SCAN_FULL_FRAME, false,
                    pct -> {
                        state.updateProgress(pct,
                                getString(R.string.percent_format, pct));
                        refreshNotification(false);
                    },
                    () -> cancelFlag);
        } catch (Exception e) {
            if (cancelFlag) {
                throw new CancelledSignal();
            }
            fail(getString(R.string.aio_err_ocr_failed));
            return null;
        }
        checkCancel();
        if (ocrCues == null || ocrCues.isEmpty()) {
            fail(getString(R.string.aio_err_no_cues_ocr));
            return null;
        }
        PatchCueStore.save(boxesFile, ocrCues);
        return SrtWriter.toSrtCues(ocrCues, false);
    }

    /** Whisper speech path, mirroring PipelineService.runPipeline. */
    private List<SrtCue> speechToCues(Uri videoUri, String whisperModelFile,
                                      String srcLang, File audioWav, File chunkWav)
            throws Exception {
        WhisperModelCatalog.Model model =
                WhisperModelCatalog.byFileName(whisperModelFile);
        if (model == null) {
            model = WhisperModelCatalog.MODELS[0];
        }
        File modelPath = PipelineService.modelFile(this, model);
        if (!PipelineService.isModelDownloaded(this, model)) {
            downloadModel(model);
            checkCancel();
        }

        AllInOneState state = AllInOneState.INSTANCE;
        try {
            AudioExtractor.extract(this, videoUri, audioWav,
                    (decodedUs, durationUs) -> {
                        int pct = -1;
                        if (durationUs > 0) {
                            pct = (int) Math.min(100, decodedUs * 100 / durationUs);
                        }
                        state.updateProgress(pct, pct >= 0
                                ? getString(R.string.percent_format, pct) : "");
                        refreshNotification(false);
                    },
                    () -> cancelFlag);
        } catch (AudioExtractor.NoAudioTrackException e) {
            fail(getString(R.string.err_no_audio_track));
            return null;
        } catch (AudioExtractor.CancelledException e) {
            throw new CancelledSignal();
        } catch (Exception e) {
            if (cancelFlag) {
                throw new CancelledSignal();
            }
            fail(getString(R.string.err_audio_decode));
            return null;
        }
        checkCancel();

        // Whisper only accepts its own language codes; anything else
        // falls back to auto detection.
        String whisperLang = srcLang;
        if (!"auto".equals(whisperLang)
                && LanguageList.whisperIndexOf(whisperLang) < 0) {
            whisperLang = "auto";
        }
        List<SrtCue> cues = transcribe(audioWav, chunkWav, modelPath, whisperLang);
        if (cues == null) {
            return null; // fail() already called
        }
        checkCancel();
        if (cues.isEmpty()) {
            fail(getString(R.string.err_no_speech));
            return null;
        }
        return cues;
    }

    // ------------------------------------------------------- on-screen pass

    /**
     * Feature 4: OCR the on-screen texts, translate them, optionally
     * pause for the user's review, and return the patches to burn.
     * An OCR failure does not kill the job: it continues patch-free.
     */
    private List<HardsubCue> onScreenPass(Uri videoUri, HardsubOcr.VideoInfo info,
                                          int scanArea, int translateMode,
                                          String resolvedSrcLang, String tgtLang,
                                          String ggufPath, String ggufModelId,
                                          File patchesFile, boolean reviewEnabled)
            throws Exception {
        AllInOneState state = AllInOneState.INSTANCE;
        state.updateProgress(-1, getString(R.string.os_stage_ocr));
        refreshNotification(true);
        List<HardsubCue> patches;
        try {
            patches = HardsubOcr.runOcr(this, videoUri, info, scanArea, false,
                    pct -> {
                        state.updateProgress(pct,
                                getString(R.string.percent_format, pct));
                        refreshNotification(false);
                    },
                    () -> cancelFlag);
        } catch (Exception e) {
            if (cancelFlag) {
                throw new CancelledSignal();
            }
            state.updateProgress(-1, getString(R.string.os_ocr_failed));
            refreshNotification(true);
            return new ArrayList<>();
        }
        checkCancel();
        if (patches == null || patches.isEmpty()) {
            state.updateProgress(-1, getString(R.string.os_no_texts_found));
            refreshNotification(true);
            return new ArrayList<>();
        }

        if (translateMode == PipelineService.TRANSLATE_NONE
                || resolvedSrcLang.equals(tgtLang)) {
            for (HardsubCue patch : patches) {
                patch.translatedText = patch.text;
            }
        } else {
            CueTranslator.Result result = CueTranslator.translateHardsubCues(
                    this, patches, translateMode, resolvedSrcLang, tgtLang,
                    ggufPath, ggufModelId, AppPrefs.ggufFallbackEnabled(this),
                    (done, total) -> {
                        int pct = total > 0 ? done * 100 / total : -1;
                        state.updateProgress(pct,
                                getString(R.string.progress_format, done, total));
                        refreshNotification(false);
                    },
                    () -> cancelFlag);
            if (result.cancelled || cancelFlag) {
                throw new CancelledSignal();
            }
            if (result.failed) {
                fail(getString(R.string.aio_err_translate_failed));
                throw new CancelledSignal();
            }
        }
        checkCancel();

        PatchCueStore.save(patchesFile, patches);
        state.patchPath = patchesFile.getAbsolutePath();
        state.touch();

        if (reviewEnabled) {
            state.reviewKind = AllInOneState.REVIEW_ONSCREEN;
            state.reviewDecision = 0;
            state.updateProgress(-1, getString(R.string.aio_waiting_review));
            state.touch();
            refreshNotification(true);
            waitForReview();
            patches = PatchCueStore.load(patchesFile);
            state.reviewKind = AllInOneState.REVIEW_NONE;
            state.touch();
        }
        return patches;
    }

    // ------------------------------------------------------------- helpers

    /** Pairs reviewed SRT cues with their OCR boxes (nearest start, ≤1 s). */
    private List<HardsubCue> matchBoxes(List<SrtCue> cues, List<HardsubCue> boxes) {
        List<HardsubCue> out = SrtWriter.fromSrtCues(cues);
        boolean[] used = new boolean[boxes.size()];
        for (HardsubCue cue : out) {
            int best = -1;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < boxes.size(); i++) {
                if (used[i]) {
                    continue;
                }
                long diff = Math.abs(boxes.get(i).startMs - cue.startMs);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            if (best >= 0 && bestDiff <= 1000) {
                HardsubCue box = boxes.get(best);
                used[best] = true;
                cue.boxL = box.boxL;
                cue.boxT = box.boxT;
                cue.boxR = box.boxR;
                cue.boxB = box.boxB;
                cue.hasBox = box.hasBox;
            }
        }
        return out;
    }

    /** Maps an ffprobe stream language tag to an ML Kit code, or null. */
    private static String mapStreamLang(String lang) {
        if (lang == null) {
            return null;
        }
        String code = lang.trim().toLowerCase(Locale.ROOT);
        int dash = code.indexOf('-');
        if (dash > 0) {
            code = code.substring(0, dash);
        }
        int under = code.indexOf('_');
        if (under > 0) {
            code = code.substring(0, under);
        }
        switch (code) {
            case "eng":
                return "en";
            case "fas":
            case "per":
                return "fa";
            case "ara":
                return "ar";
            case "spa":
                return "es";
            case "fra":
            case "fre":
                return "fr";
            case "deu":
            case "ger":
                return "de";
            case "rus":
                return "ru";
            case "zho":
            case "chi":
                return "zh";
            case "jpn":
                return "ja";
            case "kor":
                return "ko";
            case "tur":
                return "tr";
            case "hin":
                return "hi";
            case "por":
                return "pt";
            case "ita":
                return "it";
            case "nld":
                return "nl";
            case "pol":
                return "pl";
            case "ukr":
                return "uk";
            case "vie":
                return "vi";
            case "tha":
                return "th";
            case "ind":
                return "id";
            case "urd":
                return "ur";
            default:
                return code.length() == 2 ? code : null;
        }
    }

    private static String fontDirPath(CoverBurner.FontSetup fs) {
        return fs == null || fs.fontDir == null ? null : fs.fontDir.getAbsolutePath();
    }

    /** Fresh SAF read parameter (single-use); fails the job when absent. */
    private String requireSaf(Uri videoUri) throws CancelledSignal {
        String saf = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        if (saf == null || saf.isEmpty()) {
            fail(getString(R.string.err_attach_video_read));
            throw new CancelledSignal();
        }
        return saf;
    }

    private void checkCancel() throws CancelledSignal {
        if (cancelFlag) {
            throw new CancelledSignal();
        }
    }

    /** Blocks until the activity records a review decision or cancels. */
    private void waitForReview() throws CancelledSignal {
        AllInOneState state = AllInOneState.INSTANCE;
        while (state.reviewDecision == 0) {
            if (cancelFlag) {
                throw new CancelledSignal();
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                throw new CancelledSignal();
            }
        }
        if (state.reviewDecision == 2 || cancelFlag) {
            throw new CancelledSignal();
        }
    }

    /** Runs the build command with statistics progress (AttachService pattern). */
    private boolean executeBuild(String[] command, VideoOutput.OutTarget out)
            throws CancelledSignal {
        AllInOneState state = AllInOneState.INSTANCE;
        state.updateProgress(0, getString(R.string.percent_format, 0));
        refreshNotification(true);
        final com.arthenica.ffmpegkit.StatisticsCallback v10Stats = (statistics -> {
            if (videoDurationSec > 0 && statistics != null) {
                double doneMs = statistics.getTime();
                int pct = (int) Math.min(100,
                        Math.max(0, doneMs / (videoDurationSec * 1000.0) * 100));
                AllInOneState s = AllInOneState.INSTANCE;
                s.updateProgress(pct, getString(R.string.percent_format, pct));
                refreshNotification(false);
            }
        });
        FFmpegSession session = FFmpegSession.create(command, null, null, v10Stats);
        v10SessionId = session.getSessionId();
        FFmpegKitConfig.ffmpegExecute(session); // v1.0: per-session progress
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (cancelFlag || (rc != null && ReturnCode.isCancel(rc))) {
            VideoOutput.deleteOut(this, out.uri);
            throw new CancelledSignal();
        }
        if (rc == null || !ReturnCode.isSuccess(rc)) {
            VideoOutput.deleteOut(this, out.uri);
            String detail = VideoOutput.lastLogLines(session, 3);
            String message = getString(R.string.aio_err_build_failed);
            if (!detail.isEmpty()) {
                message = message + "\n" + detail;
            }
            fail(message);
            return false;
        }
        return true;
    }

    private void finishDone(String videoName, int translateMode, String ggufPath,
                            String resolvedSrcLang, String tgtLang, int cueCount) {
        AllInOneState state = AllInOneState.INSTANCE;
        state.overall = AllInOneState.OS_DONE;
        state.progressPct = 100;
        state.progressText = "";
        state.etaSeconds = -1;
        state.touch();
        String engineName;
        if (translateMode == PipelineService.TRANSLATE_MLKIT) {
            engineName = "ML Kit";
        } else if (translateMode == PipelineService.TRANSLATE_GGUF
                || translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            engineName = ggufPath != null ? new File(ggufPath).getName() : "GGUF";
        } else {
            engineName = getString(R.string.pipe_tr_none);
        }
        HistoryStore.add(this, HistoryStore.KIND_PIPELINE,
                videoName == null ? "" : videoName, engineName,
                resolvedSrcLang, tgtLang, cueCount,
                (System.currentTimeMillis() - jobStartMs) / 1000, state.srtName);
        postDoneNotification(getString(R.string.notif_done_title),
                getString(R.string.notif_done_text, state.resultName));
    }

    // -------------------------------------------------------------- download

    /** Downloads a whisper model (copied from PipelineService.downloadModel). */
    private void downloadModel(WhisperModelCatalog.Model model) throws Exception {
        AllInOneState state = AllInOneState.INSTANCE;
        state.updateProgress(0, getString(R.string.pipe_downloading_model,
                model.displayName));
        refreshNotification(true);

        File dir = new File(getFilesDir(), "models");
        if (!dir.exists() && !dir.mkdirs()) {
            fail(getString(R.string.err_download_failed));
            throw new CancelledSignal();
        }
        File dest = new File(dir, model.fileName);
        if (dest.exists() && dest.length() == model.sizeBytes) {
            state.updateProgress(100, "");
            return;
        }

        long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
        if (free < model.sizeBytes + 50L * 1024 * 1024) {
            fail(getString(R.string.err_gguf_no_space));
            throw new CancelledSignal();
        }

        File part = new File(dir, model.fileName + ".part");
        HttpURLConnection conn = null;
        try {
            URL url = new URL(model.url());
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "GharpuzTranslator");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                fail(getString(R.string.err_download_failed));
                throw new CancelledSignal();
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = model.sizeBytes;
            }
            long downloaded = 0;
            int lastPct = -1;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (cancelFlag) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        throw new CancelledSignal();
                    }
                    out.write(buffer, 0, read);
                    downloaded += read;
                    int pct = (int) Math.min(100, downloaded * 100 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        state.updateProgress(pct,
                                getString(R.string.percent_format, pct));
                        refreshNotification(false);
                    }
                }
                out.flush();
            }
        } catch (CancelledSignal e) {
            throw e;
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            fail(getString(R.string.err_download_failed));
            throw new CancelledSignal();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        if (part.length() != model.sizeBytes) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            fail(getString(R.string.err_download_failed));
            throw new CancelledSignal();
        }
        //noinspection ResultOfMethodCallIgnored
        dest.delete();
        if (!part.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            fail(getString(R.string.err_download_failed));
            throw new CancelledSignal();
        }
        state.updateProgress(100, "");
    }

    // ---------------------------------------------------------- transcription

    /** Chunked transcription, copied from PipelineService.transcribe. */
    private List<SrtCue> transcribe(File audioWav, File chunkWav, File modelPath,
                                    String lang) throws Exception {
        AllInOneState state = AllInOneState.INSTANCE;
        WhisperModel whisperModel;
        try {
            whisperModel = SuspendAwait.await(cont ->
                    Whisper.INSTANCE.loadModel(this, modelPath.getAbsolutePath(), cont));
        } catch (Exception e) {
            if (cancelFlag) {
                throw new CancelledSignal();
            }
            fail(getString(R.string.err_whisper_load));
            return null;
        }

        try {
            long dataBytes = Math.max(0, audioWav.length() - 44);
            int numChunks = (int) Math.max(1, (dataBytes + CHUNK_BYTES - 1) / CHUNK_BYTES);
            int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
            WhisperConfig config = new WhisperConfig(lang, false, threads, 0, true);

            List<SrtCue> cues = new ArrayList<>();
            for (int i = 0; i < numChunks; i++) {
                if (cancelFlag) {
                    throw new CancelledSignal();
                }
                state.updateProgress(i * 100 / numChunks,
                        getString(R.string.pipe_progress_chunks, i + 1, numChunks));
                refreshNotification(false);
                writeChunk(audioWav, chunkWav, i, dataBytes);
                WhisperResult result;
                try {
                    result = SuspendAwait.await(cont ->
                            Whisper.INSTANCE.transcribe(whisperModel,
                                    chunkWav.getAbsolutePath(), config, cont));
                } catch (Exception e) {
                    if (cancelFlag) {
                        throw new CancelledSignal();
                    }
                    fail(getString(R.string.err_transcribe));
                    return null;
                }
                long offsetMs = (long) i * CHUNK_SECONDS * 1000;
                if (result != null && result.getSegments() != null) {
                    for (WhisperSegment seg : result.getSegments()) {
                        String text = seg.getText() == null ? "" : seg.getText().trim();
                        if (text.isEmpty() || "[BLANK_AUDIO]".equals(text)) {
                            continue;
                        }
                        long start = offsetMs + seg.getStartMs();
                        long end = offsetMs + seg.getEndMs();
                        if (end <= start) {
                            end = start + 1000;
                        }
                        SrtCue cue = new SrtCue();
                        cue.timestampLine = SrtWriter.timestampLine(start, end);
                        cue.textLines.add(text);
                        cues.add(cue);
                    }
                }
                state.updateProgress((i + 1) * 100 / numChunks,
                        getString(R.string.pipe_progress_chunks, i + 1, numChunks));
                refreshNotification(false);
            }
            return cues;
        } finally {
            try {
                Whisper.INSTANCE.releaseModel(whisperModel);
            } catch (Throwable ignored) {
                // Best effort.
            }
        }
    }

    private void writeChunk(File audioWav, File chunkWav, int index, long dataBytes)
            throws IOException {
        long offset = 44 + index * CHUNK_BYTES;
        long len = Math.min(CHUNK_BYTES, dataBytes - index * CHUNK_BYTES);
        if (len < 0) {
            len = 0;
        }
        try (RandomAccessFile in = new RandomAccessFile(audioWav, "r");
             RandomAccessFile out = new RandomAccessFile(chunkWav, "rw")) {
            out.setLength(0);
            AudioExtractor.writeWavHeader(out, len);
            in.seek(offset);
            byte[] buffer = new byte[65536];
            long remaining = len;
            while (remaining > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
        }
    }

    // ------------------------------------------------------------- state/notif

    private void beginStage(int stage, String text) {
        AllInOneState.INSTANCE.beginStage(stage, text);
        refreshNotification(true);
    }

    private void fail(String message) {
        AllInOneState state = AllInOneState.INSTANCE;
        state.setStage(state.currentStage, AllInOneState.SS_ERROR);
        state.overall = AllInOneState.OS_ERROR;
        state.errorText = message;
        state.etaSeconds = -1;
        state.reviewKind = AllInOneState.REVIEW_NONE;
        state.touch();
        if (currentOut != null) {
            VideoOutput.deleteOut(this, currentOut.uri);
            currentOut = null;
        }
        postDoneNotification(getString(R.string.notif_error_title), message);
    }

    private void cancelled() {
        AllInOneState state = AllInOneState.INSTANCE;
        state.overall = AllInOneState.OS_CANCELLED;
        state.etaSeconds = -1;
        state.reviewKind = AllInOneState.REVIEW_NONE;
        state.touch();
        if (currentOut != null) {
            VideoOutput.deleteOut(this, currentOut.uri);
            currentOut = null;
        }
    }

    private String stageText(int stage) {
        switch (stage) {
            case AllInOneState.STAGE_PROBE:
                return getString(R.string.aio_stage_probe);
            case AllInOneState.STAGE_GET_TEXT:
                return getString(R.string.aio_stage_get_text);
            case AllInOneState.STAGE_TRANSLATE:
                return getString(R.string.aio_stage_translate);
            case AllInOneState.STAGE_REVIEW:
                return getString(R.string.aio_stage_review);
            case AllInOneState.STAGE_BUILD:
                return getString(R.string.aio_stage_build);
            default:
                return getString(R.string.aio_notif_title);
        }
    }

    private void refreshNotification(boolean force) {
        if (!notifsEnabled) {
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
        AllInOneState state = AllInOneState.INSTANCE;
        Intent openIntent = new Intent(this, AllInOneActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // The notification Stop action must NOT stop immediately: it opens
        // the app, which shows the same confirm dialog as the in-app button.
        Intent stopIntent = new Intent(this, AllInOneActivity.class);
        stopIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        stopIntent.putExtra(AllInOneActivity.EXTRA_CONFIRM_STOP, true);
        PendingIntent stopPi = PendingIntent.getActivity(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        StringBuilder text = new StringBuilder(stageText(state.currentStage));
        if (state.progressText != null && !state.progressText.isEmpty()) {
            text.append(" — ").append(state.progressText);
        }
        if (state.etaSeconds > 0) {
            text.append(" — ").append(getString(R.string.eta_format, formatEta(state.etaSeconds)));
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.aio_notif_title))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi);
        if (!notifsEnabled) {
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
        if (!notifsEnabled) {
            return;
        }
        Intent openIntent = new Intent(this, AllInOneActivity.class);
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
                    getString(R.string.aio_notif_channel),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    /** Internal control-flow signal for clean cancellation. */
    private static class CancelledSignal extends Exception {
    }
}
