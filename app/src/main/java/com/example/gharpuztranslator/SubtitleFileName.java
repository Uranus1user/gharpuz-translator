package com.example.gharpuztranslator;

import java.util.Locale;

/**
 * Shared subtitle file-name rule (main Save flow + pipeline output):
 * strip path separators, wildcards and control characters; fall back
 * to the suggested name when nothing is left; append ".srt" when the
 * name does not already end with it (case-insensitive).
 */
public class SubtitleFileName {

    public static String sanitize(String raw, String fallback) {
        String clean = raw == null ? "" : raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (clean.isEmpty()) {
            clean = fallback == null ? "" : fallback.trim();
        }
        if (clean.isEmpty()) {
            clean = "subtitle";
        }
        if (!clean.toLowerCase(Locale.US).endsWith(".srt")) {
            clean = clean + ".srt";
        }
        return clean;
    }
}
