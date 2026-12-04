package com.example.gharpuztranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.documentfile.provider.DocumentFile;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.MediaInformationSession;
import com.arthenica.ffmpegkit.ReturnCode;
import com.arthenica.ffmpegkit.StreamInformation;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Foreground service that attaches an SRT subtitle to a video (v6):
 * soft sub (mux as a switchable track, video untouched) or hard sub
 * (burn into the picture with the libass subtitles filter).
 *
 * Engine: dev.ffmpegkit-maintained:ffmpeg-kit-video:6.0.3 (verified on
 * Maven Central 2026-11-24: AAR 24,248,063 bytes, minSdk 24, LGPL,
 * libass + subtitles filter present, mov_text/subrip encoders present).
 * libx264 is NOT in this LGPL package (x264 is GPL-only), so hard subs
 * re-encode with the native mpeg4 encoder (-q:v 3) instead of libx264.
 *
 * Video and output go through FFmpegKit's SAF protocol
 * (getSafParameterForRead / getSafParameterForWrite), so no whole-video
 * copy is needed; only the small SRT is copied into the app cache.
 * The user can stop it from the app or from the notification (confirm
 * dialog in the app, same rule as the pipeline). Swiping the app away
 * (onTaskRemoved) also stops it.
 */
public class AttachService extends Service {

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

    public static final String ACTION_START_ATTACH = "com.example.gharpuztranslator.START_ATTACH";
    public static final String ACTION_STOP = "com.example.gharpuztranslator.STOP_ATTACH";

    public static final String EXTRA_VIDEO_URI = "attach_video_uri";
    public static final String EXTRA_VIDEO_NAME = "attach_video_name";
    public static final String EXTRA_SRT_PATH = "attach_srt_path";
    public static final String EXTRA_SRT_URI = "attach_srt_uri";
    public static final String EXTRA_SRT_NAME = "attach_srt_name";
    public static final String EXTRA_MODE = "attach_mode";
    public static final String EXTRA_CONTAINER = "attach_container";
    public static final String EXTRA_OUT_FOLDER_URI = "attach_out_folder_uri";
    public static final String EXTRA_OUT_NAME = "attach_out_name";
    public static final String EXTRA_SUB_SIZE = "attach_sub_size";
    public static final String EXTRA_SUB_COLOR = "attach_sub_color";
    public static final String EXTRA_SUB_OUTLINE = "attach_sub_outline";
    public static final String EXTRA_SUB_POSITION = "attach_sub_position";
    public static final String EXTRA_SUB_FONT = "attach_sub_font";
    public static final String EXTRA_SOFT_LANG = "attach_soft_lang";
    public static final String EXTRA_SOFT_TITLE = "attach_soft_title";
    public static final String EXTRA_SOFT_DEFAULT = "attach_soft_default";
    public static final String EXTRA_SOFT_FORCED = "attach_soft_forced";
    public static final String EXTRA_NOTIFS = "attach_notifs";
    // v1.1 feature 4: reviewed on-screen-text patches + cover options.
    // Absent/empty patch path → the pre-v1.1 behavior, unchanged.
    public static final String EXTRA_PATCH_PATH = "attach_patch_path";
    public static final String EXTRA_COVER_OPACITY = "attach_cover_opacity";
    public static final String EXTRA_COVER_BOX_COLOR = "attach_cover_box_color";
    public static final String EXTRA_COVER_TEXT_COLOR = "attach_cover_text_color";
    public static final String EXTRA_COVER_FONT = "attach_cover_font";
    public static final String EXTRA_COVER_POSITION = "attach_cover_position";

    public static final String MODE_SOFT = "soft";
    public static final String MODE_HARD = "hard";
    public static final String FONT_VAZIRMATN = "vazirmatn";
    public static final String FONT_SAMIM = "samim";
    public static final String FONT_SHABNAM = "shabnam";
    public static final String FONT_SAHEL = "sahel";
    public static final String FONT_SYSTEM = "system";

    /** v7: every font key the attach screen can send. */
    public static boolean isKnownFont(String font) {
        return FONT_VAZIRMATN.equals(font) || FONT_SAMIM.equals(font)
                || FONT_SHABNAM.equals(font) || FONT_SAHEL.equals(font)
                || FONT_SYSTEM.equals(font);
    }

    /** v7: asset filename for a bundled font key (null for the system font). */
    static String fontAssetFileName(String font) {
        if (FONT_SAMIM.equals(font)) {
            return "Samim.ttf";
        }
        if (FONT_SHABNAM.equals(font)) {
            return "Shabnam.ttf";
        }
        if (FONT_SAHEL.equals(font)) {
            return "Sahel.ttf";
        }
        if (FONT_SYSTEM.equals(font)) {
            return null;
        }
        return "Vazirmatn-Regular.ttf";
    }

    /**
     * v7: the internal family name (from the TTF name table) for a bundled
     * font key — null for the system font (libass picks its default).
     * Verified from the real font files: Samim / Shabnam / Sahel /
     * Vazirmatn.
     */
    static String fontFamilyName(String font) {
        if (FONT_SAMIM.equals(font)) {
            return "Samim";
        }
        if (FONT_SHABNAM.equals(font)) {
            return "Shabnam";
        }
        if (FONT_SAHEL.equals(font)) {
            return "Sahel";
        }
        if (FONT_SYSTEM.equals(font)) {
            return null;
        }
        return "Vazirmatn";
    }

    private static final String CHANNEL_ID = "attach";
    private static final int NOTIF_ID = 2001;
    private static final int NOTIF_DONE_ID = 2002;

    private Thread worker;
    private volatile boolean cancelRequested = false;
    private boolean attachNotifs = true;
    private long jobStartMs = 0;
    private long lastNotifAt = 0;
    private double videoDurationSec = -1;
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
        if (intent == null || (ACTION_STOP.equals(intent.getAction()) && !AttachState.INSTANCE.running)) {
            if (intent != null) {
                cancelRequested = true;
            }
            if (!AttachState.INSTANCE.running) {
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
            cancelOwnFfmpeg();
            AttachState.INSTANCE.touch();
            return START_NOT_STICKY;
        }
        if (AttachState.INSTANCE.running) {
            // One job at a time; ignore extra start requests.
            return START_NOT_STICKY;
        }
        cancelRequested = false;
        attachNotifs = intent.getBooleanExtra(EXTRA_NOTIFS, true);
        jobStartMs = System.currentTimeMillis();
        videoDurationSec = -1;
        outputUri = null;
        outputName = "";
        AttachState state = AttachState.INSTANCE;
        state.reset();
        state.running = true;
        state.stage = AttachState.STAGE_PROBING;
        state.touch();

        // Must call startForeground promptly after startForegroundService.
        ForegroundCompat.start(this, NOTIF_ID, buildProgressNotification());

        final Intent jobIntent = intent;
        worker = new Thread(() -> runJob(jobIntent), "attach-worker");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // User fully closed the app: stop the process.
        cancelRequested = true;
        cancelOwnFfmpeg();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        ForegroundCompat.release(this);
        cancelRequested = true;
        cancelOwnFfmpeg();
        stopForeground(true);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ job

    private void runJob(Intent intent) {
        AttachState state = AttachState.INSTANCE;
        try {
            runAttach(intent);
        } catch (Throwable t) {
            // Throwable, not Exception: a native-library failure
            // (UnsatisfiedLinkError) is an Error, and the old
            // catch (Exception) let it kill the whole app silently —
            // the attach page just closed with no video saved.
            // Now any failure lands on the attach screen as a message.
            if (cancelRequested) {
                cancelled();
            } else if (t instanceof UnsatisfiedLinkError) {
                fail(getString(R.string.err_attach_native));
            } else {
                // Name the exception type so the cause stays visible.
                String message = getString(R.string.err_attach_failed)
                        + " (" + t.getClass().getSimpleName() + ")";
                fail(message);
            }
        } finally {
            state.running = false;
            state.touch();
            stopForeground(true);
            stopSelf();
        }
    }

    private void runAttach(Intent intent) throws Exception {
        AttachState state = AttachState.INSTANCE;
        String mode = intent.getStringExtra(EXTRA_MODE);
        if (mode == null) {
            mode = MODE_SOFT;
        }
        boolean hard = MODE_HARD.equals(mode);
        String container = intent.getStringExtra(EXTRA_CONTAINER);
        if (container == null || (!"mp4".equals(container) && !"mkv".equals(container))) {
            container = "mp4";
        }
        String videoUriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        String srtPath = intent.getStringExtra(EXTRA_SRT_PATH);
        String srtUriStr = intent.getStringExtra(EXTRA_SRT_URI);
        String outFolderUriStr = intent.getStringExtra(EXTRA_OUT_FOLDER_URI);
        outputName = intent.getStringExtra(EXTRA_OUT_NAME);
        if (outputName == null || outputName.isEmpty()) {
            outputName = "video_subtitled." + container;
        }

        // --- subtitle file: a plain file path FFmpeg can read ------------
        File srtFile = null;
        if (srtPath != null && !srtPath.isEmpty()) {
            File f = new File(srtPath);
            if (f.exists()) {
                srtFile = f;
            }
        }
        if (srtFile == null && srtUriStr != null && !srtUriStr.isEmpty()) {
            srtFile = copySrtFromUri(Uri.parse(srtUriStr));
        }
        if (srtFile == null || !srtFile.exists()) {
            fail(getString(R.string.err_attach_no_srt));
            return;
        }
        if (videoUriStr == null || videoUriStr.isEmpty()
                || outFolderUriStr == null || outFolderUriStr.isEmpty()) {
            fail(getString(R.string.err_no_video));
            return;
        }
        Uri videoUri = Uri.parse(videoUriStr);
        Uri outFolderUri = Uri.parse(outFolderUriStr);

        // --- v1.1: reviewed on-screen patches (optional) ------------------
        List<HardsubCue> patches = null;
        String patchPath = intent.getStringExtra(EXTRA_PATCH_PATH);
        if (patchPath != null && !patchPath.isEmpty()) {
            File patchFile = new File(patchPath);
            if (patchFile.exists()) {
                try {
                    patches = PatchCueStore.load(patchFile);
                } catch (Exception ignored) {
                    patches = null;
                }
            }
        }
        boolean hasPatches = patches != null && !patches.isEmpty();
        int coverOpacity = intent.getIntExtra(EXTRA_COVER_OPACITY, 90);
        String coverBoxColor = intent.getStringExtra(EXTRA_COVER_BOX_COLOR);
        String coverTextColor = intent.getStringExtra(EXTRA_COVER_TEXT_COLOR);
        int coverPosition = intent.getIntExtra(EXTRA_COVER_POSITION,
                AppPrefs.HS_POS_AUTO);

        // --- font for burned subs ---------------------------------------
        // v7: bundled fonts (Vazirmatn / Samim / Shabnam / Sahel) are
        // extracted from assets; "system" uses the phone's own fonts
        // (/system/fonts + /product/fonts) with NO FontName, so libass
        // picks its default system font. The old code passed no fontsdir
        // at all for the system font, so libass found nothing and the
        // burned subtitles were invisible.
        String fontKey = intent.getStringExtra(EXTRA_SUB_FONT);
        if (fontKey == null || !isKnownFont(fontKey)) {
            fontKey = FONT_VAZIRMATN;
        }
        // v1.1: cover patches share the burn font; the cover font wins
        // when patches are present (one ASS track, one Fontname).
        if (hasPatches) {
            String coverFont = intent.getStringExtra(EXTRA_COVER_FONT);
            if (coverFont != null && isKnownFont(coverFont)) {
                fontKey = coverFont;
            }
        }
        String fontFamily = null;
        File fontDir = null;
        List<String> fontDirs = null;
        if (hard || hasPatches) {
            if (FONT_SYSTEM.equals(fontKey)) {
                fontDirs = systemFontDirs();
                if (fontDirs.isEmpty()) {
                    fail(getString(R.string.err_attach_font));
                    return;
                }
                fontDir = new File(fontDirs.get(0));
            } else {
                fontDir = extractFont(fontKey);
                if (fontDir == null) {
                    fail(getString(R.string.err_attach_font));
                    return;
                }
                fontFamily = fontFamilyName(fontKey);
            }
        }

        // --- video through the FFmpegKit SAF protocol ---------------------
        String safVideo = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        if (safVideo == null || safVideo.isEmpty()) {
            fail(getString(R.string.err_attach_video_read));
            return;
        }

        // --- probe: must have a video stream; duration drives progress ---
        MediaInformationSession probeSession =
                FFprobeKit.getMediaInformation(safVideo);
        MediaInformation info = probeSession == null
                ? null : probeSession.getMediaInformation();
        if (info == null) {
            String message = getString(R.string.err_attach_probe);
            String detail = lastLogLines(probeSession, 4);
            if (!detail.isEmpty()) {
                message = message + "\n" + detail;
            }
            fail(message);
            return;
        }
        boolean hasVideo = false;
        List<StreamInformation> streams = info.getStreams();
        if (streams != null) {
            for (StreamInformation stream : streams) {
                if ("video".equals(stream.getType())) {
                    hasVideo = true;
                    break;
                }
            }
        }
        if (!hasVideo) {
            fail(getString(R.string.err_attach_no_video_stream));
            return;
        }
        videoDurationSec = parseDuration(info.getDuration());
        state.durationSec = videoDurationSec;
        state.touch();

        // --- output file in the user-picked SAF folder --------------------
        DocumentFile tree = DocumentFile.fromTreeUri(this, outFolderUri);
        if (tree == null || !tree.exists()) {
            fail(getString(R.string.err_attach_out_folder));
            return;
        }
        DocumentFile existing = tree.findFile(outputName);
        if (existing != null) {
            // Avoid "name (1)" duplicates: replace the old output file.
            //noinspection ResultOfMethodCallIgnored
            existing.delete();
        }
        String mime = "mp4".equals(container) ? "video/mp4" : "video/x-matroska";
        DocumentFile outFile = tree.createFile(mime, outputName);
        if (outFile == null) {
            fail(getString(R.string.err_attach_out_folder));
            return;
        }
        outputUri = outFile.getUri();
        String safOut = FFmpegKitConfig.getSafParameterForWrite(this, outputUri);
        if (safOut == null || safOut.isEmpty()) {
            fail(getString(R.string.err_attach_out_folder));
            return;
        }

        // --- build + run the FFmpeg command -------------------------------
        // A FRESH SAF read parameter for the actual run: SAF parameters
        // are single-use. The probe above already consumed the first one
        // (its file descriptor is left at the end of the file), so
        // reusing the same parameter here made ffmpeg read garbage and
        // fail with "moov atom not found / Invalid data found when
        // processing input" (seen in the v6.8 log capture, 2026-11-25).
        String safVideoExec = FFmpegKitConfig.getSafParameterForRead(this, videoUri);
        if (safVideoExec == null || safVideoExec.isEmpty()) {
            fail(getString(R.string.err_attach_video_read));
            return;
        }
        // Commands are built as an argument ARRAY, not one String:
        // FFmpegKit.execute(String) re-parses the text shell-style and
        // STRIPS the single quotes, which broke the hard-sub filter
        // (the commas inside force_style='...' then split the filter
        // options: "Error parsing a filter description around:
        // ,Outline=1,MarginV=24,Alignment=2", seen 2026-11-25).
        // With an array (executeWithArguments — there is no
        // execute(String[]) overload) each argument reaches ffmpeg
        // verbatim, and the quotes inside the -vf description survive
        // for ffmpeg's own filter parser.
        String[] command;
        // Register the burn font with fontconfig whenever one was
        // prepared (hard subs, or v1.1 cover patches in either mode).
        if (fontDir != null) {
            if (fontDirs != null) {
                // System fonts: register every system font directory
                // with fontconfig (verified: setFontDirectoryList
                // exists in FFmpegKit 6.0.3).
                FFmpegKitConfig.setFontDirectoryList(
                        this, fontDirs, new HashMap<String, String>());
            } else if (fontFamily != null) {
                Map<String, String> fontMap = new HashMap<>();
                fontMap.put(fontAssetFileName(fontKey), fontFamily);
                FFmpegKitConfig.setFontDirectory(
                        this, fontDir.getAbsolutePath(), fontMap);
            }
        }
        if (hard && hasPatches) {
            // v1.1: one burn carrying the cover patches AND the main
            // subtitles (single ASS track, two styles).
            int fontSize = intent.getIntExtra(EXTRA_SUB_SIZE, 24);
            String colorKey = intent.getStringExtra(EXTRA_SUB_COLOR);
            int outline = intent.getIntExtra(EXTRA_SUB_OUTLINE, 1);
            String position = intent.getStringExtra(EXTRA_SUB_POSITION);
            HardsubOcr.VideoInfo vinfo = HardsubOcr.probe(this, videoUri);
            if (vinfo.displayW <= 0 || vinfo.displayH <= 0) {
                fail(getString(R.string.err_attach_probe));
                return;
            }
            List<SrtCue> mainCues = SrtParser.parse(SrtWriter.readFile(srtFile));
            String ass = CoverBurner.buildCombinedAss(patches, mainCues,
                    vinfo.displayW, vinfo.displayH, fontFamily,
                    coverTextColor, coverPosition, fontSize, colorKey,
                    outline, "top".equals(position));
            File assFile = writeCoverAss(ass);
            if (assFile == null) {
                fail(getString(R.string.err_attach_failed));
                return;
            }
            String chain = CoverBurner.buildDrawboxChain(patches,
                    vinfo.displayW, vinfo.displayH, coverBoxColor,
                    coverOpacity / 100.0, coverPosition);
            command = CoverBurner.buildBurnCommand(safVideoExec,
                    assFile.getAbsolutePath(),
                    fontDir == null ? null : fontDir.getAbsolutePath(),
                    chain, safOut);
        } else if (hard) {
            int fontSize = intent.getIntExtra(EXTRA_SUB_SIZE, 24);
            String colorKey = intent.getStringExtra(EXTRA_SUB_COLOR);
            int outline = intent.getIntExtra(EXTRA_SUB_OUTLINE, 1);
            String position = intent.getStringExtra(EXTRA_SUB_POSITION);
            if (position == null) {
                position = "bottom";
            }
            command = buildHardCommand(safVideoExec, srtFile.getAbsolutePath(),
                    fontDir == null ? null : fontDir.getAbsolutePath(), fontFamily,
                    safOut, fontSize, assColorForKey(colorKey), outline, position);
        } else if (hasPatches) {
            // v1.1: soft attach + burned cover patches in one pass.
            String lang = intent.getStringExtra(EXTRA_SOFT_LANG);
            if (lang == null || !LanguageList.isSupported(lang)) {
                lang = "fa";
            }
            String title = sanitizeTitle(intent.getStringExtra(EXTRA_SOFT_TITLE));
            HardsubOcr.VideoInfo vinfo = HardsubOcr.probe(this, videoUri);
            if (vinfo.displayW <= 0 || vinfo.displayH <= 0) {
                fail(getString(R.string.err_attach_probe));
                return;
            }
            String ass = CoverBurner.buildCoverAss(patches,
                    vinfo.displayW, vinfo.displayH, fontFamily,
                    coverTextColor, coverPosition);
            File assFile = writeCoverAss(ass);
            if (assFile == null) {
                fail(getString(R.string.err_attach_failed));
                return;
            }
            String chain = CoverBurner.buildDrawboxChain(patches,
                    vinfo.displayW, vinfo.displayH, coverBoxColor,
                    coverOpacity / 100.0, coverPosition);
            command = CoverBurner.buildBurnWithSoftCommand(safVideoExec,
                    srtFile.getAbsolutePath(), assFile.getAbsolutePath(),
                    fontDir == null ? null : fontDir.getAbsolutePath(),
                    chain, safOut, container, lang, title);
        } else {
            String lang = intent.getStringExtra(EXTRA_SOFT_LANG);
            if (lang == null || !LanguageList.isSupported(lang)) {
                lang = "fa";
            }
            String title = sanitizeTitle(intent.getStringExtra(EXTRA_SOFT_TITLE));
            boolean isDefault = intent.getBooleanExtra(EXTRA_SOFT_DEFAULT, true);
            boolean forced = intent.getBooleanExtra(EXTRA_SOFT_FORCED, false);
            command = buildSoftCommand(safVideoExec, srtFile.getAbsolutePath(),
                    safOut, container, lang, title, isDefault, forced);
        }

        state.stage = AttachState.STAGE_RUNNING;
        state.progressPct = 0;
        state.progressText = getString(R.string.percent_format, 0);
        state.touch();
        refreshNotification(true);

        final com.arthenica.ffmpegkit.StatisticsCallback v10Stats = (statistics -> {
            if (videoDurationSec > 0 && statistics != null) {
                double doneMs = statistics.getTime();
                int pct = (int) Math.min(100,
                        Math.max(0, doneMs / (videoDurationSec * 1000.0) * 100));
                AttachState s = AttachState.INSTANCE;
                pct = Math.max(pct, Math.max(0, s.progressPct)); // v1.0: monotonic
                s.progressPct = pct;
                s.progressText = getString(R.string.percent_format, pct);
                long elapsedSec = (System.currentTimeMillis() - jobStartMs) / 1000;
                if (pct > 1 && pct < 100 && elapsedSec >= 3) {
                    s.etaSeconds = elapsedSec * (100 - pct) / pct;
                } else {
                    s.etaSeconds = -1;
                }
                s.touch();
                refreshNotification(false);
            }
        });

        FFmpegSession session = FFmpegSession.create(command, null, null, v10Stats);
        v10SessionId = session.getSessionId();
        FFmpegKitConfig.ffmpegExecute(session); // v1.0: per-session progress
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (cancelRequested || (rc != null && ReturnCode.isCancel(rc))) {
            deletePartialOutput();
            cancelled();
            return;
        }
        if (rc == null || !ReturnCode.isSuccess(rc)) {
            deletePartialOutput();
            // The exact ffmpeg reason (e.g. "No such file", "Invalid data",
            // "Permission denied", codec/container mismatch) is in the
            // session logs — show the last lines so the cause is visible
            // instead of the generic "check video and subtitle" message.
            String detail = lastLogLines(session, 6);
            String message = getString(R.string.err_attach_failed);
            if (!detail.isEmpty()) {
                message = message + "\n" + detail;
            }
            fail(message);
            return;
        }
        state.stage = AttachState.STAGE_DONE;
        state.progressPct = 100;
        state.progressText = getString(R.string.percent_format, 100);
        state.resultName = outputName;
        state.resultSize = queryOutputSize(outputUri);
        state.etaSeconds = -1;
        state.touch();
        postDoneNotification(getString(R.string.notif_attach_done_title),
                getString(R.string.notif_attach_done_text, outputName));
    }

    // ------------------------------------------------------------- commands

    /**
     * Soft sub: copy video+audio untouched, add the SRT as a subtitle
     * track (mov_text in MP4, srt in MKV) with language + title metadata.
     * -map 0 keeps every stream of the video (also works when the video
     * has no audio track); -c copy never re-encodes.
     * Built as an argument array: no quoting is needed (or wanted) —
     * each element is one argv entry for ffmpeg.
     */
    /** v1.1: writes the cover-patch ASS track to the cache; null on failure. */
    private File writeCoverAss(String ass) {
        File dir = new File(getCacheDir(), "attach");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File file = new File(dir, "cover.ass");
        try {
            SrtWriter.writeFile(file, ass);
            return file;
        } catch (Exception e) {
            return null;
        }
    }

    static String[] buildSoftCommand(String safVideo, String srtPath, String safOut,
                                     String container, String lang, String title,
                                     boolean isDefault, boolean forced) {
        String subCodec = "mp4".equals(container) ? "mov_text" : "srt";
        java.util.ArrayList<String> args = new java.util.ArrayList<>();
        args.add("-y");
        args.add("-i");
        args.add(safVideo);
        args.add("-i");
        args.add(srtPath);
        args.add("-map");
        args.add("0");
        args.add("-map");
        args.add("1:0");
        args.add("-c");
        args.add("copy");
        args.add("-c:s");
        args.add(subCodec);
        args.add("-metadata:s:s:0");
        args.add("language=" + lang);
        if (title != null && !title.isEmpty()) {
            args.add("-metadata:s:s:0");
            args.add("title=" + title);
        }
        String disposition = dispositionString(isDefault, forced);
        if (!disposition.isEmpty()) {
            args.add("-disposition:s:0");
            args.add(disposition);
        }
        args.add(safOut);
        return args.toArray(new String[0]);
    }

    /**
     * Hard sub: burn the SRT into the picture with the libass subtitles
     * filter. Video is re-encoded with the native mpeg4 encoder (libx264
     * is GPL-only and is NOT in the LGPL ffmpeg-kit-video package);
     * audio is copied untouched.
     * The -vf value keeps its single quotes: ffmpeg's filter parser
     * needs them around values that contain commas (the force_style
     * list) and colons. They survive because the command is an array —
     * FFmpegKit.execute(String) would strip them.
     */
    static String[] buildHardCommand(String safVideo, String srtPath, String fontDir,
                                     String fontFamily,
                                     String safOut, int fontSize, String assColor,
                                     int outline, String position) {
        StringBuilder style = new StringBuilder();
        // v7: FontName only for a bundled font. For the system font
        // (fontFamily == null) libass picks the default system font —
        // forcing a name here would make it render nothing.
        if (fontFamily != null) {
            style.append("FontName=").append(fontFamily).append(",");
        }
        style.append("Fontsize=").append(fontSize);
        style.append(",PrimaryColour=").append(assColor);
        style.append(",Outline=").append(outline);
        style.append(",MarginV=24");
        style.append(",Alignment=").append("top".equals(position) ? 8 : 2);
        StringBuilder filter = new StringBuilder();
        filter.append("subtitles='").append(escapeFilterPath(srtPath)).append("'");
        if (fontDir != null) {
            filter.append(":fontsdir='").append(escapeFilterPath(fontDir)).append("'");
        }
        filter.append(":force_style='").append(style).append("'");
        java.util.ArrayList<String> args = new java.util.ArrayList<>();
        args.add("-y");
        args.add("-i");
        args.add(safVideo);
        args.add("-vf");
        args.add(filter.toString());
        args.add("-c:v");
        args.add("mpeg4");
        args.add("-q:v");
        args.add("3");
        args.add("-c:a");
        args.add("copy");
        args.add(safOut);
        return args.toArray(new String[0]);
    }

    /** ASS PrimaryColour is &HBBGGRR&: white / yellow / cyan. */
    static String assColorForKey(String key) {
        if ("yellow".equals(key)) {
            return "&H00FFFF&";
        }
        if ("cyan".equals(key)) {
            return "&HFFFF00&";
        }
        return "&HFFFFFF&";
    }

    static String dispositionString(boolean isDefault, boolean forced) {
        StringBuilder d = new StringBuilder();
        if (isDefault) {
            d.append("default");
        }
        if (forced) {
            if (d.length() > 0) {
                d.append("+");
            }
            d.append("forced");
        }
        return d.toString();
    }

    /** Track titles go into a quoted -metadata value: strip quotes/newlines. */
    static String sanitizeTitle(String title) {
        if (title == null) {
            return "";
        }
        String clean = title.replaceAll("[\\'\"\\r\\n]", "").trim();
        return clean;
    }

    /** Escape a path used inside a subtitles-filter value. */
    static String escapeFilterPath(String path) {
        if (path == null) {
            return "";
        }
        return path.replace("\\", "\\\\").replace("'", "\\'").replace(":", "\\:");
    }

    static double parseDuration(String durationStr) {
        if (durationStr == null || durationStr.isEmpty()) {
            return -1;
        }
        try {
            double d = Double.parseDouble(durationStr);
            return d > 0 ? d : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    // ------------------------------------------------------------- helpers

    /** Copies a SAF SRT document into the app cache (FFmpeg needs a file). */
    private File copySrtFromUri(Uri uri) {
        File dir = new File(getCacheDir(), "attach");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File dest = new File(dir, "subtitle.srt");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dest)) {
            if (in == null) {
                return null;
            }
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
            return dest;
        } catch (IOException ignored) {
            return null;
        }
    }

    /** v7: the phone's own font directories (only those that exist). */
    private static List<String> systemFontDirs() {
        List<String> dirs = new ArrayList<>();
        File system = new File("/system/fonts");
        if (system.isDirectory()) {
            dirs.add(system.getAbsolutePath());
        }
        File product = new File("/product/fonts");
        if (product.isDirectory()) {
            dirs.add(product.getAbsolutePath());
        }
        return dirs;
    }

    /** Extracts the bundled font for the given key once, for the subtitles filter. */
    private File extractFont(String fontKey) {
        String assetName = fontAssetFileName(fontKey);
        if (assetName == null) {
            return null;
        }
        File dir = new File(getFilesDir(), "fonts");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File dest = new File(dir, assetName);
        if (dest.exists() && dest.length() > 0) {
            return dir;
        }
        try (InputStream in = getAssets().open("fonts/" + assetName);
             OutputStream out = new FileOutputStream(dest)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
            return dir;
        } catch (IOException ignored) {
            return null;
        }
    }

    private long queryOutputSize(Uri uri) {
        if (uri == null) {
            return -1;
        }
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    return cursor.getLong(idx);
                }
            }
        } catch (Exception ignored) {
            // Size is cosmetic; ignore failures.
        }
        return -1;
    }

    private void deletePartialOutput() {
        if (outputUri == null) {
            return;
        }
        try {
            DocumentsContract.deleteDocument(getContentResolver(), outputUri);
        } catch (Exception ignored) {
            // Best effort; a partial file may remain in the folder.
        }
        outputUri = null;
    }

    // ------------------------------------------------------------- state/notif

    /**
     * Last N lines of a session's ffmpeg/ffprobe log, for the failure
     * message. Returns "" when there is nothing to show.
     */
    private String lastLogLines(com.arthenica.ffmpegkit.Session session, int n) {
        if (session == null) {
            return "";
        }
        try {
            List<com.arthenica.ffmpegkit.Log> logs = session.getLogs();
            if (logs == null || logs.isEmpty()) {
                return "";
            }
            int from = Math.max(0, logs.size() - n);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < logs.size(); i++) {
                String msg = logs.get(i) == null ? null : logs.get(i).getMessage();
                if (msg == null) {
                    continue;
                }
                msg = msg.trim();
                if (msg.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("\n");
                }
                sb.append(msg);
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private void fail(String message) {
        AttachState state = AttachState.INSTANCE;
        state.stage = AttachState.STAGE_ERROR;
        state.errorText = message;
        state.etaSeconds = -1;
        state.touch();
        deletePartialOutput();
        postDoneNotification(getString(R.string.notif_error_title), message);
    }

    private void cancelled() {
        AttachState state = AttachState.INSTANCE;
        state.stage = AttachState.STAGE_CANCELLED;
        state.etaSeconds = -1;
        state.touch();
    }

    private void refreshNotification(boolean force) {
        if (!attachNotifs) {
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
        AttachState state = AttachState.INSTANCE;
        Intent openIntent = new Intent(this, AttachActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // The notification Stop action opens the app, which shows the same
        // confirm dialog as the in-app button (same rule as the pipeline).
        Intent stopIntent = new Intent(this, AttachActivity.class);
        stopIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        stopIntent.putExtra(AttachActivity.EXTRA_CONFIRM_STOP, true);
        PendingIntent stopPi = PendingIntent.getActivity(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        StringBuilder text = new StringBuilder(getString(R.string.stage_attach_running));
        if (!state.progressText.isEmpty()) {
            text.append(" — ").append(state.progressText);
        }
        if (state.etaSeconds > 0) {
            text.append(" — ").append(getString(R.string.eta_format, formatEta(state.etaSeconds)));
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.notif_attach_title))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi);
        if (!attachNotifs) {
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
        if (!attachNotifs) {
            return;
        }
        Intent openIntent = new Intent(this, AttachActivity.class);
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
                    getString(R.string.notif_attach_channel),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }
}
