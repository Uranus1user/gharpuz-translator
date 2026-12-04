package com.example.gharpuztranslator;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Subtitle file reading / writing for the editor (v1.0):
 * SRT, WebVTT and ASS/SSA in; SRT and ASS out. Also decodes text files
 * in UTF-8 / UTF-16 (BOM) and falls back to Windows-1256, the usual
 * encoding of older Persian subtitles.
 */
public final class SubtitleIO {

    private SubtitleIO() {
    }

    private static final Pattern TIME_RANGE = Pattern.compile(
            "((?:\\d{1,2}:)?\\d{1,2}:\\d{1,2}(?:[.,]\\d{1,3})?)\\s*-->\\s*"
                    + "((?:\\d{1,2}:)?\\d{1,2}:\\d{1,2}(?:[.,]\\d{1,3})?)");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ASS_OVERRIDE = Pattern.compile("\\{[^}]*\\}");

    // ------------------------------------------------------------ decode

    /** Decodes subtitle bytes: BOM → UTF-8 (strict) → Windows-1256. */
    public static String decode(byte[] bytes) {
        if (bytes == null) {
            return "";
        }
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(bytes, Charset.forName("windows-1256"));
            } catch (Exception ignored) {
                return new String(bytes, StandardCharsets.ISO_8859_1);
            }
        }
    }

    // ------------------------------------------------------------ parse

    /** Parses SRT, VTT or ASS/SSA (format sniffed from the content). */
    public static List<TimelineView.TlCue> parse(String content) {
        if (content == null) {
            return new ArrayList<>();
        }
        String text = content;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        String head = text.length() > 2000 ? text.substring(0, 2000) : text;
        if (head.contains("[Script Info]") || head.contains("[Events]")
                || text.contains("\nDialogue:")) {
            return parseAss(text);
        }
        return parseSrtOrVtt(text);
    }

    private static List<TimelineView.TlCue> parseSrtOrVtt(String text) {
        List<TimelineView.TlCue> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            Matcher m = TIME_RANGE.matcher(lines[i]);
            if (!m.find()) {
                i++;
                continue;
            }
            long start = parseTime(m.group(1));
            long end = parseTime(m.group(2));
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < lines.length && !lines[i].trim().isEmpty()) {
                // A following timestamp line without a blank line between.
                if (TIME_RANGE.matcher(lines[i]).find()) {
                    break;
                }
                String line = cleanMarkup(lines[i]);
                if (!line.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(line);
                }
                i++;
            }
            // Drop a trailing numeric index line accidentally captured.
            String cueText = sb.toString().trim();
            if (start >= 0 && end > start) {
                out.add(new TimelineView.TlCue(start, end, cueText));
            }
        }
        // SRT index lines of the NEXT cue end up as the last text line
        // when files have no blank separators: strip pure numbers.
        for (TimelineView.TlCue cue : out) {
            String[] parts = cue.text.split("\n");
            if (parts.length > 1 && parts[parts.length - 1].trim().matches("\\d+")) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < parts.length - 1; k++) {
                    if (k > 0) {
                        sb.append('\n');
                    }
                    sb.append(parts[k]);
                }
                cue.text = sb.toString();
            }
        }
        return out;
    }

    private static List<TimelineView.TlCue> parseAss(String text) {
        List<TimelineView.TlCue> out = new ArrayList<>();
        String[] lines = text.split("\n");
        boolean inEvents = false;
        int startIdx = 1;
        int endIdx = 2;
        int textIdx = 9;
        int fieldCount = 10;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("[")) {
                inEvents = line.equalsIgnoreCase("[Events]");
                continue;
            }
            if (!inEvents) {
                continue;
            }
            if (line.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] f = line.substring(7).split(",");
                fieldCount = f.length;
                for (int k = 0; k < f.length; k++) {
                    String name = f[k].trim().toLowerCase(Locale.ROOT);
                    if ("start".equals(name)) {
                        startIdx = k;
                    } else if ("end".equals(name)) {
                        endIdx = k;
                    } else if ("text".equals(name)) {
                        textIdx = k;
                    }
                }
                continue;
            }
            if (!line.regionMatches(true, 0, "Dialogue:", 0, 9)) {
                continue;
            }
            String[] parts = line.substring(9).split(",", fieldCount);
            if (parts.length <= Math.max(textIdx, Math.max(startIdx, endIdx))) {
                continue;
            }
            long start = parseTime(parts[startIdx].trim());
            long end = parseTime(parts[endIdx].trim());
            String t = parts[textIdx];
            t = ASS_OVERRIDE.matcher(t).replaceAll("");
            t = t.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim();
            if (start >= 0 && end > start && !t.isEmpty()) {
                out.add(new TimelineView.TlCue(start, end, t));
            }
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(a.startMs, b.startMs));
        return out;
    }

    private static String cleanMarkup(String line) {
        String s = HTML_TAG.matcher(line).replaceAll("");
        s = ASS_OVERRIDE.matcher(s).replaceAll("");
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ").trim();
    }

    /** "h:mm:ss,mmm", "mm:ss.mmm", "h:mm:ss.cc" (ASS) → ms, -1 on error. */
    public static long parseTime(String s) {
        if (s == null) {
            return -1;
        }
        try {
            String t = s.trim().replace(',', '.');
            String frac = "0";
            int dot = t.lastIndexOf('.');
            if (dot >= 0) {
                frac = t.substring(dot + 1);
                t = t.substring(0, dot);
            }
            String[] p = t.split(":");
            long h = 0;
            long m;
            long sec;
            if (p.length == 3) {
                h = Long.parseLong(p[0]);
                m = Long.parseLong(p[1]);
                sec = Long.parseLong(p[2]);
            } else if (p.length == 2) {
                m = Long.parseLong(p[0]);
                sec = Long.parseLong(p[1]);
            } else {
                return -1;
            }
            long ms;
            if (frac.length() == 1) {
                ms = Long.parseLong(frac) * 100;
            } else if (frac.length() == 2) {
                ms = Long.parseLong(frac) * 10;
            } else {
                ms = Long.parseLong(frac.substring(0, 3));
            }
            return ((h * 60 + m) * 60 + sec) * 1000 + ms;
        } catch (Exception e) {
            return -1;
        }
    }

    // ------------------------------------------------------------ write

    public static String formatSrtTime(long ms) {
        long v = Math.max(0, ms);
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", v / 3600000,
                (v / 60000) % 60, (v / 1000) % 60, v % 1000);
    }

    /** Editor display format: m:ss.mmm (h:mm:ss.mmm past an hour). */
    public static String formatEditTime(long ms) {
        long v = Math.max(0, ms);
        long h = v / 3600000;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d.%03d", h,
                    (v / 60000) % 60, (v / 1000) % 60, v % 1000);
        }
        return String.format(Locale.US, "%02d:%02d.%03d", v / 60000,
                (v / 1000) % 60, v % 1000);
    }

    private static String formatAssTime(long ms) {
        long v = Math.max(0, ms);
        long cs = (v % 1000) / 10;
        return String.format(Locale.US, "%d:%02d:%02d.%02d", v / 3600000,
                (v / 60000) % 60, (v / 1000) % 60, cs);
    }

    public static String toSrt(List<TimelineView.TlCue> cues) {
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (TimelineView.TlCue cue : cues) {
            String text = cue.text == null ? "" : cue.text.trim();
            if (text.isEmpty()) {
                continue; // empty cues are not valid SRT entries
            }
            sb.append(n++).append("\r\n");
            sb.append(formatSrtTime(cue.startMs)).append(" --> ")
                    .append(formatSrtTime(cue.endMs)).append("\r\n");
            sb.append(text.replace("\r", "").replace("\n", "\r\n")).append("\r\n\r\n");
        }
        return sb.toString();
    }

    /** Number of cues that have text (what {@link #toSrt} writes). */
    public static int countNonEmpty(List<TimelineView.TlCue> cues) {
        int n = 0;
        for (TimelineView.TlCue cue : cues) {
            if (cue.text != null && !cue.text.trim().isEmpty()) {
                n++;
            }
        }
        return n;
    }

    /**
     * Builds an ASS script for burning with the chosen style. The
     * script uses a 720-line canvas (PlayResY=720) so the style's size
     * means the same thing in the preview and in the video.
     */
    public static String toAss(List<TimelineView.TlCue> cues, SubStyle style,
                               String fontFamily, int videoW, int videoH) {
        int resY = 720;
        int resX = (videoW > 0 && videoH > 0)
                ? Math.max(320, Math.round(720f * videoW / videoH)) : 1280;
        String family = fontFamily == null || fontFamily.isEmpty() ? "Sans" : fontFamily;
        int alignment = style.position == SubStyle.POS_TOP ? 8
                : (style.position == SubStyle.POS_MIDDLE ? 5 : 2);
        int borderStyle = style.boxEnabled ? 3 : 1;
        String outlineColor = style.boxEnabled ? assColor(style.boxColor)
                : assColor(style.outlineColor);
        float outline = style.boxEnabled ? Math.max(2, style.outlineWidth) : style.outlineWidth;
        StringBuilder sb = new StringBuilder();
        sb.append("[Script Info]\n");
        sb.append("ScriptType: v4.00+\n");
        sb.append("PlayResX: ").append(resX).append('\n');
        sb.append("PlayResY: ").append(resY).append('\n');
        sb.append("WrapStyle: 0\n");
        sb.append("ScaledBorderAndShadow: yes\n\n");
        sb.append("[V4+ Styles]\n");
        sb.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, "
                + "OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, "
                + "ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, "
                + "MarginR, MarginV, Encoding\n");
        sb.append("Style: Default,").append(family.replace(",", " ")).append(',')
                .append(style.sizePx).append(',')
                .append(assColor(style.textColor)).append(',')
                .append(assColor(style.textColor)).append(',')
                .append(outlineColor).append(',')
                .append(assColor(style.boxEnabled ? style.boxColor : 0x99000000)).append(',')
                .append(style.bold ? -1 : 0).append(",0,0,0,100,100,0,0,")
                .append(borderStyle).append(',')
                .append(String.format(Locale.US, "%.1f", outline)).append(',')
                .append(style.shadow ? 1 : 0).append(',')
                .append(alignment).append(",30,30,").append(style.marginV)
                .append(",1\n\n");
        sb.append("[Events]\n");
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, "
                + "Effect, Text\n");
        for (TimelineView.TlCue cue : cues) {
            String text = cue.text == null ? "" : cue.text.trim();
            if (text.isEmpty()) {
                continue;
            }
            String t = text.replace("\r", "").replace("{", "(").replace("}", ")")
                    .replace("\n", "\\N");
            sb.append("Dialogue: 0,").append(formatAssTime(cue.startMs)).append(',')
                    .append(formatAssTime(cue.endMs)).append(",Default,,0,0,0,,")
                    .append(t).append('\n');
        }
        return sb.toString();
    }

    /** ARGB int → ASS &HAABBGGRR (ASS alpha: 00 = opaque). */
    static String assColor(int argb) {
        int a = 255 - ((argb >>> 24) & 0xFF);
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return String.format(Locale.US, "&H%02X%02X%02X%02X", a, b, g, r);
    }
}
