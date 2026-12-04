package com.example.gharpuztranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.StatFs;
import android.provider.MediaStore;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import dev.ffmpegkit.llama.Llama;
import dev.ffmpegkit.llama.LlamaConfig;
import dev.ffmpegkit.llama.LlamaModel;
import dev.ffmpegkit.llama.LlamaResult;
import dev.ffmpegkit.whisper.Whisper;
import dev.ffmpegkit.whisper.WhisperConfig;
import dev.ffmpegkit.whisper.WhisperModel;
import dev.ffmpegkit.whisper.WhisperResult;
import dev.ffmpegkit.whisper.WhisperSegment;

/**
 * Foreground service that runs the video → subtitle pipeline in the
 * background: (optional model download) → audio extraction → whisper.cpp
 * speech recognition → optional translation → SRT save.
 *
 * The user can stop it from the app or from the notification. Swiping the
 * app away (onTaskRemoved) also stops it, per the user's requirement.
 */
public class PipelineService extends Service {

    public static final String ACTION_START_DOWNLOAD = "com.example.gharpuztranslator.START_DOWNLOAD";
    public static final String ACTION_START_PIPELINE = "com.example.gharpuztranslator.START_PIPELINE";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.STOP";

    public static final String EXTRA_MODEL_FILE = "model_file";
    public static final String EXTRA_VIDEO_URI = "video_uri";
    public static final String EXTRA_VIDEO_NAME = "video_name";
    public static final String EXTRA_WHISPER_LANG = "whisper_lang";
    public static final String EXTRA_TRANSLATE_MODE = "translate_mode";
    /** v7: ML Kit / GGUF language codes ("en", "fa", ...). */
    public static final String EXTRA_SRC_LANG = "src_lang";
    public static final String EXTRA_TGT_LANG = "tgt_lang";
    public static final String EXTRA_GGUF_PATH = "gguf_path";
    public static final String EXTRA_GGUF_MODEL_ID = "gguf_model_id";
    /** Value of EXTRA_GGUF_MODEL_ID for a user-picked .gguf file (strategy B). */
    public static final String GGUF_MODEL_CUSTOM = "custom";
    public static final String EXTRA_GGUF_FALLBACK = "gguf_fallback";
    public static final String EXTRA_PIPE_OUT_NAME = "pipe_out_name";
    public static final String EXTRA_PIPE_NOTIFS = "pipe_notifs";

    public static final int TRANSLATE_NONE = 0;
    public static final int TRANSLATE_MLKIT = 1;
    public static final int TRANSLATE_GGUF = 2;
    /** v6.3: GGUF mode split — 2 = downloaded catalog model, 3 = user's own file. */
    public static final int TRANSLATE_GGUF_CUSTOM = 3;

    private static final String CHANNEL_ID = "pipeline";
    private static final int NOTIF_ID = 1001;
    private static final int NOTIF_DONE_ID = 1002;

    private static final int CHUNK_SECONDS = 300; // 5-minute transcription chunks
    private static final long CHUNK_BYTES = (long) CHUNK_SECONDS * AudioExtractor.TARGET_SAMPLE_RATE * 2;

    // GGUF settings proven on the Galaxy A15 (same as TranslateActivity).
    private static final int GGUF_CONTEXT_SIZE = 1024;
    private static final int GGUF_MAX_TOKENS = 128;

    private Thread worker;
    private volatile boolean cancelRequested = false;
    private boolean pipeNotifs = true;
    private long stageStartMs = 0;
    // v1.0: weighted, monotonic overall progress + ETA for the whole job.
    private volatile ProgressMeter meter = new ProgressMeter(1f);
    private int[] stageSlots = new int[16];
    private volatile Thread chunkTicker;
    private long lastNotifAt = 0;
    private long jobStartMs = 0;
    // v1.1 thermal: asked once per job; the temperature check is throttled
    // to once per 30 s so a long subtitle does not hammer the binder.
    private boolean thermalAsked = false;
    private long lastThermalCheckMs = 0;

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
        if (intent == null || (ACTION_STOP.equals(intent.getAction()) && !PipelineState.INSTANCE.running)) {
            if (intent != null) {
                cancelRequested = true;
            }
            if (!PipelineState.INSTANCE.running) {
                ForegroundCompat.stop(this);
            }
            return START_NOT_STICKY;
        }
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            cancelRequested = true;
            PipelineState.INSTANCE.touch();
            return START_NOT_STICKY;
        }
        if (PipelineState.INSTANCE.running) {
            // One job at a time; ignore extra start requests.
            return START_NOT_STICKY;
        }
        cancelRequested = false;
        thermalAsked = false;
        lastThermalCheckMs = 0;
        pipeNotifs = intent.getBooleanExtra(EXTRA_PIPE_NOTIFS, true);
        jobStartMs = System.currentTimeMillis();
        PipelineState state = PipelineState.INSTANCE;
        state.reset();
        state.running = true;
        state.downloadOnly = ACTION_START_DOWNLOAD.equals(action);
        state.stage = PipelineState.STAGE_DOWNLOADING;
        state.touch();

        // Must call startForeground promptly after startForegroundService.
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());

        final Intent jobIntent = intent;
        worker = new Thread(() -> runJob(jobIntent), "pipeline-worker");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // User fully closed the app: stop the process (explicit requirement).
        cancelRequested = true;
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        ForegroundCompat.release(this);
        cancelRequested = true;
        stopForeground(true);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ jobs

    private void runJob(Intent intent) {
        PipelineState state = PipelineState.INSTANCE;
        try {
            if (ACTION_START_DOWNLOAD.equals(intent.getAction())) {
                String modelFile = intent.getStringExtra(EXTRA_MODEL_FILE);
                WhisperModelCatalog.Model model = WhisperModelCatalog.byFileName(modelFile);
                if (model == null) {
                    fail(getString(R.string.err_whisper_load));
                    return;
                }
                state.modelFileName = model.fileName;
                state.touch();
                setupMeter(new int[]{PipelineState.STAGE_DOWNLOADING}, new float[]{1f});
                downloadModel(model);
                if (cancelRequested) {
                    cancelled();
                    return;
                }
                state.stage = PipelineState.STAGE_DONE;
                state.progressPct = 100;
                state.progressText = getString(R.string.pipe_model_downloaded);
                state.etaSeconds = -1;
                state.touch();
                postDoneNotification(getString(R.string.pipe_model_downloaded), model.displayName);
            } else {
                runPipeline(intent);
            }
        } catch (CancelledSignal e) {
            // downloadModel() calls fail() before throwing on error paths;
            // don't overwrite that error state with "cancelled".
            if (state.stage != PipelineState.STAGE_ERROR) {
                cancelled();
            }
        } catch (Exception e) {
            if (cancelRequested) {
                cancelled();
            } else {
                fail(e.getMessage() != null ? e.getMessage() : getString(R.string.stage_error));
            }
        } finally {
            state.running = false;
            state.touch();
            stopForeground(true);
            stopSelf();
        }
    }

    private void runPipeline(Intent intent) throws Exception {
        PipelineState state = PipelineState.INSTANCE;
        String videoUriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        String videoName = intent.getStringExtra(EXTRA_VIDEO_NAME);
        String modelFile = intent.getStringExtra(EXTRA_MODEL_FILE);
        String whisperLang = intent.getStringExtra(EXTRA_WHISPER_LANG);
        int translateMode = intent.getIntExtra(EXTRA_TRANSLATE_MODE, TRANSLATE_NONE);
        // v7: language codes; "auto" speech resolves to the Translate
        // screen's source language for translation.
        String srcLang = intent.getStringExtra(EXTRA_SRC_LANG);
        if (srcLang == null || !LanguageList.isSupported(srcLang)) {
            srcLang = AppPrefs.getSourceLang(this);
        }
        String tgtLang = intent.getStringExtra(EXTRA_TGT_LANG);
        if (tgtLang == null || !LanguageList.isSupported(tgtLang)) {
            tgtLang = AppPrefs.getTargetLang(this);
        }
        String ggufPath = intent.getStringExtra(EXTRA_GGUF_PATH);
        String ggufModelId = intent.getStringExtra(EXTRA_GGUF_MODEL_ID);
        boolean ggufFallback = intent.getBooleanExtra(EXTRA_GGUF_FALLBACK, true);
        String pipeOutName = intent.getStringExtra(EXTRA_PIPE_OUT_NAME);

        if (videoUriStr == null || modelFile == null) {
            fail(getString(R.string.err_no_video));
            return;
        }
        Uri videoUri = Uri.parse(videoUriStr);
        WhisperModelCatalog.Model model = WhisperModelCatalog.byFileName(modelFile);
        if (model == null) {
            fail(getString(R.string.err_whisper_load));
            return;
        }

        // Stage 0: download the whisper model first if needed.
        File modelPath = new File(new File(getFilesDir(), "models"), model.fileName);
        boolean needDownload = !modelPath.exists() || modelPath.length() != model.sizeBytes;
        boolean willTranslate = translateMode != TRANSLATE_NONE;
        // v1.0: one overall bar. Weights reflect typical time on a phone:
        // transcription dominates; GGUF translation is slow too.
        setupMeter(new int[]{PipelineState.STAGE_DOWNLOADING, PipelineState.STAGE_EXTRACTING,
                        PipelineState.STAGE_TRANSCRIBING, PipelineState.STAGE_TRANSLATING,
                        PipelineState.STAGE_SAVING},
                new float[]{needDownload ? 15f : 0f, 6f, 66f,
                        willTranslate ? (translateMode == TRANSLATE_MLKIT ? 8f : 25f) : 0f, 1f});
        if (needDownload) {
            state.modelFileName = model.fileName;
            state.touch();
            downloadModel(model);
            if (cancelRequested) {
                throw new CancelledSignal();
            }
        }

        File workDir = new File(getCacheDir(), "pipeline");
        if (!workDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            workDir.mkdirs();
        }
        File audioWav = new File(workDir, "audio.wav");
        File chunkWav = new File(workDir, "chunk.wav");

        try {
            // Stage 1: extract audio.
            beginStage(PipelineState.STAGE_EXTRACTING);
            try {
                AudioExtractor.extract(this, videoUri, audioWav,
                        (decodedUs, durationUs) -> {
                            int pct = -1;
                            if (durationUs > 0) {
                                pct = (int) Math.min(100, decodedUs * 100 / durationUs);
                            }
                            updateProgress(pct, pct >= 0
                                    ? getString(R.string.percent_format, pct) : "");
                        },
                        () -> cancelRequested);
            } catch (AudioExtractor.NoAudioTrackException e) {
                fail(getString(R.string.err_no_audio_track));
                return;
            } catch (AudioExtractor.CancelledException e) {
                throw new CancelledSignal();
            } catch (Exception e) {
                if (cancelRequested) {
                    throw new CancelledSignal();
                }
                fail(getString(R.string.err_audio_decode));
                return;
            }
            if (cancelRequested) {
                throw new CancelledSignal();
            }

            // Stage 2: transcribe in chunks.
            beginStage(PipelineState.STAGE_TRANSCRIBING);
            List<SrtCue> cues = transcribe(audioWav, chunkWav, modelPath,
                    whisperLang != null ? whisperLang : "auto");
            if (cues == null) {
                return; // fail() already called
            }
            if (cancelRequested) {
                throw new CancelledSignal();
            }
            if (cues.isEmpty()) {
                fail(getString(R.string.err_no_speech));
                return;
            }

            // Stage 3: optional translation. Cancellation here still saves
            // whatever was translated so far.
            if (translateMode == TRANSLATE_MLKIT) {
                beginStage(PipelineState.STAGE_TRANSLATING);
                translateWithMlKit(cues, srcLang, tgtLang);
            } else if (translateMode == TRANSLATE_GGUF
                    || translateMode == TRANSLATE_GGUF_CUSTOM) {
                beginStage(PipelineState.STAGE_TRANSLATING);
                translateWithGguf(cues, srcLang, tgtLang, ggufPath, ggufFallback, ggufModelId);
            }

            // Stage 4: save.
            beginStage(PipelineState.STAGE_SAVING);
            updateProgress(-1, "");
            String outName = (pipeOutName == null || pipeOutName.isEmpty())
                    ? outputName(videoName, translateMode, tgtLang, whisperLang)
                    : SubtitleFileName.sanitize(pipeOutName,
                            outputName(videoName, translateMode, tgtLang, whisperLang));
            saveSrt(cues, outName);

            state.stage = PipelineState.STAGE_DONE;
            state.progressPct = 100;
            state.progressText = "";
            state.etaSeconds = -1;
            state.resultName = outName;
            state.touch();
            String engineName;
            if (translateMode == TRANSLATE_MLKIT) {
                engineName = "ML Kit";
            } else if (translateMode == TRANSLATE_GGUF
                    || translateMode == TRANSLATE_GGUF_CUSTOM) {
                engineName = ggufPath != null ? new File(ggufPath).getName() : "GGUF";
            } else {
                engineName = getString(R.string.pipe_tr_none);
            }
            HistoryStore.add(this, HistoryStore.KIND_PIPELINE,
                    videoName == null ? "" : videoName, engineName, srcLang, tgtLang,
                    cues.size(), (System.currentTimeMillis() - jobStartMs) / 1000, outName);
            postDoneNotification(getString(R.string.notif_done_title),
                    getString(R.string.notif_done_text, outName));
        } finally {
            //noinspection ResultOfMethodCallIgnored
            audioWav.delete();
            //noinspection ResultOfMethodCallIgnored
            chunkWav.delete();
        }
    }

    // -------------------------------------------------------------- download

    private void downloadModel(WhisperModelCatalog.Model model) throws Exception {
        beginStage(PipelineState.STAGE_DOWNLOADING);
        updateProgress(0, getString(R.string.pipe_downloading_model, model.displayName));

        File dir = new File(getFilesDir(), "models");
        if (!dir.exists() && !dir.mkdirs()) {
            fail(getString(R.string.err_download_failed));
            throw new CancelledSignal();
        }
        File dest = new File(dir, model.fileName);
        if (dest.exists() && dest.length() == model.sizeBytes) {
            updateProgress(100, "");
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
                    if (cancelRequested) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        throw new CancelledSignal();
                    }
                    out.write(buffer, 0, read);
                    downloaded += read;
                    int pct = (int) Math.min(100, downloaded * 100 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        updateProgress(pct, getString(R.string.percent_format, pct));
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
        updateProgress(100, "");
    }

    // ---------------------------------------------------------- transcription

    /** Returns cues, or null when fail() was already called. */
    private List<SrtCue> transcribe(File audioWav, File chunkWav, File modelPath, String lang)
            throws Exception {
        WhisperModel whisperModel;
        try {
            whisperModel = SuspendAwait.await(cont ->
                    Whisper.INSTANCE.loadModel(this, modelPath.getAbsolutePath(), cont));
        } catch (Exception e) {
            if (cancelRequested) {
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
            // v1.0: whisper has no progress callback, so inside a chunk the
            // bar advances by the measured speed of the chunks already done
            // (capped at 95% of the chunk until it really finishes).
            final long[] chunkStart = {System.currentTimeMillis()};
            final long[] doneMsTotal = {0};
            final int[] chunkIndex = {0};
            final int chunksF = numChunks;
            Thread ticker = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    int idx = chunkIndex[0];
                    if (idx <= 0 || idx >= chunksF) {
                        continue; // no speed measured yet
                    }
                    double avg = doneMsTotal[0] / (double) idx;
                    double inChunk = Math.min(0.95,
                            (System.currentTimeMillis() - chunkStart[0]) / Math.max(1.0, avg));
                    updateProgressFraction((idx + inChunk) / chunksF, null);
                }
            }, "whisper-progress");
            ticker.setDaemon(true);
            chunkTicker = ticker;
            ticker.start();
            for (int i = 0; i < numChunks; i++) {
                if (cancelRequested) {
                    throw new CancelledSignal();
                }
                chunkIndex[0] = i;
                chunkStart[0] = System.currentTimeMillis();
                updateProgress(i * 100 / numChunks,
                        getString(R.string.pipe_progress_chunks, i + 1, numChunks));
                writeChunk(audioWav, chunkWav, i, dataBytes);
                WhisperResult result;
                try {
                    result = SuspendAwait.await(cont ->
                            Whisper.INSTANCE.transcribe(whisperModel,
                                    chunkWav.getAbsolutePath(), config, cont));
                } catch (Exception e) {
                    if (cancelRequested) {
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
                        cue.timestampLine = formatTimestamp(start) + " --> " + formatTimestamp(end);
                        cue.textLines.add(text);
                        cues.add(cue);
                    }
                }
                doneMsTotal[0] += System.currentTimeMillis() - chunkStart[0];
                chunkIndex[0] = i + 1;
                chunkStart[0] = System.currentTimeMillis();
                updateProgressFraction((i + 1) / (double) numChunks,
                        getString(R.string.pipe_progress_chunks, i + 1, numChunks));
            }
            return cues;
        } finally {
            Thread t = chunkTicker;
            if (t != null) {
                t.interrupt();
                chunkTicker = null;
            }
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

    private static String formatTimestamp(long ms) {
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long milli = ms % 1000;
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, milli);
    }

    // ------------------------------------------------------------ translation

    /**
     * v7: sentence-aware — each cue is translated as one whole sentence
     * (lines joined with a space); the old per-line path is the fallback
     * when the whole-cue translation comes back empty.
     * @return true when cancelled mid-translation (partial result kept).
     */
    // v1.1 thermal handling. The phone's temperature is checked at cue
    // boundaries during translation (throttled to once per 30 s). When
    // the phone is hot the work PAUSES here and waits for the user's
    // decision in the PipelineActivity dialog. The model is NEVER
    // switched automatically: THERMAL_SWITCH_MODEL is only returned
    // when the user tapped "switch to a lighter model" in that dialog.
    private static final int THERMAL_PROCEED = 0;
    private static final int THERMAL_SWITCH_MODEL = 1;
    private static final int THERMAL_STOP = 2;

    private int thermalPauseIfHot(boolean isGgufJob, String currentGgufPath) {
        long now = System.currentTimeMillis();
        if (now - lastThermalCheckMs < 30000) {
            return THERMAL_PROCEED;
        }
        lastThermalCheckMs = now;
        if (thermalAsked) {
            return THERMAL_PROCEED;
        }
        if (AppPrefs.thermalDialogHidden(this)) {
            // The user ticked "Don't show again": just keep going as-is.
            return THERMAL_PROCEED;
        }
        if (!DeviceScan.isHot(this)) {
            return THERMAL_PROCEED;
        }
        thermalAsked = true;
        PipelineState state = PipelineState.INSTANCE;
        state.thermalMlKit = !isGgufJob;
        state.thermalLowerPath = "";
        if (isGgufJob && currentGgufPath != null) {
            File current = new File(currentGgufPath);
            GgufModelCatalog.Model lower = DeviceScan.lowerModelThan(
                    this, current.getName(), current.length());
            if (lower != null) {
                state.thermalLowerPath = new File(
                        new File(getFilesDir(), "models"), lower.fileName)
                        .getAbsolutePath();
            }
        }
        state.thermalHot = true;
        state.thermalDecision = PipelineState.THERMAL_UNDECIDED;
        state.touch();
        long waitStart = System.currentTimeMillis();
        while (!cancelRequested) {
            int decision = state.thermalDecision;
            if (decision == PipelineState.THERMAL_KEEP) {
                state.thermalHot = false;
                state.touch();
                return THERMAL_PROCEED;
            }
            if (decision == PipelineState.THERMAL_SWITCH) {
                state.thermalHot = false;
                state.touch();
                return THERMAL_SWITCH_MODEL;
            }
            // No answer yet. The user may be away from the app: do not
            // stall the job forever — after 2 minutes the work continues
            // as-is (never an automatic switch). When the user went to
            // download a lighter model, wait up to 15 minutes instead.
            long waited = System.currentTimeMillis() - waitStart;
            long limit = (decision == PipelineState.THERMAL_WAIT_DOWNLOAD)
                    ? 15L * 60L * 1000L : 2L * 60L * 1000L;
            if (waited > limit) {
                state.thermalHot = false;
                state.thermalDecision = PipelineState.THERMAL_KEEP;
                state.touch();
                return THERMAL_PROCEED;
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return THERMAL_STOP;
            }
        }
        return THERMAL_STOP;
    }

    /**
     * Releases the current GGUF model and loads the lighter one the user
     * picked in the thermal dialog. On failure the original model is
     * reloaded; if that fails too, null is returned and the caller aborts
     * the job (the partial result is kept and saved).
     */
    private LlamaModel switchGgufModel(LlamaModel oldModel, String oldPath,
                                       String lowerPath, int threads, int ggufStyle) {
        try {
            Llama.INSTANCE.releaseModel(oldModel);
        } catch (Throwable ignored) {
        }
        try {
            float temperature = GgufPromptBuilder.temperatureFor(
                    ggufStyle, new File(lowerPath).getName());
            LlamaConfig config = new LlamaConfig(
                    GGUF_CONTEXT_SIZE, threads, 0, temperature, 0.9f, 40, -1);
            return SuspendAwait.await(cont ->
                    Llama.INSTANCE.loadModel(lowerPath, config, cont));
        } catch (Exception e) {
            try {
                float temperature = GgufPromptBuilder.temperatureFor(
                        ggufStyle, new File(oldPath).getName());
                LlamaConfig config = new LlamaConfig(
                        GGUF_CONTEXT_SIZE, threads, 0, temperature, 0.9f, 40, -1);
                return SuspendAwait.await(cont ->
                        Llama.INSTANCE.loadModel(oldPath, config, cont));
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private boolean translateWithMlKit(List<SrtCue> cues, String srcLang, String tgtLang) {
        TranslatorOptions options = new TranslatorOptions.Builder()
                .setSourceLanguage(srcLang)
                .setTargetLanguage(tgtLang)
                .build();
        Translator translator = Translation.getClient(options);
        try {
            Tasks.await(translator.downloadModelIfNeeded(
                    new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancelRequested) {
                    return true;
                }
                // v1.1 thermal: pause at a cue boundary when the phone
                // is hot; the ML Kit dialog only offers to keep going
                // after a cooling pause (no model to switch to).
                int thermal = thermalPauseIfHot(false, null);
                if (thermal == THERMAL_STOP) {
                    return true;
                }
                SrtCue cue = cues.get(i);
                List<String> strippedLines = new ArrayList<>();
                for (String line : cue.textLines) {
                    strippedLines.add(SrtParser.stripTags(line));
                }
                String sentence = String.join(" ", strippedLines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedLines.addAll(strippedLines);
                } else {
                    String translated = null;
                    try {
                        String r = Tasks.await(translator.translate(sentence),
                                2, TimeUnit.MINUTES);
                        if (r != null && !r.trim().isEmpty()) {
                            translated = r.trim();
                        }
                    } catch (Exception ignored) {
                        // Fall back to per-line below.
                    }
                    if (translated == null) {
                        String block = mlKitTranslateBlock(translator, strippedLines);
                        for (String l : block.split("\n")) {
                            String t = l.trim();
                            if (!t.isEmpty()) {
                                cue.translatedLines.add(t);
                            }
                        }
                        if (cue.translatedLines.isEmpty()) {
                            cue.translatedLines.addAll(strippedLines);
                        }
                    } else {
                        cue.translatedLines.add(translated);
                    }
                }
                SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
                updateProgress((i + 1) * 100 / total,
                        getString(R.string.progress_format, i + 1, total));
            }
            return false;
        } catch (Exception e) {
            // Model download failed etc.: keep the transcription untranslated.
            for (SrtCue cue : cues) {
                cue.translatedLines.clear();
            }
            return cancelRequested;
        } finally {
            translator.close();
        }
    }

    /**
     * v7.1: sentence-aware GGUF — cue lines joined with a space. The
     * previous cue is still computed and passed, but the prompt builder
     * only uses it when the user picked the CONTEXT style (v7 sent it
     * in the default path and the model translated the context line
     * itself). The old newline block is tried once when the sentence
     * form comes back empty.
     * @return true when cancelled mid-translation (partial result kept).
     */
    private boolean translateWithGguf(List<SrtCue> cues, String srcLang, String tgtLang,
                                      String ggufPath, boolean ggufFallback,
                                      String ggufModelId) {
        if (ggufPath == null) {
            return false;
        }
        LlamaModel model;
        int ggufStyle = AppPrefs.getGgufStyle(this);
        int ggufThreads = Math.min(4, Runtime.getRuntime().availableProcessors());
        try {
            int threads = ggufThreads;
            // Temperature is fixed at load time: the selected style
            // decides it (STRICT is greedy, 0.0), otherwise the model
            // carries its own (MiLMMT-46 is greedy, 0.0); user-picked
            // files use 0.7.
            float temperature = GgufPromptBuilder.temperatureFor(
                    ggufStyle, new File(ggufPath).getName());
            LlamaConfig config = new LlamaConfig(
                    GGUF_CONTEXT_SIZE, threads, 0, temperature, 0.9f, 40, -1);
            final String modelPath = ggufPath;
            model = SuspendAwait.await(cont ->
                    Llama.INSTANCE.loadModel(modelPath, config, cont));
        } catch (Exception e) {
            return cancelRequested;
        }

        Translator fallbackTranslator = null;
        // v6.3: explicit per-model prompt format. A downloaded catalog
        // model uses its documented format (by model id); a user file
        // ("custom") falls back to formatForFile, which is strategy B
        // for any file that is not in the catalog.
        int promptFormat;
        if (ggufModelId != null && !GGUF_MODEL_CUSTOM.equals(ggufModelId)) {
            GgufModelCatalog.Model catalogModel =
                    GgufModelCatalog.byFileName(ggufModelId);
            promptFormat = catalogModel != null ? catalogModel.format
                    : GgufModelCatalog.formatForFile(new File(ggufPath).getName());
        } else {
            promptFormat = GgufModelCatalog.formatForFile(new File(ggufPath).getName());
        }
        try {
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancelRequested) {
                    return true;
                }
                // v1.1 thermal: pause at a cue boundary when the phone
                // is hot. A switch only happens here when the user tapped
                // it in the dialog — never automatically.
                int thermal = thermalPauseIfHot(true, ggufPath);
                if (thermal == THERMAL_STOP) {
                    return true;
                }
                if (thermal == THERMAL_SWITCH_MODEL) {
                    String lowerPath = PipelineState.INSTANCE.thermalLowerPath;
                    if (lowerPath != null && !lowerPath.isEmpty()
                            && !lowerPath.equals(ggufPath)) {
                        LlamaModel newModel = switchGgufModel(
                                model, ggufPath, lowerPath, ggufThreads, ggufStyle);
                        if (newModel == null) {
                            return true;
                        }
                        model = newModel;
                        ggufPath = lowerPath;
                        promptFormat = GgufModelCatalog.formatForFile(
                                new File(lowerPath).getName());
                    }
                }
                SrtCue cue = cues.get(i);
                List<String> strippedLines = new ArrayList<>();
                for (String line : cue.textLines) {
                    strippedLines.add(SrtParser.stripTags(line));
                }
                String sentence = String.join(" ", strippedLines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedLines.addAll(strippedLines);
                } else {
                    // Previous cue's source text; the prompt builder uses
                    // it only for the CONTEXT style.
                    String prevCue = null;
                    if (i > 0) {
                        List<String> prevLines = new ArrayList<>();
                        for (String line : cues.get(i - 1).textLines) {
                            prevLines.add(SrtParser.stripTags(line));
                        }
                        prevCue = String.join(" ", prevLines);
                    }
                    String out = ggufTranslateBlock(model, sentence, prevCue,
                            srcLang, tgtLang, false, promptFormat, ggufStyle);
                    if (isRefusal(out)) {
                        out = ggufTranslateBlock(model, sentence, prevCue,
                                srcLang, tgtLang, true, promptFormat, ggufStyle);
                    }
                    if (isRefusal(out)) {
                        // Sentence form failed: try the old newline block once.
                        String block = String.join("\n", strippedLines);
                        out = ggufTranslateBlock(model, block, prevCue,
                                srcLang, tgtLang, false, promptFormat, ggufStyle);
                    }
                    if (isRefusal(out) && ggufFallback) {
                        if (fallbackTranslator == null) {
                            TranslatorOptions options = new TranslatorOptions.Builder()
                                    .setSourceLanguage(srcLang)
                                    .setTargetLanguage(tgtLang)
                                    .build();
                            fallbackTranslator = Translation.getClient(options);
                        }
                        out = mlKitTranslateBlock(fallbackTranslator, strippedLines);
                    }
                    if (out == null || out.isEmpty()) {
                        cue.translatedLines.addAll(strippedLines);
                    } else {
                        for (String l : out.split("\n")) {
                            String t = l.trim();
                            if (!t.isEmpty()) {
                                cue.translatedLines.add(t);
                            }
                        }
                        if (cue.translatedLines.isEmpty()) {
                            cue.translatedLines.addAll(strippedLines);
                        }
                    }
                }
                SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
                updateProgress((i + 1) * 100 / total,
                        getString(R.string.progress_format, i + 1, total));
            }
            return false;
        } finally {
            if (fallbackTranslator != null) {
                fallbackTranslator.close();
            }
            try {
                Llama.INSTANCE.releaseModel(model);
            } catch (Throwable ignored) {
                // Best effort.
            }
        }
    }

    private String ggufTranslateBlock(LlamaModel model, String block, String prevCue,
                                      String srcLang, String tgtLang,
                                      boolean strongRetry, int promptFormat, int ggufStyle) {
        // Per-model prompt (catalog models use their documented format;
        // user-picked files keep phone-proven strategy B) + the style
        // the user picked in Settings.
        String prompt = GgufPromptBuilder.buildPrompt(
                promptFormat, srcLang, tgtLang, block, prevCue, strongRetry, ggufStyle);
        try {
            LlamaResult result = SuspendAwait.await(cont ->
                    Llama.INSTANCE.complete(model, prompt, "", GGUF_MAX_TOKENS, cont));
            return GgufPromptBuilder.cleanOutput(
                    result.getText() == null ? "" : result.getText(), srcLang, tgtLang);
        } catch (Exception e) {
            return "";
        }
    }

    private String mlKitTranslateBlock(Translator translator, List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (!SrtParser.hasLetter(line)) {
                out.add(line);
                continue;
            }
            String translated = line;
            try {
                String r = Tasks.await(translator.translate(line), 2, TimeUnit.MINUTES);
                if (r != null && !r.trim().isEmpty()) {
                    translated = r.trim();
                }
            } catch (Exception ignored) {
                // Keep original.
            }
            out.add(translated);
        }
        return String.join("\n", out);
    }

    private static boolean isRefusal(String cleaned) {
        if (cleaned == null || cleaned.isEmpty()) {
            return true;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        String[] markers = {"i can't", "i cannot", "i'm sorry", "i am sorry",
                "as an ai", "i won't",
                "نمی‌توانم", "نمیتوانم", "متأسفم", "متاسفم", "نمی‌تونم"};
        for (String m : markers) {
            if (lower.contains(m)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------- save

    private String outputName(String videoName, int translateMode,
                              String tgtLang, String whisperLang) {
        String base = "subtitle";
        if (videoName != null && !videoName.isEmpty()) {
            base = videoName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
        }
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (base.isEmpty()) {
            base = "subtitle";
        }
        String suffix;
        if (translateMode != TRANSLATE_NONE) {
            // v7: target-language suffix (e.g. _fa, _de, _ja).
            suffix = "_" + tgtLang;
        } else if (LanguageList.isSupported(whisperLang)) {
            suffix = "_" + whisperLang;
        } else {
            suffix = "_sub";
        }
        return base + suffix + ".srt";
    }

    private void saveSrt(List<SrtCue> cues, String outName) throws IOException {
        String content = SrtParser.serialize(cues);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);

        // Always keep a copy inside the app.
        File dir = new File(getFilesDir(), "subtitles");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(new File(dir, outName))) {
            out.write(bytes);
        }

        // Public copy in Downloads/GharpuzTranslator.
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, outName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/GharpuzTranslator");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri != null) {
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out != null) {
                        out.write(bytes);
                    }
                }
                cv.clear();
                cv.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, cv, null, null);
            }
        } else {
            File pubDir = new File(
                    getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "GharpuzTranslator");
            if (!pubDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                pubDir.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(new File(pubDir, outName))) {
                out.write(bytes);
            }
        }
    }

    // ------------------------------------------------------------- state/notif

    private void setupMeter(int[] stages, float[] weights) {
        meter = new ProgressMeter(weights);
        java.util.Arrays.fill(stageSlots, -1);
        for (int i = 0; i < stages.length; i++) {
            if (stages[i] >= 0 && stages[i] < stageSlots.length) {
                stageSlots[stages[i]] = i;
            }
        }
    }

    private void beginStage(int stage) {
        stageStartMs = System.currentTimeMillis();
        PipelineState state = PipelineState.INSTANCE;
        int slot = stage >= 0 && stage < stageSlots.length ? stageSlots[stage] : -1;
        if (slot >= 0) {
            meter.beginStage(slot);
        }
        state.stage = stage;
        state.progressPct = meter.percent();
        state.progressText = "";
        state.etaSeconds = meter.etaSeconds();
        state.touch();
        refreshNotification(true);
    }

    /**
     * {@code pct} is the progress INSIDE the current stage (0..100, -1 =
     * unknown). The state shows the weighted overall value (never going
     * back) with the stage detail in the text, and an ETA for the job.
     */
    private void updateProgress(int pct, String text) {
        PipelineState state = PipelineState.INSTANCE;
        if (pct >= 0) {
            meter.setStageFraction(pct / 100.0);
        }
        state.progressPct = meter.percent();
        state.progressText = text != null ? text : "";
        state.etaSeconds = meter.etaSeconds();
        state.touch();
        refreshNotification(false);
    }

    /** Fractional stage progress (used by the transcription ticker). */
    private void updateProgressFraction(double fraction, String text) {
        meter.setStageFraction(fraction);
        PipelineState state = PipelineState.INSTANCE;
        state.progressPct = meter.percent();
        if (text != null) {
            state.progressText = text;
        }
        state.etaSeconds = meter.etaSeconds();
        state.touch();
        refreshNotification(false);
    }

    private void fail(String message) {
        PipelineState state = PipelineState.INSTANCE;
        state.stage = PipelineState.STAGE_ERROR;
        state.errorText = message;
        state.etaSeconds = -1;
        state.touch();
        postDoneNotification(getString(R.string.notif_error_title), message);
    }

    private void cancelled() {
        PipelineState state = PipelineState.INSTANCE;
        state.stage = PipelineState.STAGE_CANCELLED;
        state.etaSeconds = -1;
        state.touch();
    }

    private String stageText(int stage) {
        switch (stage) {
            case PipelineState.STAGE_DOWNLOADING:
                return getString(R.string.stage_downloading);
            case PipelineState.STAGE_EXTRACTING:
                return getString(R.string.stage_extracting);
            case PipelineState.STAGE_TRANSCRIBING:
                return getString(R.string.stage_transcribing);
            case PipelineState.STAGE_TRANSLATING:
                return getString(R.string.stage_translating);
            case PipelineState.STAGE_SAVING:
                return getString(R.string.stage_saving);
            default:
                return getString(R.string.notif_title);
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
        PipelineState state = PipelineState.INSTANCE;
        Intent openIntent = new Intent(this, PipelineActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // The notification Stop action must NOT stop immediately: it opens
        // the app, which shows the same confirm dialog as the in-app button.
        Intent stopIntent = new Intent(this, PipelineActivity.class);
        stopIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        stopIntent.putExtra(PipelineActivity.EXTRA_CONFIRM_STOP, true);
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
                .setContentTitle(getString(R.string.notif_title))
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
        Intent openIntent = new Intent(this, PipelineActivity.class);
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
                    getString(R.string.notif_channel_name),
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

    /** Helper for PipelineActivity: whether a whisper model file is fully downloaded. */
    public static boolean isModelDownloaded(Context context, WhisperModelCatalog.Model model) {
        File f = new File(new File(context.getFilesDir(), "models"), model.fileName);
        return f.exists() && f.length() == model.sizeBytes;
    }

    public static File modelFile(Context context, WhisperModelCatalog.Model model) {
        return new File(new File(context.getFilesDir(), "models"), model.fileName);
    }
}
