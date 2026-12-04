package com.example.gharpuztranslator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SRT writing + timestamp conversions for the v1.1 features (hardsub
 * cover, timeline editor, all-in-one). Complements SrtParser, which
 * keeps timestamps verbatim; here we work with millisecond times.
 */
public final class SrtWriter {

    private SrtWriter() {
    }

    /** "HH:MM:SS,mmm" for an SRT timestamp. */
    public static String formatMs(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long milli = ms % 1000;
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, milli);
    }

    /** "H:MM:SS.cc" for an ASS dialogue timestamp. */
    public static String formatAssTime(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long centi = (ms % 1000) / 10;
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, centi);
    }

    /** "MM:SS.mmm" for editor time fields. */
    public static String formatShort(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long m = ms / 60000;
        long s = (ms % 60000) / 1000;
        long milli = ms % 1000;
        return String.format(Locale.US, "%02d:%02d.%03d", m, s, milli);
    }

    /** Parses "MM:SS.mmm" (or "HH:MM:SS,mmm") back to ms; -1 on failure. */
    public static long parseShort(String text) {
        if (text == null) {
            return -1;
        }
        String t = text.trim().replace(',', '.');
        if (t.isEmpty()) {
            return -1;
        }
        try {
            String[] parts = t.split(":");
            if (parts.length == 2) {
                long m = Long.parseLong(parts[0].trim());
                double s = Double.parseDouble(parts[1].trim());
                return m * 60000 + Math.round(s * 1000);
            }
            if (parts.length == 3) {
                long h = Long.parseLong(parts[0].trim());
                long m = Long.parseLong(parts[1].trim());
                double s = Double.parseDouble(parts[2].trim());
                return h * 3600000 + m * 60000 + Math.round(s * 1000);
            }
            // Plain seconds, e.g. "12.5".
            double s = Double.parseDouble(t);
            return Math.round(s * 1000);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Start time (ms) of an SrtCue timestamp line; -1 when unparsable. */
    public static long startMsOf(String timestampLine) {
        return partMs(timestampLine, true);
    }

    /** End time (ms) of an SrtCue timestamp line; -1 when unparsable. */
    public static long endMsOf(String timestampLine) {
        return partMs(timestampLine, false);
    }

    private static long partMs(String timestampLine, boolean start) {
        if (timestampLine == null) {
            return -1;
        }
        String[] halves = timestampLine.split("-->");
        if (halves.length < 2) {
            return -1;
        }
        return parseShort(start ? halves[0] : halves[1]);
    }

    /** Builds an SRT timestamp line from millisecond times. */
    public static String timestampLine(long startMs, long endMs) {
        return formatMs(startMs) + " --> " + formatMs(endMs);
    }

    /** Serializes hardsub cues to SRT text (CRLF endings). */
    public static String toSrt(List<HardsubCue> cues, boolean translated) {
        StringBuilder sb = new StringBuilder();
        int counter = 1;
        for (HardsubCue cue : cues) {
            String body = translated ? cue.displayText() : cue.text;
            if (body == null || body.trim().isEmpty()) {
                continue;
            }
            sb.append(counter++).append("\r\n");
            sb.append(timestampLine(cue.startMs, cue.endMs)).append("\r\n");
            for (String line : body.split("\n", -1)) {
                sb.append(line).append("\r\n");
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    /** Converts hardsub cues to SrtCues (boxes are dropped). */
    public static List<SrtCue> toSrtCues(List<HardsubCue> cues, boolean translated) {
        List<SrtCue> out = new ArrayList<>();
        for (HardsubCue cue : cues) {
            SrtCue sc = new SrtCue();
            sc.timestampLine = timestampLine(cue.startMs, cue.endMs);
            sc.textLines.addAll(cue.lines());
            if (translated) {
                sc.translatedLines.addAll(cue.translatedLines());
            }
            out.add(sc);
        }
        return out;
    }

    /** Converts parsed SRT cues to hardsub cues (no boxes). */
    public static List<HardsubCue> fromSrtCues(List<SrtCue> cues) {
        List<HardsubCue> out = new ArrayList<>();
        for (SrtCue sc : cues) {
            long start = startMsOf(sc.timestampLine);
            long end = endMsOf(sc.timestampLine);
            if (start < 0) {
                continue;
            }
            if (end <= start) {
                end = start + 1000;
            }
            HardsubCue cue = new HardsubCue(start, end,
                    String.join("\n", sc.textLines));
            if (!sc.translatedLines.isEmpty()) {
                cue.translatedText = String.join("\n", sc.translatedLines);
            }
            out.add(cue);
        }
        return out;
    }

    /** Writes UTF-8 text to a file (creating parent folders). */
    public static void writeFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Reads a whole UTF-8 text file; "" when missing/unreadable. */
    public static String readFile(File file) {
        if (file == null || !file.exists()) {
            return "";
        }
        try {
            byte[] bytes = new byte[(int) Math.min(file.length(), 8 * 1024 * 1024)];
            int read = 0;
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                int n;
                while (read < bytes.length
                        && (n = in.read(bytes, read, bytes.length - read)) != -1) {
                    read += n;
                }
            }
            return new String(bytes, 0, read, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
