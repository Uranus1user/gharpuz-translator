package com.example.gharpuztranslator;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.documentfile.provider.DocumentFile;

import com.arthenica.ffmpegkit.FFmpegKitConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Output helpers for the v1.1 features, mirroring the proven patterns:
 * video outputs go to the user-picked SAF folder (AttachService),
 * SRT outputs go to Downloads/GharpuzTranslator (PipelineService).
 */
public final class VideoOutput {

    private VideoOutput() {
    }

    /** A created output document ready for an FFmpeg SAF write. */
    public static final class OutTarget {
        public Uri uri;
        public String safParam;
        public String name;
    }

    /**
     * Creates (replacing any same-name file) an output document in the
     * SAF tree folder and returns its FFmpeg write parameter.
     * Returns null on failure.
     */
    public static OutTarget createOutFile(Context context, Uri treeUri,
                                          String name, String mime) {
        if (treeUri == null || name == null || name.isEmpty()) {
            return null;
        }
        DocumentFile tree = DocumentFile.fromTreeUri(context, treeUri);
        if (tree == null || !tree.exists()) {
            return null;
        }
        DocumentFile existing = tree.findFile(name);
        if (existing != null) {
            // Avoid "name (1)" duplicates: replace the old output file.
            //noinspection ResultOfMethodCallIgnored
            existing.delete();
        }
        DocumentFile outFile = tree.createFile(mime, name);
        if (outFile == null) {
            return null;
        }
        String saf = FFmpegKitConfig.getSafParameterForWrite(context, outFile.getUri());
        if (saf == null || saf.isEmpty()) {
            return null;
        }
        OutTarget target = new OutTarget();
        target.uri = outFile.getUri();
        target.safParam = saf;
        target.name = name;
        return target;
    }

    /** Deletes a partial output document (best effort). */
    public static void deleteOut(Context context, Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            DocumentsContract.deleteDocument(context.getContentResolver(), uri);
        } catch (Exception ignored) {
            // Best effort; a partial file may remain in the folder.
        }
    }

    /** Size of an output document in bytes, -1 when unknown. */
    public static long querySize(Context context, Uri uri) {
        if (uri == null) {
            return -1;
        }
        try (Cursor cursor = context.getContentResolver().query(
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

    /** Video base name without extension, filesystem-safe. */
    public static String baseName(String videoName) {
        String base = "video";
        if (videoName != null && !videoName.isEmpty()) {
            base = videoName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
        }
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return base.isEmpty() ? "video" : base;
    }

    /** Display name of a document Uri ("" when unknown). */
    public static String displayName(Context context, Uri uri) {
        if (uri == null) {
            return "";
        }
        try (Cursor cursor = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    String name = cursor.getString(idx);
                    return name == null ? "" : name;
                }
            }
        } catch (Exception ignored) {
            // Fall through to the path segment.
        }
        String last = uri.getLastPathSegment();
        return last == null ? "" : last;
    }

    /**
     * Saves an SRT the PipelineService way: a copy inside the app
     * (filesDir/subtitles) plus a public copy in
     * Downloads/GharpuzTranslator. Returns the in-app file.
     */
    public static File saveSrt(Context context, String outName, String content)
            throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        File dir = new File(context.getFilesDir(), "subtitles");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File inApp = new File(dir, outName);
        try (FileOutputStream out = new FileOutputStream(inApp)) {
            out.write(bytes);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, outName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/GharpuzTranslator");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = context.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri != null) {
                try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    if (out != null) {
                        out.write(bytes);
                    }
                }
                cv.clear();
                cv.put(MediaStore.Downloads.IS_PENDING, 0);
                context.getContentResolver().update(uri, cv, null, null);
            }
        } else {
            File pubDir = new File(
                    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                    "GharpuzTranslator");
            if (!pubDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                pubDir.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(new File(pubDir, outName))) {
                out.write(bytes);
            }
        }
        return inApp;
    }

    /** Last N lines of an FFmpeg session log ("" when nothing to show). */
    public static String lastLogLines(com.arthenica.ffmpegkit.Session session, int n) {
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
}
