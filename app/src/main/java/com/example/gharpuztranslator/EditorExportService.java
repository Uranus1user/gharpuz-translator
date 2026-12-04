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
import android.provider.MediaStore;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Exports the subtitle editor's work into a video (v1.0):
 * - soft subtitles: the edited SRT is muxed as a selectable track
 *   (mov_text in MP4, SubRip in MKV); video and audio are copied.
 * - hard subtitles: the cues are rendered into the picture with libass
 *   using the chosen style and font (bundled or imported).
 *
 * The file is written to Movies/GharpuzTranslator through MediaStore.
 * Progress is FFmpeg's processed time against the video duration,
 * shown in the editor and in the notification, with a Cancel action.
 */
public class EditorExportService extends Service {

    public static final String ACTION_START = "com.example.gharpuztranslator.EXPORT_START";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.EXPORT_STOP";

    public static final String EXTRA_VIDEO_URI = "ex_video_uri";
    public static final String EXTRA_SRT_PATH = "ex_srt_path";
    public static final String EXTRA_MODE = "ex_mode";
    public static final String EXTRA_CONTAINER = "ex_container";
    public static final String EXTRA_OUT_NAME = "ex_out_name";
    public static final String EXTRA_LANG = "ex_lang";
    public static final String EXTRA_ENCODER = "ex_encoder";

    public static final String MODE_SOFT = "soft";
    public static final String MODE_HARD = "hard";
    public static final String ENCODER_MPEG4 = "mpeg4";
    public static final String ENCODER_HW = "hw";

    private static final String CHANNEL_ID = "editor_export";
    private static final int NOTIF_ID = 2101;
    private static final int NOTIF_DONE_ID = 2102;

    private volatile boolean cancelRequested = false;
    private volatile long sessionId = -1;
    private final ProgressMeter meter = new ProgressMeter(1f);
    private long lastNotifAt = 0;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Every start through startForegroundService() must be answered
        // with startForeground() quickly, even when nothing will run,
        // or Android kills the app (ForegroundServiceDidNotStartInTime).
        goForeground();
        String action = intent == null ? null : intent.getAction();
        EditorExportState state = EditorExportState.INSTANCE;
        if (ACTION_STOP.equals(action)) {
            cancelRequested = true;
            long id = sessionId;
            if (id >= 0) {
                FFmpegKit.cancel(id);
            }
            if (!state.running) {
                stopSelfClean();
            }
            return START_NOT_STICKY;
        }
        if (intent == null || !ACTION_START.equals(action) || state.running) {
            if (!state.running) {
                stopSelfClean();
            }
            return START_NOT_STICKY;
        }
        cancelRequested = false;
        state.begin();
        meter.restart();
        final Intent job = intent;
        new Thread(() -> runJob(job), "editor-export").start();
        return START_NOT_STICKY;
    }

    private void goForeground() {
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());
    }

    private void stopSelfClean() {
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        ForegroundCompat.release(this);
        cancelRequested = true;
        long id = sessionId;
        if (id >= 0) {
            FFmpegKit.cancel(id);
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ job

    private void runJob(Intent intent) {
        EditorExportState state = EditorExportState.INSTANCE;
        Uri outUri = null;
        try {
            String videoStr = intent.getStringExtra(EXTRA_VIDEO_URI);
            String srtPath = intent.getStringExtra(EXTRA_SRT_PATH);
            boolean hard = MODE_HARD.equals(intent.getStringExtra(EXTRA_MODE));
            String container = "mkv".equals(intent.getStringExtra(EXTRA_CONTAINER))
                    && !hard ? "mkv" : "mp4";
            String lang = intent.getStringExtra(EXTRA_LANG);
            String encoder = intent.getStringExtra(EXTRA_ENCODER);
            String outName = intent.getStringExtra(EXTRA_OUT_NAME);
            if (videoStr == null || srtPath == null || !new File(srtPath).exists()) {
                fail(getString(R.string.ex_err_input));
                return;
            }
            Uri videoUri = Uri.parse(videoStr);
            if (outName == null || outName.trim().isEmpty()) {
                outName = "subtitled";
            }
            outName = outName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (!outName.toLowerCase(Locale.ROOT).endsWith("." + container)) {
                outName = outName + "." + container;
            }

            state.setText(getString(R.string.ex_status_probe));
            HardsubOcr.VideoInfo info = HardsubOcr.probe(this, videoUri);
            double durationSec = info == null ? -1 : info.durationSec;
            if (info == null || !info.hasVideo) {
                fail(getString(R.string.err_not_video));
                return;
            }

            // Inputs for the burn: font folder + ASS script with the style.
            String assPath = null;
            FontStore.Prepared font = null;
            if (hard) {
                state.setText(getString(R.string.ex_status_prepare));
                SubStyle style = SubStyle.load(this);
                font = FontStore.prepareForBurn(this, style.fontKey);
                List<TimelineView.TlCue> cues = SubtitleIO.parse(
                        SrtWriter.readFile(new File(srtPath)));
                String ass = SubtitleIO.toAss(cues, style, font.family,
                        info.displayW, info.displayH);
                File assFile = new File(new File(getCacheDir(), "export"), "burn.ass");
                SrtWriter.writeFile(assFile, ass);
                assPath = assFile.getAbsolutePath();
                Map<String, String> map = new HashMap<>();
                FFmpegKitConfig.setFontDirectory(this, font.dir.getAbsolutePath(), map);
            }

            // Output entry in Movies/GharpuzTranslator.
            OutFile out = createOutput(outName, "mp4".equals(container)
                    ? "video/mp4" : "video/x-matroska");
            if (out == null) {
                fail(getString(R.string.ex_err_output));
                return;
            }
            outUri = out.uri;
            state.outputUri = out.uri;
            state.outputLabel = out.label;
            state.outputName = outName;

            boolean ok = false;
            String lastError = "";
            final OutFile outF = out;
            // Arguments are built lazily per attempt: every SAF parameter
            // opens a file descriptor and can be used only once.
            final String assF = assPath;
            final FontStore.Prepared fontF = font;
            final HardsubOcr.VideoInfo infoF = info;
            final String containerF = container;
            final String langF = lang;
            List<java.util.concurrent.Callable<String[]>> attempts = new ArrayList<>();
            if (hard) {
                if (ENCODER_HW.equals(encoder)) {
                    attempts.add(() -> hardArgs(videoUri, assF, fontF, out, "hw", infoF));
                }
                attempts.add(() -> hardArgs(videoUri, assF, fontF, out, "mpeg4", infoF));
            } else {
                attempts.add(() -> softArgs(videoUri, srtPath, out, containerF, langF, true));
                attempts.add(() -> softArgs(videoUri, srtPath, out, containerF, langF, false));
            }
            for (int a = 0; a < attempts.size() && !ok; a++) {
                if (cancelRequested) {
                    break;
                }
                String[] args = attempts.get(a).call();
                if (args == null) {
                    lastError = getString(R.string.ex_err_output);
                    continue;
                }
                meter.restart();
                state.setText(getString(a == 0 ? (hard ? R.string.ex_status_burn
                        : R.string.ex_status_mux) : R.string.ex_status_retry));
                FFmpegSession session = runFfmpeg(args, durationSec);
                ReturnCode rc = session == null ? null : session.getReturnCode();
                if (cancelRequested || (rc != null && ReturnCode.isCancel(rc))) {
                    break;
                }
                if (rc != null && ReturnCode.isSuccess(rc)) {
                    ok = true;
                } else {
                    lastError = VideoOutput.lastLogLines(session, 5);
                }
            }
            if (cancelRequested) {
                deleteOutput(outUri);
                state.finish(EditorExportState.STAGE_CANCELLED, getString(R.string.ex_cancelled));
                return;
            }
            if (!ok) {
                deleteOutput(outUri);
                String msg = getString(R.string.ex_err_ffmpeg);
                if (!lastError.isEmpty()) {
                    msg = msg + "\n" + lastError;
                }
                fail(msg);
                return;
            }
            publishOutput(outUri);
            state.pct = 100;
            state.etaSec = 0;
            state.finish(EditorExportState.STAGE_DONE,
                    getString(R.string.ex_done, state.outputLabel));
            postDone(getString(R.string.ex_done_title),
                    getString(R.string.ex_done, state.outputLabel), outUri, container);
        } catch (Throwable t) {
            deleteOutput(outUri);
            if (cancelRequested) {
                state.finish(EditorExportState.STAGE_CANCELLED, getString(R.string.ex_cancelled));
            } else {
                fail(getString(R.string.ex_err_ffmpeg) + " (" + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : ": " + t.getMessage()) + ")");
            }
        } finally {
            sessionId = -1;
            stopSelfClean();
        }
    }

    private FFmpegSession runFfmpeg(String[] args, final double durationSec) {
        final EditorExportState state = EditorExportState.INSTANCE;
        FFmpegSession session = FFmpegSession.create(args, null, null, statistics -> {
            if (statistics == null || durationSec <= 0) {
                return;
            }
            double frac = statistics.getTime() / (durationSec * 1000.0);
            meter.setStageFraction(frac);
            state.pct = meter.percent();
            state.etaSec = meter.etaSeconds();
            state.touch();
            maybeNotify();
        });
        sessionId = session.getSessionId();
        if (durationSec <= 0) {
            state.pct = -1; // truly unknown length: indeterminate bar
            state.touch();
        }
        FFmpegKitConfig.ffmpegExecute(session);
        return session;
    }

    // ------------------------------------------------------------ commands

    private String[] softArgs(Uri videoUri, String srtPath, OutFile out,
                              String container, String lang, boolean copyAudio) {
        String safIn = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        String safOut = out.safParam();
        if (safIn == null || safOut == null) {
            return null;
        }
        boolean mp4 = "mp4".equals(container);
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i");
        a.add(safIn);
        a.add("-sub_charenc");
        a.add("UTF-8");
        a.add("-i");
        a.add(srtPath);
        a.add("-map");
        a.add("0:v:0");
        a.add("-map");
        a.add("0:a?");
        a.add("-map");
        a.add("1:0");
        a.add("-c:v");
        a.add("copy");
        a.add("-c:a");
        if (copyAudio) {
            a.add("copy");
        } else {
            a.add("aac");
            a.add("-b:a");
            a.add("192k");
        }
        a.add("-c:s");
        a.add(mp4 ? "mov_text" : "srt");
        a.add("-metadata:s:s:0");
        a.add("language=" + iso639(lang, !mp4));
        a.add("-disposition:s:0");
        a.add("default");
        a.add("-f");
        a.add(mp4 ? "mp4" : "matroska");
        a.add(safOut);
        return a.toArray(new String[0]);
    }

    private String[] hardArgs(Uri videoUri, String assPath, FontStore.Prepared font,
                              OutFile out, String encoder, HardsubOcr.VideoInfo info) {
        String safIn = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        String safOut = out.safParam();
        if (safIn == null || safOut == null) {
            return null;
        }
        StringBuilder vf = new StringBuilder();
        vf.append("subtitles='").append(AttachService.escapeFilterPath(assPath)).append("'");
        if (font != null) {
            vf.append(":fontsdir='").append(AttachService.escapeFilterPath(
                    font.dir.getAbsolutePath())).append("'");
        }
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i");
        a.add(safIn);
        a.add("-map");
        a.add("0:v:0");
        a.add("-map");
        a.add("0:a?");
        a.add("-vf");
        a.add(vf.toString());
        if ("hw".equals(encoder)) {
            long px = (long) Math.max(1, info.displayW) * Math.max(1, info.displayH);
            long bitrate = Math.max(2_000_000L, Math.min(16_000_000L, px * 4));
            a.add("-c:v");
            a.add("h264_mediacodec");
            a.add("-pix_fmt");
            a.add("nv12");
            a.add("-b:v");
            a.add(String.valueOf(bitrate));
        } else {
            a.add("-c:v");
            a.add("mpeg4");
            a.add("-q:v");
            a.add("2");
        }
        a.add("-c:a");
        a.add("aac");
        a.add("-b:a");
        a.add("192k");
        a.add("-f");
        a.add("mp4");
        a.add(safOut);
        return a.toArray(new String[0]);
    }

    /** ISO 639-2 code (B variant for Matroska, T for MP4). */
    static String iso639(String lang, boolean bibliographic) {
        String l = lang == null || lang.isEmpty() ? "fa" : lang;
        String t;
        try {
            t = new Locale(l).getISO3Language();
        } catch (Exception e) {
            t = "und";
        }
        if (t == null || t.isEmpty()) {
            t = "und";
        }
        if (bibliographic) {
            switch (t) {
                case "fas": return "per";
                case "deu": return "ger";
                case "fra": return "fre";
                case "zho": return "chi";
                case "ces": return "cze";
                case "nld": return "dut";
                case "ell": return "gre";
                case "hye": return "arm";
                case "kat": return "geo";
                case "ron": return "rum";
                case "slk": return "slo";
                case "sqi": return "alb";
                case "msa": return "may";
                case "mkd": return "mac";
                case "isl": return "ice";
                case "eus": return "baq";
                case "cym": return "wel";
                case "mya": return "bur";
                default: return t;
            }
        }
        return t;
    }

    // ------------------------------------------------------------ output

    private static final class OutFile {
        Uri uri;
        String label;
        Context context;

        String safParam() {
            try {
                // "wt" truncates, so a retry never leaves old bytes behind.
                return FFmpegKitConfig.getSafParameter(context, uri, "wt");
            } catch (Exception e) {
                return null;
            }
        }
    }

    private OutFile createOutput(String name, String mime) {
        OutFile out = new OutFile();
        out.context = this;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Video.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Video.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_MOVIES + "/GharpuzTranslator");
                cv.put(MediaStore.Video.Media.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    return null;
                }
                out.uri = uri;
                out.label = Environment.DIRECTORY_MOVIES + "/GharpuzTranslator/" + name;
            } else {
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                        "GharpuzTranslator");
                if (!dir.exists() && !dir.mkdirs()) {
                    return null;
                }
                File f = new File(dir, name);
                out.uri = FileProvider.getUriForFile(this,
                        "com.example.gharpuztranslator.fileprovider", f);
                out.label = f.getAbsolutePath();
                if (!f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.createNewFile();
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private void publishOutput(Uri uri) {
        if (uri == null || Build.VERSION.SDK_INT < 29) {
            return;
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.IS_PENDING, 0);
            getContentResolver().update(uri, cv, null, null);
        } catch (Exception ignored) {
            // The file stays hidden only on a very unusual failure.
        }
    }

    private void deleteOutput(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            getContentResolver().delete(uri, null, null);
        } catch (Exception ignored) {
            // Best effort.
        }
    }

    // ------------------------------------------------------------ state / notification

    private void fail(String message) {
        EditorExportState.INSTANCE.finish(EditorExportState.STAGE_ERROR, message);
        postDone(getString(R.string.ex_failed_title), message, null, null);
    }

    private void maybeNotify() {
        long now = System.currentTimeMillis();
        if (now - lastNotifAt < 1000) {
            return;
        }
        lastNotifAt = now;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildProgressNotification());
            } catch (Exception ignored) {
                // Notifications may be blocked; the editor still shows progress.
            }
        }
    }

    private Notification buildProgressNotification() {
        EditorExportState s = EditorExportState.INSTANCE;
        Intent open = new Intent(this, TimelineEditorActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, EditorExportService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = s.pct >= 0 ? getString(R.string.percent_format, s.pct) : s.text;
        if (s.etaSec > 0) {
            text = text + " · " + getString(R.string.ex_eta, ProgressMeter.formatEta(s.etaSec));
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_video)
                .setContentTitle(getString(R.string.ex_notif_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi)
                .addAction(R.drawable.ic_stop, getString(R.string.btn_cancel), stopPi)
                .setPriority(NotificationCompat.PRIORITY_LOW);
        if (s.pct >= 0) {
            b.setProgress(100, s.pct, false);
        } else {
            b.setProgress(0, 0, true);
        }
        return b.build();
    }

    private void postDone(String title, String text, Uri uri, String container) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_video)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true);
        if (uri != null) {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, "mkv".equals(container) ? "video/x-matroska" : "video/mp4");
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            b.setContentIntent(PendingIntent.getActivity(this, 2, view,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        try {
            nm.notify(NOTIF_DONE_ID, b.build());
        } catch (Exception ignored) {
            // Notifications may be blocked.
        }
    }

    static void createChannel(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        context.getString(R.string.ex_channel), NotificationManager.IMPORTANCE_LOW);
                nm.createNotificationChannel(ch);
            }
        }
    }
}
