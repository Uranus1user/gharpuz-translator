package com.example.gharpuztranslator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.net.Uri;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.MediaInformationSession;
import com.arthenica.ffmpegkit.ReturnCode;
import com.arthenica.ffmpegkit.StreamInformation;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hardsub / on-screen-text reader (v1.1): probes a video, extracts
 * frames with FFmpeg, OCRs them with ML Kit Text Recognition (Latin,
 * bundled model, offline) and groups the per-frame results into timed
 * cues with bounding boxes.
 *
 * SAF note (learned in AttachService): FFmpegKit SAF read parameters
 * are single-use, so every FFmpeg/FFprobe call here takes a fresh
 * parameter for the same Uri.
 */
public final class HardsubOcr {

    private HardsubOcr() {
    }

    public static final int SCAN_SUBTITLE_ZONE = AppPrefs.OS_SCAN_SUBTITLE_ZONE;
    public static final int SCAN_FULL_FRAME = AppPrefs.OS_SCAN_FULL_FRAME;

    /** Frames per second sampled for OCR. */
    public static final int FPS = 2;
    /** Seconds of video per extraction chunk. */
    public static final int CHUNK_SEC = 60;
    /** Seconds scanned by the sample read. */
    public static final int SAMPLE_SEC = 30;
    /** OCR input width cap (boxes are scaled back to display size). */
    private static final int OCR_MAX_WIDTH = 1280;

    public interface Progress {
        void onProgress(int pct);
    }

    public interface Cancel {
        boolean cancelled();
    }

    /** One subtitle stream found by the probe. */
    public static final class SubStream {
        public int index = -1;
        public String codec = "";
        public String language = "";
        public String title = "";
        /** True for image-based subtitles (PGS/DVD/DVB) that cannot be extracted to text. */
        public boolean bitmap;

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (!language.isEmpty()) {
                sb.append(LanguageList.displayName(language));
            } else {
                sb.append("Track ").append(index);
            }
            if (!title.isEmpty()) {
                sb.append(" — ").append(title);
            }
            if (!codec.isEmpty()) {
                sb.append(" (").append(codec).append(")");
            }
            return sb.toString();
        }
    }

    /** Probe result: display size, duration and subtitle streams. */
    public static final class VideoInfo {
        public boolean hasVideo;
        public int displayW;
        public int displayH;
        public double durationSec = -1;
        public final List<SubStream> subStreams = new ArrayList<>();

        public boolean hasTextSubStream() {
            for (SubStream s : subStreams) {
                if (!s.bitmap) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean isBitmapCodec(String codec) {
        if (codec == null) {
            return false;
        }
        String c = codec.toLowerCase(Locale.ROOT);
        return c.equals("dvdsub") || c.equals("dvb_subtitle")
                || c.equals("hdmv_pgs_subtitle") || c.equals("xsub")
                || c.equals("dvb_teletext");
    }

    /**
     * Probes the video. Returns null when FFprobe fails; a VideoInfo
     * with hasVideo=false when there is no video stream.
     */
    public static VideoInfo probe(Context context, Uri videoUri) {
        String saf = FFmpegKitConfig.getSafParameterForRead(context, videoUri);
        if (saf == null || saf.isEmpty()) {
            return null;
        }
        MediaInformationSession session = FFprobeKit.getMediaInformation(saf);
        MediaInformation info = session == null ? null : session.getMediaInformation();
        if (info == null) {
            return null;
        }
        VideoInfo out = new VideoInfo();
        out.durationSec = AttachService.parseDuration(info.getDuration());
        List<StreamInformation> streams = info.getStreams();
        if (streams != null) {
            for (StreamInformation stream : streams) {
                String type = stream.getType();
                if ("video".equals(type) && !out.hasVideo) {
                    out.hasVideo = true;
                    long w = stream.getWidth() == null ? 0 : stream.getWidth();
                    long h = stream.getHeight() == null ? 0 : stream.getHeight();
                    int rotation = rotationOf(stream);
                    if (rotation == 90 || rotation == 270) {
                        long tmp = w;
                        w = h;
                        h = tmp;
                    }
                    out.displayW = (int) w;
                    out.displayH = (int) h;
                } else if ("subtitle".equals(type)) {
                    SubStream sub = new SubStream();
                    sub.index = stream.getIndex() == null ? -1 : stream.getIndex().intValue();
                    sub.codec = stream.getCodec() == null ? "" : stream.getCodec();
                    sub.bitmap = isBitmapCodec(sub.codec);
                    JSONObject tags = stream.getTags();
                    if (tags != null) {
                        String lang = tags.optString("language", "");
                        if (!lang.isEmpty()) {
                            sub.language = lang.trim();
                        }
                        String title = tags.optString("title", "");
                        if (!title.isEmpty()) {
                            sub.title = title.trim();
                        }
                    }
                    out.subStreams.add(sub);
                }
            }
        }
        return out;
    }

    /** Display-matrix rotation (0/90/180/270) of a video stream, 0 when none. */
    private static int rotationOf(StreamInformation stream) {
        try {
            JSONObject tags = stream.getTags();
            if (tags != null) {
                String rotate = tags.optString("rotate", "");
                if (!rotate.isEmpty()) {
                    int r = Integer.parseInt(rotate.trim());
                    return ((r % 360) + 360) % 360;
                }
            }
            JSONObject props = stream.getAllProperties();
            if (props != null) {
                JSONArray side = props.optJSONArray("side_data_list");
                if (side != null) {
                    for (int i = 0; i < side.length(); i++) {
                        JSONObject item = side.optJSONObject(i);
                        if (item != null && item.has("rotation")) {
                            int r = item.optInt("rotation", 0);
                            return ((r % 360) + 360) % 360;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Rotation is best-effort; 0 keeps the coded size.
        }
        return 0;
    }

    // ------------------------------------------------------------ OCR run

    private static final class FrameResult {
        long timeMs;
        String text = "";
        int boxL, boxT, boxR, boxB;
        boolean hasBox;
    }

    /**
     * OCRs the video (or only the first {@link #SAMPLE_SEC} seconds when
     * {@code sampleOnly}) and returns timed cues. Runs on the caller's
     * thread; check {@code cancel} between frames.
     */
    public static List<HardsubCue> runOcr(Context context, Uri videoUri, VideoInfo info,
                                          int scanArea, boolean sampleOnly,
                                          Progress progress, Cancel cancel) throws Exception {
        double duration = info != null && info.durationSec > 0 ? info.durationSec : -1;
        double scanSec = sampleOnly ? SAMPLE_SEC : duration;
        if (scanSec <= 0) {
            scanSec = sampleOnly ? SAMPLE_SEC : CHUNK_SEC;
        }
        int totalFramesEst = Math.max(1, (int) Math.ceil(scanSec * FPS));

        File workDir = new File(context.getCacheDir(), "hardsub");
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new Exception("cache dir");
        }
        cleanDir(workDir);

        List<FrameResult> frames = new ArrayList<>();
        TextRecognizer recognizer =
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            int framesDone = 0;
            double chunkStart = 0;
            while (chunkStart < scanSec) {
                if (cancel != null && cancel.cancelled()) {
                    break;
                }
                double len = Math.min(CHUNK_SEC, scanSec - chunkStart);
                List<File> chunkFrames = extractChunk(context, videoUri, workDir,
                        chunkStart, len, cancel);
                for (int i = 0; i < chunkFrames.size(); i++) {
                    if (cancel != null && cancel.cancelled()) {
                        break;
                    }
                    File frameFile = chunkFrames.get(i);
                    FrameResult fr = ocrFrame(recognizer, frameFile, info, scanArea);
                    fr.timeMs = Math.round((chunkStart + i * (1.0 / FPS)) * 1000);
                    frames.add(fr);
                    //noinspection ResultOfMethodCallIgnored
                    frameFile.delete();
                    framesDone++;
                    if (progress != null) {
                        progress.onProgress(Math.min(99, framesDone * 100 / totalFramesEst));
                    }
                }
                cleanDir(workDir);
                chunkStart += CHUNK_SEC;
            }
        } finally {
            try {
                recognizer.close();
            } catch (Exception ignored) {
                // Best effort.
            }
            cleanDir(workDir);
        }
        if (progress != null) {
            progress.onProgress(100);
        }
        return buildCues(frames);
    }

    /**
     * Extracts one chunk of frames. Tries fast input seeking first; if
     * that yields no frames (some containers/SAF combos), retries with
     * output seeking.
     */
    private static List<File> extractChunk(Context context, Uri videoUri, File workDir,
                                           double startSec, double lenSec,
                                           Cancel cancel) throws Exception {
        List<File> frames = runExtract(context, videoUri, workDir, startSec, lenSec, true);
        if (frames.isEmpty() && (cancel == null || !cancel.cancelled())) {
            frames = runExtract(context, videoUri, workDir, startSec, lenSec, false);
        }
        return frames;
    }

    private static List<File> runExtract(Context context, Uri videoUri, File workDir,
                                         double startSec, double lenSec,
                                         boolean inputSeek) throws Exception {
        cleanDir(workDir);
        String saf = FFmpegKitConfig.getSafParameterForRead(context, videoUri);
        if (saf == null || saf.isEmpty()) {
            throw new Exception("saf read");
        }
        String pattern = new File(workDir, "hs_%06d.jpg").getAbsolutePath();
        List<String> args = new ArrayList<>();
        args.add("-y");
        if (inputSeek) {
            args.add("-ss");
            args.add(String.format(Locale.US, "%.3f", startSec));
        }
        args.add("-i");
        args.add(saf);
        if (!inputSeek) {
            args.add("-ss");
            args.add(String.format(Locale.US, "%.3f", startSec));
        }
        args.add("-t");
        args.add(String.format(Locale.US, "%.3f", lenSec));
        args.add("-vf");
        args.add("fps=" + FPS);
        args.add("-q:v");
        args.add("3");
        args.add(pattern);
        FFmpegSession session = FFmpegKit.executeWithArguments(args.toArray(new String[0]));
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (rc != null && ReturnCode.isCancel(rc)) {
            return new ArrayList<>();
        }
        File[] files = workDir.listFiles((dir, name) ->
                name.startsWith("hs_") && name.endsWith(".jpg"));
        List<File> out = new ArrayList<>();
        if (files != null) {
            Collections.addAll(out, files);
            Collections.sort(out, Comparator.comparing(File::getName));
        }
        return out;
    }

    /** OCRs one frame image; returns text + box in display coordinates. */
    private static FrameResult ocrFrame(TextRecognizer recognizer, File frameFile,
                                        VideoInfo info, int scanArea) {
        FrameResult result = new FrameResult();
        Bitmap bitmap = null;
        Bitmap scaled = null;
        try {
            bitmap = BitmapFactory.decodeFile(frameFile.getAbsolutePath());
            if (bitmap == null) {
                return result;
            }
            Bitmap ocrBitmap = bitmap;
            if (bitmap.getWidth() > OCR_MAX_WIDTH) {
                int newH = Math.max(1,
                        bitmap.getHeight() * OCR_MAX_WIDTH / bitmap.getWidth());
                scaled = Bitmap.createScaledBitmap(bitmap, OCR_MAX_WIDTH, newH, true);
                ocrBitmap = scaled;
            }
            int ocrW = ocrBitmap.getWidth();
            int ocrH = ocrBitmap.getHeight();
            InputImage image = InputImage.fromBitmap(ocrBitmap, 0);
            Text text = Tasks.await(recognizer.process(image));
            if (text == null) {
                return result;
            }
            // Collect lines (text + box) inside the scan zone.
            List<Text.Line> lines = new ArrayList<>();
            for (Text.TextBlock block : text.getTextBlocks()) {
                for (Text.Line line : block.getLines()) {
                    Rect box = line.getBoundingBox();
                    String lineText = line.getText() == null ? "" : line.getText().trim();
                    if (box == null || lineText.length() < 2) {
                        continue;
                    }
                    if (!SrtParser.hasLetter(lineText)) {
                        continue;
                    }
                    // Drop specks: text shorter than ~1.2% of frame height.
                    if (box.height() < ocrH * 0.012) {
                        continue;
                    }
                    int centerY = (box.top + box.bottom) / 2;
                    if (scanArea != SCAN_FULL_FRAME && centerY <= ocrH * 0.40) {
                        continue;
                    }
                    lines.add(line);
                }
            }
            if (lines.isEmpty()) {
                return result;
            }
            // Group lines by vertical overlap, top to bottom.
            Collections.sort(lines, (a, b) -> {
                Rect ra = a.getBoundingBox();
                Rect rb = b.getBoundingBox();
                int cy = Integer.compare((ra.top + ra.bottom) / 2, (rb.top + rb.bottom) / 2);
                return cy != 0 ? cy : Integer.compare(ra.left, rb.left);
            });
            List<List<Text.Line>> groups = new ArrayList<>();
            for (Text.Line line : lines) {
                Rect box = line.getBoundingBox();
                List<Text.Line> target = null;
                for (List<Text.Line> group : groups) {
                    Rect gb = groupBox(group);
                    int overlap = Math.min(gb.bottom, box.bottom)
                            - Math.max(gb.top, box.top);
                    int minH = Math.min(gb.height(), box.height());
                    if (overlap > minH * 0.4) {
                        target = group;
                        break;
                    }
                }
                if (target == null) {
                    target = new ArrayList<>();
                    groups.add(target);
                }
                target.add(line);
            }
            StringBuilder sb = new StringBuilder();
            Rect union = null;
            for (List<Text.Line> group : groups) {
                Collections.sort(group, (a, b) -> Integer.compare(
                        a.getBoundingBox().left, b.getBoundingBox().left));
                StringBuilder lineSb = new StringBuilder();
                for (Text.Line line : group) {
                    if (lineSb.length() > 0) {
                        lineSb.append(' ');
                    }
                    lineSb.append(line.getText().trim());
                    Rect b = line.getBoundingBox();
                    if (union == null) {
                        union = new Rect(b);
                    } else {
                        union.union(b);
                    }
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(lineSb);
            }
            result.text = sb.toString().trim();
            if (union != null && !result.text.isEmpty()) {
                double scaleX = info != null && info.displayW > 0
                        ? (double) info.displayW / ocrW : 1.0;
                double scaleY = info != null && info.displayH > 0
                        ? (double) info.displayH / ocrH : 1.0;
                result.boxL = (int) Math.round(union.left * scaleX);
                result.boxT = (int) Math.round(union.top * scaleY);
                result.boxR = (int) Math.round(union.right * scaleX);
                result.boxB = (int) Math.round(union.bottom * scaleY);
                result.hasBox = true;
            }
            return result;
        } catch (Exception e) {
            // One bad frame must not kill the whole OCR run.
            return result;
        } finally {
            if (scaled != null && scaled != bitmap) {
                scaled.recycle();
            }
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    private static Rect groupBox(List<Text.Line> group) {
        Rect union = null;
        for (Text.Line line : group) {
            Rect b = line.getBoundingBox();
            if (b == null) {
                continue;
            }
            if (union == null) {
                union = new Rect(b);
            } else {
                union.union(b);
            }
        }
        return union == null ? new Rect() : union;
    }

    // ------------------------------------------------------------ photo OCR

    /** One text block found in a photo (box in photo coordinates). */
    public static final class PhotoBlock {
        public String text = "";
        public Rect box = new Rect();
    }

    /** OCR input width cap for photos (boxes are scaled back). */
    private static final int PHOTO_OCR_MAX_WIDTH = 2048;

    /**
     * OCRs a photo bitmap and returns its text blocks with boxes in
     * the bitmap's own coordinates. Runs on the caller's thread.
     * Returns an empty list when no text is found.
     */
    public static List<PhotoBlock> ocrPhoto(Bitmap bitmap) {
        List<PhotoBlock> out = new ArrayList<>();
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return out;
        }
        Bitmap scaled = null;
        TextRecognizer recognizer =
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            Bitmap ocrBitmap = bitmap;
            if (bitmap.getWidth() > PHOTO_OCR_MAX_WIDTH) {
                int newH = Math.max(1, bitmap.getHeight() * PHOTO_OCR_MAX_WIDTH
                        / bitmap.getWidth());
                scaled = Bitmap.createScaledBitmap(bitmap, PHOTO_OCR_MAX_WIDTH,
                        newH, true);
                ocrBitmap = scaled;
            }
            double scaleX = (double) bitmap.getWidth() / ocrBitmap.getWidth();
            double scaleY = (double) bitmap.getHeight() / ocrBitmap.getHeight();
            InputImage image = InputImage.fromBitmap(ocrBitmap, 0);
            Text text = Tasks.await(recognizer.process(image));
            if (text == null) {
                return out;
            }
            for (Text.TextBlock block : text.getTextBlocks()) {
                Rect box = block.getBoundingBox();
                if (box == null) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                for (Text.Line line : block.getLines()) {
                    String lineText = line.getText() == null
                            ? "" : line.getText().trim();
                    if (lineText.isEmpty()) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(lineText);
                }
                String blockText = sb.toString().trim();
                if (blockText.isEmpty() || !SrtParser.hasLetter(blockText)) {
                    continue;
                }
                PhotoBlock pb = new PhotoBlock();
                pb.text = blockText;
                pb.box = new Rect(
                        (int) Math.round(box.left * scaleX),
                        (int) Math.round(box.top * scaleY),
                        (int) Math.round(box.right * scaleX),
                        (int) Math.round(box.bottom * scaleY));
                if (pb.box.width() > 0 && pb.box.height() > 0) {
                    out.add(pb);
                }
            }
            // Reading order: top to bottom, then left to right.
            Collections.sort(out, (a, b) -> {
                int cy = Integer.compare((a.box.top + a.box.bottom) / 2,
                        (b.box.top + b.box.bottom) / 2);
                return cy != 0 ? cy : Integer.compare(a.box.left, b.box.left);
            });
            return out;
        } catch (Exception e) {
            return out;
        } finally {
            try {
                recognizer.close();
            } catch (Exception ignored) {
                // Best effort.
            }
            if (scaled != null && scaled != bitmap) {
                scaled.recycle();
            }
        }
    }

    // ------------------------------------------------------------ frame grab

    /**
     * Grabs one video frame at {@code timeMs} for the timeline
     * editor's frame-preview fallback. Tries MediaMetadataRetriever
     * first, then an FFmpeg frame grab. Returns null on failure.
     * Runs on the caller's thread.
     */
    public static Bitmap grabFrame(Context context, Uri videoUri, long timeMs,
                                   int maxWidth) {
        Bitmap frame = grabFrameRetriever(context, videoUri, timeMs, maxWidth);
        if (frame != null) {
            return frame;
        }
        return grabFrameFfmpeg(context, videoUri, timeMs, maxWidth);
    }

    private static Bitmap grabFrameRetriever(Context context, Uri videoUri,
                                             long timeMs, int maxWidth) {
        android.media.MediaMetadataRetriever retriever =
                new android.media.MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, videoUri);
            Bitmap frame = retriever.getFrameAtTime(timeMs * 1000,
                    android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) {
                return null;
            }
            return scaleDown(frame, maxWidth);
        } catch (Exception e) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
                // Best effort.
            }
        }
    }

    private static Bitmap grabFrameFfmpeg(Context context, Uri videoUri,
                                          long timeMs, int maxWidth) {
        File dir = new File(context.getCacheDir(), "frames");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File outFile = new File(dir, "frame.jpg");
        try {
            String saf = FFmpegKitConfig.getSafParameterForRead(context, videoUri);
            if (saf == null || saf.isEmpty()) {
                return null;
            }
            List<String> args = new ArrayList<>();
            args.add("-y");
            args.add("-ss");
            args.add(String.format(Locale.US, "%.3f", timeMs / 1000.0));
            args.add("-i");
            args.add(saf);
            args.add("-frames:v");
            args.add("1");
            args.add("-q:v");
            args.add("3");
            args.add(outFile.getAbsolutePath());
            FFmpegSession session =
                    FFmpegKit.executeWithArguments(args.toArray(new String[0]));
            ReturnCode rc = session == null ? null : session.getReturnCode();
            if (rc == null || !ReturnCode.isSuccess(rc) || !outFile.exists()) {
                return null;
            }
            Bitmap frame = BitmapFactory.decodeFile(outFile.getAbsolutePath());
            if (frame == null) {
                return null;
            }
            return scaleDown(frame, maxWidth);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap scaleDown(Bitmap frame, int maxWidth) {
        if (maxWidth <= 0 || frame.getWidth() <= maxWidth) {
            return frame;
        }
        int newH = Math.max(1, frame.getHeight() * maxWidth / frame.getWidth());
        Bitmap scaled = Bitmap.createScaledBitmap(frame, maxWidth, newH, true);
        if (scaled != frame) {
            frame.recycle();
        }
        return scaled;
    }

    // ------------------------------------------------------------ cue build

    /** Groups per-frame OCR results into timed cues. */
    static List<HardsubCue> buildCues(List<FrameResult> frames) {
        List<HardsubCue> cues = new ArrayList<>();
        List<FrameResult> current = new ArrayList<>();
        String currentNorm = null;
        for (FrameResult fr : frames) {
            String norm = normalize(fr.text);
            if (norm.isEmpty()) {
                flushCue(cues, current);
                current = new ArrayList<>();
                currentNorm = null;
                continue;
            }
            if (currentNorm == null) {
                current.add(fr);
                currentNorm = norm;
            } else if (similar(currentNorm, norm)) {
                current.add(fr);
                // Keep the comparison anchor fresh for slow OCR drift.
                currentNorm = norm;
            } else {
                flushCue(cues, current);
                current = new ArrayList<>();
                current.add(fr);
                currentNorm = norm;
            }
        }
        flushCue(cues, current);

        // Drop very short cues unless isolated; merge close same-text cues.
        List<HardsubCue> filtered = new ArrayList<>();
        for (int i = 0; i < cues.size(); i++) {
            HardsubCue cue = cues.get(i);
            long dur = cue.endMs - cue.startMs;
            if (dur < 400) {
                long gapPrev = i > 0 ? cue.startMs - cues.get(i - 1).endMs : Long.MAX_VALUE;
                long gapNext = i + 1 < cues.size()
                        ? cues.get(i + 1).startMs - cue.endMs : Long.MAX_VALUE;
                if (gapPrev <= 1000 || gapNext <= 1000) {
                    continue;
                }
            }
            filtered.add(cue);
        }
        List<HardsubCue> merged = new ArrayList<>();
        for (HardsubCue cue : filtered) {
            if (!merged.isEmpty()) {
                HardsubCue last = merged.get(merged.size() - 1);
                if (normalize(last.text).equals(normalize(cue.text))
                        && cue.startMs - last.endMs < 300) {
                    last.endMs = cue.endMs;
                    last.unionBox(cue);
                    continue;
                }
            }
            merged.add(cue);
        }
        return merged;
    }

    private static void flushCue(List<HardsubCue> cues, List<FrameResult> group) {
        if (group.isEmpty()) {
            return;
        }
        // Most frequent raw variant wins; ties go to the longest.
        Map<String, Integer> counts = new HashMap<>();
        for (FrameResult fr : group) {
            Integer c = counts.get(fr.text);
            counts.put(fr.text, c == null ? 1 : c + 1);
        }
        String best = group.get(0).text;
        int bestCount = -1;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            int c = e.getValue();
            if (c > bestCount
                    || (c == bestCount && e.getKey().length() > best.length())) {
                best = e.getKey();
                bestCount = c;
            }
        }
        HardsubCue cue = new HardsubCue();
        cue.startMs = group.get(0).timeMs;
        cue.endMs = group.get(group.size() - 1).timeMs + 500;
        cue.text = best;
        for (FrameResult fr : group) {
            if (fr.hasBox) {
                HardsubCue tmp = new HardsubCue();
                tmp.boxL = fr.boxL;
                tmp.boxT = fr.boxT;
                tmp.boxR = fr.boxR;
                tmp.boxB = fr.boxB;
                tmp.hasBox = true;
                cue.unionBox(tmp);
            }
        }
        cues.add(cue);
    }

    /** Comparison form: lowercase, collapsed whitespace, trimmed. */
    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** Exact match or Levenshtein ratio >= 0.85. */
    static boolean similar(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        int max = Math.max(a.length(), b.length());
        if (max == 0) {
            return true;
        }
        int dist = levenshtein(a, b);
        return 1.0 - (double) dist / max >= 0.85;
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[b.length()];
    }

    private static void cleanDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
