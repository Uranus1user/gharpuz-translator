package com.example.gharpuztranslator;

import java.util.ArrayList;
import java.util.List;

/**
 * One hardsub / on-screen-text cue (v1.1): timing in milliseconds, the
 * OCR'd text, its translation, and the bounding box of the original
 * burned-in text in display-video coordinates (used to place the cover
 * patch exactly over the original).
 */
public class HardsubCue {

    public long startMs;
    public long endMs;
    /** OCR text, lines joined with "\n". */
    public String text = "";
    /** Translated text, lines joined with "\n" ("" until translated). */
    public String translatedText = "";
    /** Bounding box in display-video pixels (valid when hasBox). */
    public int boxL;
    public int boxT;
    public int boxR;
    public int boxB;
    public boolean hasBox;

    public HardsubCue() {
    }

    public HardsubCue(long startMs, long endMs, String text) {
        this.startMs = startMs;
        this.endMs = endMs;
        this.text = text == null ? "" : text;
    }

    /** Lines of the original text (never empty list). */
    public List<String> lines() {
        return splitLines(text);
    }

    /** Lines of the translated text (empty until translated). */
    public List<String> translatedLines() {
        if (translatedText == null || translatedText.trim().isEmpty()) {
            return new ArrayList<>();
        }
        return splitLines(translatedText);
    }

    /** Text to show/burn: translation when present, else the original. */
    public String displayText() {
        if (translatedText != null && !translatedText.trim().isEmpty()) {
            return translatedText;
        }
        return text == null ? "" : text;
    }

    public int boxWidth() {
        return Math.max(0, boxR - boxL);
    }

    public int boxHeight() {
        return Math.max(0, boxB - boxT);
    }

    public int boxCenterX() {
        return (boxL + boxR) / 2;
    }

    public int boxCenterY() {
        return (boxT + boxB) / 2;
    }

    /** Grows this cue's box to also cover {@code other} (union). */
    public void unionBox(HardsubCue other) {
        if (other == null || !other.hasBox) {
            return;
        }
        if (!hasBox) {
            boxL = other.boxL;
            boxT = other.boxT;
            boxR = other.boxR;
            boxB = other.boxB;
            hasBox = true;
            return;
        }
        boxL = Math.min(boxL, other.boxL);
        boxT = Math.min(boxT, other.boxT);
        boxR = Math.max(boxR, other.boxR);
        boxB = Math.max(boxB, other.boxB);
    }

    static List<String> splitLines(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) {
            out.add("");
            return out;
        }
        for (String line : s.split("\n", -1)) {
            out.add(line);
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }
}
