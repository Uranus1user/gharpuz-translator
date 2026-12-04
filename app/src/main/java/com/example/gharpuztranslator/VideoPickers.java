package com.example.gharpuztranslator;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/**
 * Shared video picking (v1.2): every video picker accepts all video
 * containers (mp4, mkv, avi, mov, webm, ts, m2ts, flv, wmv, 3gp, m4v,
 * mpg, mpeg, vob, ogv, asf, rmvb, ...). SAF type "video/*" hides some
 * containers whose files are reported as octet-stream, so the picker
 * uses a wildcard type with an explicit MIME list, and the picked file
 * is then validated by an FFprobe probe (must contain a video stream).
 */
public final class VideoPickers {

    private VideoPickers() {
    }

    /** MIME types offered to the document picker for video files. */
    private static final String[] VIDEO_MIME_TYPES = {
            "video/*",
            "video/x-matroska",
            "video/mp2t",
            "video/x-msvideo",
            "video/quicktime",
            "video/webm",
            "video/x-flv",
            "video/x-ms-wmv",
            "video/x-ms-asf",
            "video/3gpp",
            "video/x-m4v",
            "video/mpeg",
            "video/ogg",
            "application/vnd.rn-realmedia-vbr",
            "application/octet-stream"
    };

    /** Document-picker intent that can select any video container. */
    public static Intent videoPickerIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, VIDEO_MIME_TYPES);
        return intent;
    }

    public interface ProbeCallback {
        /** probe is null when FFprobe could not read the file at all. */
        void onProbed(HardsubOcr.VideoInfo probe);
    }

    /**
     * Probes the picked file on a background thread and reports on the
     * UI thread (via the activity's runOnUiThread through
     * {@code uiRunner}). A null probe or hasVideo=false means the file
     * is not a usable video.
     */
    public static void probeAsync(final Context context, final Uri uri,
                                  final java.util.concurrent.Executor uiRunner,
                                  final ProbeCallback callback) {
        new Thread(() -> {
            HardsubOcr.VideoInfo info = null;
            try {
                info = HardsubOcr.probe(context, uri);
            } catch (Exception ignored) {
                info = null;
            }
            final HardsubOcr.VideoInfo result = info;
            uiRunner.execute(() -> callback.onProbed(result));
        }, "video-probe").start();
    }
}
