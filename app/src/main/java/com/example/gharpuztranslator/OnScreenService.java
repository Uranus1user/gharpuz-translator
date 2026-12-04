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

import java.io.File;
import java.util.List;

/**
 * v1.1 feature 4 job: OCR the video's on-screen / hardsub texts and
 * translate them into cover patches (a PatchCueStore file the caller
 * reviews, then hands to AttachService). Started from PipelineActivity
 * or AttachActivity when the "also translate on-screen texts?" toggle
 * is on. Mirrors the other foreground services.
 */
public class OnScreenService extends Service {

    public static final String ACTION_START = "com.example.gharpuztranslator.OS_START";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.OS_STOP";

    public static final String EXTRA_VIDEO_URI = "os_video_uri";
    public static final String EXTRA_VIDEO_NAME = "os_video_name";
    public static final String EXTRA_SRC_LANG = "os_src_lang";
    public static final String EXTRA_TGT_LANG = "os_tgt_lang";
    public static final String EXTRA_TRANSLATE_MODE = "os_translate_mode";
    public static final String EXTRA_GGUF_PATH = "os_gguf_path";
    public static final String EXTRA_GGUF_MODEL_ID = "os_gguf_model_id";
    public static final String EXTRA_SCAN_AREA = "os_scan_area";

    private static final String CHANNEL_ID = "onscreen";
    private static final int NOTIF_ID_PROGRESS = 5001;
    private static final int NOTIF_ID_DONE = 5002;

    private volatile boolean cancelRequested;
    private Thread workerThread;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // v1.0: answer EVERY start with startForeground() first (see
        // ForegroundCompat); starts that are ignored below then stop the
        // service again unless a job is running.
        ForegroundCompat.start(this, NOTIF_ID_PROGRESS, buildProgressNotification(OnScreenState.INSTANCE.progressText));
        if (intent == null || (ACTION_STOP.equals(intent.getAction()) && !OnScreenState.INSTANCE.running)) {
            if (intent != null) {
                cancelRequested = true;
            }
            if (!OnScreenState.INSTANCE.running) {
                ForegroundCompat.stop(this);
            }
            return START_NOT_STICKY;
        }
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            cancelRequested = true;
            try {
                FFmpegKit.cancel();
            } catch (Throwable ignored) {
                // Best effort.
            }
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            OnScreenState state = OnScreenState.INSTANCE;
            if (state.running) {
                return START_NOT_STICKY;
            }
            cancelRequested = false;
            state.reset();
            state.running = true;
            state.stage = OnScreenState.STAGE_PROBING;
            state.progressText = getString(R.string.v11_os_stage_probe);
            state.touch();
            ForegroundCompat.start(this, NOTIF_ID_PROGRESS, buildProgressNotification(OnScreenState.INSTANCE.progressText));
            final Intent jobIntent = intent;
            workerThread = new Thread(() -> runJob(jobIntent), "onscreen-worker");
            workerThread.start();
        }
        if (!OnScreenState.INSTANCE.running) {
            ForegroundCompat.stop(this);
        }
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        ForegroundCompat.release(this);
        cancelRequested = true;
        try {
            FFmpegKit.cancel();
        } catch (Throwable ignored) {
            // Best effort.
        }
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        cancelRequested = true;
        try {
            FFmpegKit.cancel();
        } catch (Throwable ignored) {
            // Best effort.
        }
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    // ------------------------------------------------------------------ job

    private void runJob(Intent intent) {
        OnScreenState state = OnScreenState.INSTANCE;
        try {
            runOnScreen(intent);
        } catch (Throwable t) {
            if (cancelRequested) {
                cancelled();
            } else if (t instanceof UnsatisfiedLinkError) {
                fail(getString(R.string.v11_os_err_native));
            } else {
                fail(getString(R.string.v11_os_err_failed)
                        + " (" + t.getClass().getSimpleName() + ")");
            }
        } finally {
            state.running = false;
            state.touch();
            stopForeground(true);
            stopSelf();
        }
    }

    private void runOnScreen(Intent intent) throws Exception {
        OnScreenState state = OnScreenState.INSTANCE;
        String videoUriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        String srcLang = intent.getStringExtra(EXTRA_SRC_LANG);
        String tgtLang = intent.getStringExtra(EXTRA_TGT_LANG);
        int mode = intent.getIntExtra(EXTRA_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        String ggufPath = intent.getStringExtra(EXTRA_GGUF_PATH);
        String ggufModelId = intent.getStringExtra(EXTRA_GGUF_MODEL_ID);
        int scanArea = intent.getIntExtra(EXTRA_SCAN_AREA,
                HardsubOcr.SCAN_FULL_FRAME);
        if (srcLang == null || !LanguageList.isSupported(srcLang)) {
            srcLang = "en";
        }
        if (tgtLang == null || !LanguageList.isSupported(tgtLang)) {
            tgtLang = "fa";
        }
        if (videoUriStr == null || videoUriStr.isEmpty()) {
            fail(getString(R.string.err_no_video));
            return;
        }
        Uri videoUri = Uri.parse(videoUriStr);

        HardsubOcr.VideoInfo info = HardsubOcr.probe(this, videoUri);
        if (cancelRequested) {
            cancelled();
            return;
        }
        if (!info.hasVideo) {
            fail(getString(R.string.v11_os_err_no_video_stream));
            return;
        }

        state.stage = OnScreenState.STAGE_OCR;
        state.progressPct = 0;
        state.progressText = getString(R.string.v11_os_stage_ocr);
        state.touch();
        refreshNotification();

        List<HardsubCue> cues = HardsubOcr.runOcr(this, videoUri, info, scanArea,
                false, pct -> {
                    OnScreenState s = OnScreenState.INSTANCE;
                    s.progressPct = (int) (pct * 0.7);
                    s.touch();
                    refreshNotificationThrottled();
                }, () -> cancelRequested);
        if (cancelRequested) {
            cancelled();
            return;
        }

        File patchFile = patchFile();
        if (cues.isEmpty()) {
            PatchCueStore.save(patchFile, cues);
            state.cueCount = 0;
            state.patchPath = patchFile.getAbsolutePath();
            state.stage = OnScreenState.STAGE_READY;
            state.progressPct = 100;
            state.progressText = getString(R.string.v11_os_none_found);
            state.touch();
            showDoneNotification(state.progressText);
            return;
        }

        state.stage = OnScreenState.STAGE_TRANSLATING;
        state.progressText = getString(R.string.v11_os_stage_translate);
        state.touch();
        refreshNotification();

        if (srcLang.equals(tgtLang) || mode == PipelineService.TRANSLATE_NONE) {
            for (HardsubCue cue : cues) {
                cue.translatedText = cue.text;
            }
        } else {
            CueTranslator.Result result = CueTranslator.translateHardsubCues(
                    this, cues, mode, srcLang, tgtLang, ggufPath, ggufModelId,
                    AppPrefs.ggufFallbackEnabled(this),
                    (done, total) -> {
                        OnScreenState s = OnScreenState.INSTANCE;
                        s.progressPct = 70 + (total > 0 ? done * 30 / total : 30);
                        s.touch();
                        refreshNotificationThrottled();
                    }, () -> cancelRequested);
            if (result.cancelled || cancelRequested) {
                cancelled();
                return;
            }
            if (result.failed) {
                fail(getString(R.string.v11_os_err_translate));
                return;
            }
        }

        PatchCueStore.save(patchFile, cues);
        state.cueCount = cues.size();
        state.patchPath = patchFile.getAbsolutePath();
        state.stage = OnScreenState.STAGE_READY;
        state.progressPct = 100;
        state.progressText = getString(R.string.v11_os_ready_format, cues.size());
        state.touch();
        showDoneNotification(state.progressText);
    }

    private File patchFile() {
        File dir = new File(getCacheDir(), "onscreen");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, "patches.txt");
    }

    private void fail(String message) {
        OnScreenState state = OnScreenState.INSTANCE;
        state.stage = OnScreenState.STAGE_ERROR;
        state.errorText = message;
        state.progressText = message;
        state.touch();
        showDoneNotification(message);
    }

    private void cancelled() {
        OnScreenState state = OnScreenState.INSTANCE;
        state.stage = OnScreenState.STAGE_CANCELLED;
        state.progressText = getString(R.string.v11_os_cancelled);
        state.touch();
    }

    // ---------------------------------------------------------- notification

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, getString(R.string.v11_os_notif_channel),
                        NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private Notification buildProgressNotification(String text) {
        Intent stopIntent = new Intent(this, OnScreenService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 5003, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        OnScreenState state = OnScreenState.INSTANCE;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_watermelon)
                .setContentTitle(getString(R.string.v11_os_notif_title))
                .setContentText(text)
                .setProgress(100, Math.max(0, Math.min(100, state.progressPct)), false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(R.drawable.ic_stop, getString(R.string.btn_pipe_stop),
                        stopPending)
                .build();
    }

    private long lastNotifMs;

    private void refreshNotification() {
        lastNotifMs = System.currentTimeMillis();
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIF_ID_PROGRESS,
                    buildProgressNotification(OnScreenState.INSTANCE.progressText));
        }
    }

    private void refreshNotificationThrottled() {
        if (System.currentTimeMillis() - lastNotifMs >= 500) {
            refreshNotification();
        }
    }

    private void showDoneNotification(String text) {
        if (!AppPrefs.pipeNotifsEnabled(this)) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_watermelon)
                .setContentTitle(getString(R.string.v11_os_notif_title))
                .setContentText(text)
                .setAutoCancel(true)
                .build();
        manager.notify(NOTIF_ID_DONE, notification);
    }
}
