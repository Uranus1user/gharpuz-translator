package com.example.gharpuztranslator;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * ML Kit language identification for the "Auto" source language in
 * photo / text translation (v1.2). API verified against the real
 * language-id 17.0.6 / language-id-common 16.1.0 AARs:
 * LanguageIdentification.getClient() → LanguageIdentifier;
 * identifyLanguage(String) → Task<String> (BCP-47 tag, "und" when
 * unknown); close() releases the client.
 */
public final class LangDetect {

    private LangDetect() {
    }

    /**
     * Detects the language of {@code text}. Returns an ML Kit translate
     * code supported by {@link LanguageList}, or null when detection
     * fails or the language is not translatable. Runs on the caller's
     * thread (call from a background thread).
     */
    public static String detect(String text) {
        if (text == null) {
            return null;
        }
        String sample = text.trim();
        if (sample.length() < 2) {
            return null;
        }
        if (sample.length() > 1000) {
            sample = sample.substring(0, 1000);
        }
        LanguageIdentifier identifier = null;
        try {
            identifier = LanguageIdentification.getClient();
            String tag = Tasks.await(identifier.identifyLanguage(sample),
                    30, TimeUnit.SECONDS);
            return normalize(tag);
        } catch (Exception e) {
            return null;
        } finally {
            if (identifier != null) {
                try {
                    identifier.close();
                } catch (Exception ignored) {
                    // Best effort.
                }
            }
        }
    }

    /** Maps a BCP-47 tag to a supported translate code, or null. */
    static String normalize(String tag) {
        if (tag == null) {
            return null;
        }
        String code = tag.trim().toLowerCase(Locale.ROOT);
        if (code.isEmpty() || "und".equals(code)) {
            return null;
        }
        int dash = code.indexOf('-');
        if (dash > 0) {
            code = code.substring(0, dash);
        }
        // Legacy ISO codes language-id may still emit.
        if ("iw".equals(code)) {
            code = "he";
        } else if ("in".equals(code)) {
            code = "id";
        }
        return LanguageList.isSupported(code) ? code : null;
    }
}
