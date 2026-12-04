package com.example.gharpuztranslator;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits arbitrarily long text into translation pieces (v1.0) WITHOUT
 * losing its layout: every piece remembers the exact whitespace that
 * followed it (line breaks, blank lines, spaces), so
 * {@link #join(List, List)} rebuilds the text in the original order
 * and shape with the translated pieces.
 *
 * Rules: lines are never merged (a line break stays a line break);
 * a line longer than {@code maxChars} is cut at sentence ends
 * (. ! ? ؟ ; … and CJK 。！？), then at commas, then at spaces, and as
 * a last resort hard-cut. Pure Java, no Android types.
 */
public final class TextChunker {

    private TextChunker() {
    }

    public static final class Piece {
        /** Text to translate (no line breaks inside). */
        public final String text;
        /** Whitespace that followed this piece in the original. */
        public final String after;
        /** Leading whitespace before the piece (indentation). */
        public final String before;

        Piece(String before, String text, String after) {
            this.before = before;
            this.text = text;
            this.after = after;
        }

        /** True when there is nothing worth translating (no letters). */
        public boolean isTrivial() {
            for (int i = 0; i < text.length(); i++) {
                if (Character.isLetter(text.charAt(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    public static List<Piece> split(String input, int maxChars) {
        List<Piece> out = new ArrayList<>();
        if (input == null || input.isEmpty()) {
            return out;
        }
        int cap = Math.max(40, maxChars);
        String text = input.replace("\r\n", "\n").replace('\r', '\n');
        int n = text.length();
        int i = 0;
        // Leading whitespace of the whole text.
        StringBuilder lead = new StringBuilder();
        while (i < n && Character.isWhitespace(text.charAt(i))) {
            lead.append(text.charAt(i));
            i++;
        }
        String pendingBefore = lead.toString();
        while (i < n) {
            int lineEnd = text.indexOf('\n', i);
            if (lineEnd < 0) {
                lineEnd = n;
            }
            // Content of the line without trailing spaces.
            int contentEnd = lineEnd;
            while (contentEnd > i && (text.charAt(contentEnd - 1) == ' '
                    || text.charAt(contentEnd - 1) == '\t')) {
                contentEnd--;
            }
            String line = text.substring(i, contentEnd);
            // Whitespace after the line: trailing spaces + all following
            // newlines / blank lines / indentation of the next line.
            int j = contentEnd;
            while (j < n && Character.isWhitespace(text.charAt(j))) {
                j++;
            }
            String after = text.substring(contentEnd, j);
            List<String> parts = splitLong(line, cap);
            for (int k = 0; k < parts.size(); k++) {
                String part = parts.get(k);
                boolean last = k == parts.size() - 1;
                // Pieces of one long line are re-joined with a space.
                String sep = last ? after : " ";
                String trimmed = part.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                out.add(new Piece(pendingBefore, trimmed, sep));
                pendingBefore = "";
            }
            i = j;
        }
        return out;
    }

    private static List<String> splitLong(String line, int cap) {
        List<String> out = new ArrayList<>();
        String rest = line;
        while (rest.length() > cap) {
            int cut = findCut(rest, cap);
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
    }

    /** Best cut position ≤ cap: sentence end, then comma, then space. */
    private static int findCut(String s, int cap) {
        int min = cap / 3;
        String[] tiers = {".!?؟;…。！？", ",،:、", " "};
        for (String tier : tiers) {
            for (int p = cap; p > min; p--) {
                char c = s.charAt(p - 1);
                if (tier.indexOf(c) >= 0) {
                    // Keep closing quotes / brackets with the sentence.
                    int q = p;
                    while (q < s.length() && q < cap + 3 && "\"'»)]”’".indexOf(s.charAt(q)) >= 0) {
                        q++;
                    }
                    return q;
                }
            }
        }
        return cap;
    }

    /** Rebuilds the text: translated pieces + the original whitespace. */
    public static String join(List<Piece> pieces, List<String> translated) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            String t = i < translated.size() && translated.get(i) != null
                    ? translated.get(i) : p.text;
            sb.append(p.before).append(t).append(p.after);
        }
        return sb.toString();
    }

    public static long totalChars(List<Piece> pieces) {
        long n = 0;
        for (Piece p : pieces) {
            n += p.text.length();
        }
        return n;
    }
}
