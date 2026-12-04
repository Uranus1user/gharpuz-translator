package com.example.gharpuztranslator;

import java.util.ArrayList;
import java.util.List;

/**
 * One subtitle cue: optional index line, the verbatim timestamp line,
 * the original text lines and (after translation) the translated lines.
 */
public class SrtCue {

    /** Original cue number line, or null when the file has none. */
    public String index;

    /** Verbatim timestamp line, e.g. "00:00:01,000 --> 00:00:04,000". */
    public String timestampLine;

    /** Original text lines (tags still present). */
    public final List<String> textLines = new ArrayList<>();

    /** Translated text lines; empty until this cue has been translated. */
    public final List<String> translatedLines = new ArrayList<>();
}
