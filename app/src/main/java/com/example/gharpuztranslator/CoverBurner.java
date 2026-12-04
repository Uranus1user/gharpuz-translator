package com.example.gharpuztranslator;

import android.content.Context;

import com.arthenica.ffmpegkit.FFmpegKitConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the FFmpeg pieces that cover burned-in text with a patch and
 * show the translation on it (v1.1):
 *  - a drawbox per cue, exactly over the OCR box (+margin), filled with
 *    the cover colour at the chosen opacity;
 *  - an ASS subtitle track (libass) whose dialogues are positioned at
 *    each box centre with a font size derived from the box height.
 * The burn itself mirrors AttachService.buildHardCommand: native mpeg4
 * re-encode (-q:v 3), audio copied, argument-array commands so the
 * single quotes inside the filter description survive.
 */
public final class CoverBurner {

    private CoverBurner() {
    }

    public static final int POS_AUTO = AppPrefs.HS_POS_AUTO;
    public static final int POS_BOTTOM = AppPrefs.HS_POS_BOTTOM;
    public static final int POS_TOP = AppPrefs.HS_POS_TOP;

    /** Font directory + family prepared for the subtitles filter. */
    public static final class FontSetup {
        public File fontDir;
        /** Null for the system font (libass picks its default). */
        public String fontFamily;
    }

    /**
     * Extracts/registers the chosen font exactly like AttachService
     * does for hard subs. Returns null when the font cannot be prepared.
     */
    public static FontSetup prepareFonts(Context context, String fontKey) {
        String key = fontKey == null || !AttachService.isKnownFont(fontKey)
                ? AttachService.FONT_VAZIRMATN : fontKey;
        FontSetup setup = new FontSetup();
        if (AttachService.FONT_SYSTEM.equals(key)) {
            List<String> dirs = new ArrayList<>();
            File system = new File("/system/fonts");
            if (system.isDirectory()) {
                dirs.add(system.getAbsolutePath());
            }
            File product = new File("/product/fonts");
            if (product.isDirectory()) {
                dirs.add(product.getAbsolutePath());
            }
            if (dirs.isEmpty()) {
                return null;
            }
            setup.fontDir = new File(dirs.get(0));
            setup.fontFamily = null;
            FFmpegKitConfig.setFontDirectoryList(context, dirs, new HashMap<String, String>());
            return setup;
        }
        String assetName = AttachService.fontAssetFileName(key);
        if (assetName == null) {
            return null;
        }
        File dir = new File(context.getFilesDir(), "fonts");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File dest = new File(dir, assetName);
        if (!dest.exists() || dest.length() == 0) {
            try (InputStream in = context.getAssets().open("fonts/" + assetName);
                 OutputStream out = new FileOutputStream(dest)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            } catch (IOException e) {
                return null;
            }
        }
        setup.fontDir = dir;
        setup.fontFamily = AttachService.fontFamilyName(key);
        Map<String, String> fontMap = new HashMap<>();
        fontMap.put(assetName, setup.fontFamily);
        FFmpegKitConfig.setFontDirectory(context, dir.getAbsolutePath(), fontMap);
        return setup;
    }

    /** ASS colour for a cover text-colour key (adds black to AttachService's set). */
    public static String assTextColor(String key) {
        if (AppPrefs.HS_TEXT_BLACK.equals(key)) {
            return "&H000000&";
        }
        return AttachService.assColorForKey(key);
    }

    private static String outlineColorFor(String textColorKey) {
        return AppPrefs.HS_TEXT_BLACK.equals(textColorKey) ? "&HFFFFFF&" : "&H000000&";
    }

    /** Escapes ASS dialogue text (override braces, backslash, newlines). */
    static String assEscape(String text) {
        if (text == null) {
            return "";
        }
        String out = text.replace("\\", "\\\\")
                .replace("{", "\\{")
                .replace("}", "\\}");
        return out.replace("\n", "\\N");
    }

    /** Font size for a cue from its box height and line count. */
    static int fontSizeFor(HardsubCue cue, int displayH) {
        int lines = Math.max(1, cue.displayText().split("\n", -1).length);
        int boxH = cue.hasBox && cue.boxHeight() > 0
                ? cue.boxHeight() : (int) (displayH * 0.06);
        int perLine = Math.max(10, boxH / lines);
        int size = Math.round(perLine * 0.62f);
        int max = Math.max(16, Math.round(displayH * 0.09f));
        return Math.max(16, Math.min(size, max));
    }

    /** Cover centre for a cue under the given position mode. */
    private static int[] coverCenter(HardsubCue cue, int w, int h, int positionMode) {
        if (positionMode == POS_BOTTOM) {
            return new int[]{w / 2, Math.round(h * 0.90f)};
        }
        if (positionMode == POS_TOP) {
            return new int[]{w / 2, Math.round(h * 0.10f)};
        }
        if (cue.hasBox) {
            return new int[]{cue.boxCenterX(), cue.boxCenterY()};
        }
        return new int[]{w / 2, Math.round(h * 0.90f)};
    }

    /**
     * ASS track with only the cover texts (style "Cover"), each dialogue
     * positioned at its box centre.
     */
    public static String buildCoverAss(List<HardsubCue> patches, int displayW, int displayH,
                                       String fontFamily, String textColorKey,
                                       int positionMode) {
        StringBuilder sb = new StringBuilder();
        appendAssHeader(sb, displayW, displayH);
        appendCoverStyle(sb, fontFamily, textColorKey);
        sb.append("\n[Events]\n");
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
        appendCoverDialogues(sb, patches, displayW, displayH, positionMode);
        return sb.toString();
    }

    /**
     * One ASS track carrying both the cover texts (style "Cover") and
     * the main subtitles (style "Main", bottom/top like the existing
     * hard-sub burn), so a single subtitles filter renders both.
     */
    public static String buildCombinedAss(List<HardsubCue> patches, List<SrtCue> mainCues,
                                          int displayW, int displayH,
                                          String fontFamily, String coverTextColorKey,
                                          int positionMode,
                                          int mainFontSize, String mainColorKey,
                                          int mainOutline, boolean mainTop) {
        StringBuilder sb = new StringBuilder();
        appendAssHeader(sb, displayW, displayH);
        appendCoverStyle(sb, fontFamily, coverTextColorKey);
        sb.append("Style: Main,");
        sb.append(fontFamily == null ? "Sans" : fontFamily).append(",");
        sb.append(mainFontSize).append(",");
        sb.append(AttachService.assColorForKey(mainColorKey)).append(",");
        sb.append("&H000000FF,&H00000000,&H00000000,");
        sb.append("0,0,0,0,100,100,0,0,1,");
        sb.append(mainOutline).append(",0,");
        sb.append(mainTop ? "8" : "2").append(",24,24,24,1\n");
        sb.append("\n[Events]\n");
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
        appendCoverDialogues(sb, patches, displayW, displayH, positionMode);
        if (mainCues != null) {
            for (SrtCue cue : mainCues) {
                long start = SrtWriter.startMsOf(cue.timestampLine);
                long end = SrtWriter.endMsOf(cue.timestampLine);
                if (start < 0 || end <= start) {
                    continue;
                }
                List<String> lines = cue.translatedLines.isEmpty()
                        ? cue.textLines : cue.translatedLines;
                String body = assEscape(String.join("\n", lines));
                if (body.trim().isEmpty()) {
                    continue;
                }
                sb.append("Dialogue: 0,")
                        .append(SrtWriter.formatAssTime(start)).append(",")
                        .append(SrtWriter.formatAssTime(end))
                        .append(",Main,,0,0,0,,")
                        .append(body).append("\n");
            }
        }
        return sb.toString();
    }

    private static void appendAssHeader(StringBuilder sb, int displayW, int displayH) {
        sb.append("[Script Info]\n");
        sb.append("ScriptType: v4.00+\n");
        sb.append("PlayResX: ").append(Math.max(16, displayW)).append("\n");
        sb.append("PlayResY: ").append(Math.max(16, displayH)).append("\n");
        sb.append("WrapStyle: 0\n");
        sb.append("ScaledBorderAndShadow: yes\n\n");
        sb.append("[V4+ Styles]\n");
        sb.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, "
                + "OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, "
                + "ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, "
                + "Alignment, MarginL, MarginR, MarginV, Encoding\n");
    }

    private static void appendCoverStyle(StringBuilder sb, String fontFamily,
                                         String textColorKey) {
        sb.append("Style: Cover,");
        sb.append(fontFamily == null ? "Sans" : fontFamily).append(",");
        sb.append("48,");
        sb.append(assTextColor(textColorKey)).append(",");
        sb.append("&H000000FF,");
        sb.append(outlineColorFor(textColorKey)).append(",");
        sb.append("&H00000000,");
        sb.append("0,0,0,0,100,100,0,0,1,2,0,5,0,0,0,1\n");
    }

    private static void appendCoverDialogues(StringBuilder sb, List<HardsubCue> patches,
                                             int displayW, int displayH, int positionMode) {
        if (patches == null) {
            return;
        }
        for (HardsubCue cue : patches) {
            String body = assEscape(cue.displayText());
            if (body.trim().isEmpty() || cue.endMs <= cue.startMs) {
                continue;
            }
            int[] center = coverCenter(cue, displayW, displayH, positionMode);
            int size = fontSizeFor(cue, displayH);
            sb.append("Dialogue: 0,")
                    .append(SrtWriter.formatAssTime(cue.startMs)).append(",")
                    .append(SrtWriter.formatAssTime(cue.endMs))
                    .append(",Cover,,0,0,0,,{\\pos(")
                    .append(center[0]).append(",").append(center[1])
                    .append(")\\fs").append(size).append("}")
                    .append(body).append("\n");
        }
    }

    /**
     * The drawbox filter chain covering every patch cue. Empty string
     * when there are no patches.
     */
    public static String buildDrawboxChain(List<HardsubCue> patches, int displayW,
                                           int displayH, String boxColorKey,
                                           double opacity01, int positionMode) {
        if (patches == null || patches.isEmpty() || displayW <= 0 || displayH <= 0) {
            return "";
        }
        double opacity = Math.max(0.0, Math.min(1.0, opacity01));
        String color = AppPrefs.HS_BOX_WHITE.equals(boxColorKey) ? "white" : "black";
        int margin = Math.max(6, Math.round(displayH * 0.012f));
        StringBuilder sb = new StringBuilder();
        for (HardsubCue cue : patches) {
            if (cue.endMs <= cue.startMs) {
                continue;
            }
            int x, y, w, h;
            if (positionMode == POS_BOTTOM || positionMode == POS_TOP) {
                int[] center = coverCenter(cue, displayW, displayH, positionMode);
                int boxH = cue.hasBox && cue.boxHeight() > 0
                        ? cue.boxHeight() : Math.round(displayH * 0.06f);
                x = Math.round(displayW * 0.05f);
                w = Math.round(displayW * 0.90f);
                h = boxH + 2 * margin;
                y = center[1] - h / 2;
            } else {
                if (!cue.hasBox) {
                    continue;
                }
                x = cue.boxL - margin;
                y = cue.boxT - margin;
                w = cue.boxWidth() + 2 * margin;
                h = cue.boxHeight() + 2 * margin;
            }
            x = Math.max(0, Math.min(x, displayW - 2));
            y = Math.max(0, Math.min(y, displayH - 2));
            w = Math.max(2, Math.min(w, displayW - x));
            h = Math.max(2, Math.min(h, displayH - y));
            if (sb.length() > 0) {
                sb.append(",");
            }
            sb.append("drawbox=x=").append(x)
                    .append(":y=").append(y)
                    .append(":w=").append(w)
                    .append(":h=").append(h)
                    .append(":color=").append(color)
                    .append("@").append(String.format(Locale.US, "%.2f", opacity))
                    .append(":t=fill:enable='between(t,")
                    .append(String.format(Locale.US, "%.2f", cue.startMs / 1000.0))
                    .append(",")
                    .append(String.format(Locale.US, "%.2f", cue.endMs / 1000.0))
                    .append(")'");
        }
        return sb.toString();
    }

    /** Full -vf value: drawbox chain (when any) + the subtitles filter. */
    public static String buildFilterChain(String drawboxChain, String assPath,
                                          String fontDirPath) {
        StringBuilder filter = new StringBuilder();
        if (drawboxChain != null && !drawboxChain.isEmpty()) {
            filter.append(drawboxChain).append(",");
        }
        filter.append("subtitles='").append(AttachService.escapeFilterPath(assPath)).append("'");
        if (fontDirPath != null) {
            filter.append(":fontsdir='")
                    .append(AttachService.escapeFilterPath(fontDirPath)).append("'");
        }
        return filter.toString();
    }

    /** Burn command: patches + ASS texts into the picture, audio copied. */
    public static String[] buildBurnCommand(String safVideo, String assPath,
                                            String fontDirPath, String drawboxChain,
                                            String safOut) {
        List<String> args = new ArrayList<>();
        args.add("-y");
        args.add("-i");
        args.add(safVideo);
        args.add("-vf");
        args.add(buildFilterChain(drawboxChain, assPath, fontDirPath));
        args.add("-c:v");
        args.add("mpeg4");
        args.add("-q:v");
        args.add("3");
        args.add("-c:a");
        args.add("copy");
        args.add(safOut);
        return args.toArray(new String[0]);
    }

    /**
     * One-pass command for "soft attach + burned patches": the video is
     * re-encoded with the cover patches, audio is copied, and the SRT is
     * muxed as a switchable subtitle track.
     */
    public static String[] buildBurnWithSoftCommand(String safVideo, String srtPath,
                                                    String assPath, String fontDirPath,
                                                    String drawboxChain, String safOut,
                                                    String container, String lang,
                                                    String title) {
        String subCodec = "mp4".equals(container) ? "mov_text" : "srt";
        List<String> args = new ArrayList<>();
        args.add("-y");
        args.add("-i");
        args.add(safVideo);
        args.add("-i");
        args.add(srtPath);
        args.add("-vf");
        args.add(buildFilterChain(drawboxChain, assPath, fontDirPath));
        args.add("-map");
        args.add("0:v:0");
        args.add("-map");
        args.add("0:a?");
        args.add("-map");
        args.add("1:0");
        args.add("-c:v");
        args.add("mpeg4");
        args.add("-q:v");
        args.add("3");
        args.add("-c:a");
        args.add("copy");
        args.add("-c:s");
        args.add(subCodec);
        args.add("-metadata:s:s:0");
        args.add("language=" + (lang == null || lang.isEmpty() ? "fa" : lang));
        String cleanTitle = AttachService.sanitizeTitle(title);
        if (!cleanTitle.isEmpty()) {
            args.add("-metadata:s:s:0");
            args.add("title=" + cleanTitle);
        }
        args.add(safOut);
        return args.toArray(new String[0]);
    }
}
