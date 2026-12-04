package com.example.gharpuztranslator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Minimal, tolerant SRT parser/serializer.
 *
 * Handles: CRLF/CR/LF line endings, missing cue index numbers, extra blank
 * lines, multi-line cues, HTML tags (&lt;i&gt;, &lt;b&gt;, &lt;font ...&gt;) and ASS-style
 * override tags ({...}). Timestamps and present index numbers are preserved
 * verbatim.
 */
public class SrtParser {

    private static final Pattern TIMESTAMP = Pattern.compile(
            "^\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{1,3}\\s*-->\\s*\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{1,3}.*$");
    private static final Pattern INDEX = Pattern.compile("^\\d+$");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ASS_TAG = Pattern.compile("\\{[^}]*\\}");

    /** Parses SRT text into cues. Cues without any text line are dropped. */
    public static List<SrtCue> parse(String content) {
        List<SrtCue> cues = new ArrayList<>();
        if (content == null) {
            return cues;
        }
        String normalized = content.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);
        SrtCue current = null;
        String pendingIndex = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (TIMESTAMP.matcher(line).matches()) {
                if (current != null) {
                    cues.add(current);
                }
                current = new SrtCue();
                current.timestampLine = line;
                current.index = pendingIndex;
                pendingIndex = null;
            } else if (line.isEmpty()) {
                if (current != null) {
                    cues.add(current);
                    current = null;
                }
                pendingIndex = null;
            } else if (current == null) {
                if (INDEX.matcher(line).matches()) {
                    pendingIndex = line;
                }
                // Other stray text before a cue is ignored.
            } else {
                current.textLines.add(line);
            }
        }
        if (current != null) {
            cues.add(current);
        }
        List<SrtCue> result = new ArrayList<>();
        for (SrtCue cue : cues) {
            if (!cue.textLines.isEmpty()) {
                result.add(cue);
            }
        }
        return result;
    }

    /** Removes HTML tags and ASS override tags, then trims. */
    public static String stripTags(String s) {
        if (s == null) {
            return "";
        }
        String out = ASS_TAG.matcher(s).replaceAll("");
        out = TAG.matcher(out).replaceAll("");
        return out.trim();
    }

    /** True when the text contains at least one letter (worth translating). */
    public static boolean hasLetter(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * If the whole original cue text was wrapped in &lt;i&gt;...&lt;/i&gt; or
     * &lt;b&gt;...&lt;/b&gt;, re-applies that wrapper to the translated lines
     * (first line gets the opening tag, last line the closing tag).
     */
    public static void applyStyleWrap(List<String> originalLines, List<String> translatedLines) {
        if (originalLines.isEmpty() || translatedLines.isEmpty()) {
            return;
        }
        String joined = String.join("\n", originalLines).trim();
        String lower = joined.toLowerCase(Locale.ROOT);
        String open = null;
        String close = null;
        if (lower.startsWith("<i>") && lower.endsWith("</i>")) {
            open = "<i>";
            close = "</i>";
        } else if (lower.startsWith("<b>") && lower.endsWith("</b>")) {
            open = "<b>";
            close = "</b>";
        }
        if (open != null) {
            translatedLines.set(0, open + translatedLines.get(0));
            int last = translatedLines.size() - 1;
            translatedLines.set(last, translatedLines.get(last) + close);
        }
    }

    /**
     * Serializes cues back to SRT text (CRLF line endings). Uses the
     * translated lines when present, otherwise the original lines.
     * Original index numbers are kept; missing ones are generated.
     */
    public static String serialize(List<SrtCue> cues) {
        StringBuilder sb = new StringBuilder();
        int counter = 1;
        for (SrtCue cue : cues) {
            String idx = (cue.index != null && !cue.index.isEmpty())
                    ? cue.index : String.valueOf(counter);
            sb.append(idx).append("\r\n");
            sb.append(cue.timestampLine).append("\r\n");
            List<String> lines = cue.translatedLines.isEmpty()
                    ? cue.textLines : cue.translatedLines;
            for (String l : lines) {
                sb.append(l).append("\r\n");
            }
            sb.append("\r\n");
            counter++;
        }
        return sb.toString();
    }
}
