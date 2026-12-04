package com.example.gharpuztranslator;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Persists hardsub / on-screen-text cues (with boxes) to a small text
 * file so they can survive across screens: service → review editor →
 * burn step. One cue per line, tab-separated:
 * startMs \t endMs \t l \t t \t r \t b \t hasBox(0/1) \t text \t translated
 * Text fields escape backslash, tab and newline.
 */
public final class PatchCueStore {

    private PatchCueStore() {
    }

    public static void save(File file, List<HardsubCue> cues) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (HardsubCue cue : cues) {
            sb.append(cue.startMs).append('\t')
                    .append(cue.endMs).append('\t')
                    .append(cue.boxL).append('\t')
                    .append(cue.boxT).append('\t')
                    .append(cue.boxR).append('\t')
                    .append(cue.boxB).append('\t')
                    .append(cue.hasBox ? '1' : '0').append('\t')
                    .append(escape(cue.text)).append('\t')
                    .append(escape(cue.translatedText)).append('\n');
        }
        SrtWriter.writeFile(file, sb.toString());
    }

    public static List<HardsubCue> load(File file) {
        List<HardsubCue> out = new ArrayList<>();
        String content = SrtWriter.readFile(file);
        if (content.isEmpty()) {
            return out;
        }
        for (String line : content.split("\n", -1)) {
            if (line.trim().isEmpty()) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length < 9) {
                continue;
            }
            try {
                HardsubCue cue = new HardsubCue();
                cue.startMs = Long.parseLong(f[0].trim());
                cue.endMs = Long.parseLong(f[1].trim());
                cue.boxL = Integer.parseInt(f[2].trim());
                cue.boxT = Integer.parseInt(f[3].trim());
                cue.boxR = Integer.parseInt(f[4].trim());
                cue.boxB = Integer.parseInt(f[5].trim());
                cue.hasBox = "1".equals(f[6].trim());
                cue.text = unescape(f[7]);
                cue.translatedText = unescape(f[8]);
                out.add(cue);
            } catch (NumberFormatException ignored) {
                // Skip a damaged line; the rest still load.
            }
        }
        return out;
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\t", " ").replace("\n", "\\n");
    }

    private static String unescape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(i + 1);
                if (next == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                }
                if (next == '\\') {
                    sb.append('\\');
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
