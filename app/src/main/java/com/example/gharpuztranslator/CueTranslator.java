package com.example.gharpuztranslator;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import dev.ffmpegkit.llama.Llama;
import dev.ffmpegkit.llama.LlamaConfig;
import dev.ffmpegkit.llama.LlamaModel;
import dev.ffmpegkit.llama.LlamaResult;

/**
 * Shared cue translation for the v1.1 features (hardsub cover,
 * all-in-one, on-screen texts). Mirrors PipelineService's proven
 * sentence-aware ML Kit / GGUF logic, with cancel + progress callbacks
 * instead of service state. Runs on the caller's thread.
 */
public final class CueTranslator {

    private CueTranslator() {
    }

    public interface Progress {
        void onProgress(int done, int total);
    }

    public interface Cancel {
        boolean cancelled();
    }

    /** Result of a translation run. */
    public static final class Result {
        /** True when cancelled mid-run (partial results are kept). */
        public boolean cancelled;
        /** True when the engine failed before translating (e.g. model load). */
        public boolean failed;
    }

    /**
     * Translates hardsub cues in place (text → translatedText). The
     * translated sentence is re-split into the same number of lines as
     * the original so cover boxes keep their shape.
     */
    public static Result translateHardsubCues(Context context, List<HardsubCue> cues,
                                              int mode, String srcLang, String tgtLang,
                                              String ggufPath, String ggufModelId,
                                              boolean ggufFallback,
                                              Progress progress, Cancel cancel) {
        Result result = new Result();
        if (cues == null || cues.isEmpty()) {
            return result;
        }
        if (mode == PipelineService.TRANSLATE_GGUF
                || mode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return translateHardsubGguf(context, cues, srcLang, tgtLang,
                    ggufPath, ggufModelId, ggufFallback, progress, cancel);
        }
        return translateHardsubMlKit(cues, srcLang, tgtLang, progress, cancel);
    }

    /** Translates SRT cues in place (textLines → translatedLines). */
    public static Result translateSrtCues(Context context, List<SrtCue> cues,
                                          int mode, String srcLang, String tgtLang,
                                          String ggufPath, String ggufModelId,
                                          boolean ggufFallback,
                                          Progress progress, Cancel cancel) {
        Result result = new Result();
        if (cues == null || cues.isEmpty()) {
            return result;
        }
        if (mode == PipelineService.TRANSLATE_GGUF
                || mode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return translateSrtGguf(context, cues, srcLang, tgtLang,
                    ggufPath, ggufModelId, ggufFallback, progress, cancel);
        }
        return translateSrtMlKit(cues, srcLang, tgtLang, progress, cancel);
    }

    /** Result of a plain-strings translation run (photo / text screens). */
    public static final class StringsResult {
        /** Translations, same size/order as the input (original kept on failure). */
        public final List<String> texts = new ArrayList<>();
        public boolean cancelled;
        public boolean failed;
    }

    /**
     * Translates plain strings (photo blocks, text chunks). Each entry
     * is translated as a whole sentence; embedded line breaks are kept
     * as line structure for the GGUF prompt and re-split balanced for
     * ML Kit. Runs on the caller's thread.
     */
    public static StringsResult translateStrings(Context context, List<String> texts,
                                                 int mode, String srcLang, String tgtLang,
                                                 String ggufPath, String ggufModelId,
                                                 boolean ggufFallback,
                                                 Progress progress, Cancel cancel) {
        StringsResult result = new StringsResult();
        if (texts == null || texts.isEmpty()) {
            return result;
        }
        if (mode == PipelineService.TRANSLATE_GGUF
                || mode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return translateStringsGguf(context, texts, srcLang, tgtLang,
                    ggufPath, ggufModelId, ggufFallback, progress, cancel);
        }
        return translateStringsMlKit(texts, srcLang, tgtLang, progress, cancel);
    }

    private static StringsResult translateStringsMlKit(List<String> texts, String srcLang,
                                                       String tgtLang, Progress progress,
                                                       Cancel cancel) {
        StringsResult result = new StringsResult();
        Translator translator = newTranslator(srcLang, tgtLang);
        try {
            Tasks.await(translator.downloadModelIfNeeded(
                    new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
            int total = texts.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    fillRemaining(result, texts);
                    return result;
                }
                String text = texts.get(i) == null ? "" : texts.get(i);
                result.texts.add(translateOneMlKit(translator, text));
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } catch (Exception e) {
            result.failed = true;
            result.cancelled = cancel != null && cancel.cancelled();
            fillRemaining(result, texts);
            return result;
        } finally {
            translator.close();
        }
    }

    private static StringsResult translateStringsGguf(Context context, List<String> texts,
                                                      String srcLang, String tgtLang,
                                                      String ggufPath, String ggufModelId,
                                                      boolean ggufFallback,
                                                      Progress progress, Cancel cancel) {
        StringsResult result = new StringsResult();
        GgufEngine engine = GgufEngine.load(context, ggufPath, ggufModelId);
        if (engine == null) {
            result.failed = true;
            fillRemaining(result, texts);
            return result;
        }
        Translator fallback = null;
        try {
            int total = texts.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    fillRemaining(result, texts);
                    return result;
                }
                String text = texts.get(i) == null ? "" : texts.get(i);
                List<String> lines = new ArrayList<>();
                for (String line : text.split("\n", -1)) {
                    lines.add(SrtParser.stripTags(line));
                }
                String sentence = String.join(" ", lines).trim();
                if (!SrtParser.hasLetter(sentence)) {
                    result.texts.add(text);
                } else {
                    String prev = i > 0
                            ? String.join(" ", stripped(splitLines(texts.get(i - 1))))
                            : null;
                    String out = engine.translate(sentence, prev, srcLang, tgtLang, false);
                    if (isRefusal(out)) {
                        out = engine.translate(sentence, prev, srcLang, tgtLang, true);
                    }
                    if (isRefusal(out)) {
                        out = engine.translate(String.join("\n", lines), prev,
                                srcLang, tgtLang, false);
                    }
                    if (isRefusal(out) && ggufFallback) {
                        if (fallback == null) {
                            fallback = newTranslator(srcLang, tgtLang);
                        }
                        out = mlKitBlock(fallback, lines);
                    }
                    result.texts.add((out == null || out.trim().isEmpty())
                            ? text
                            : splitBalanced(out.trim(), Math.max(1, lines.size())));
                }
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } finally {
            if (fallback != null) {
                fallback.close();
            }
            engine.release();
        }
    }

    private static String translateOneMlKit(Translator translator, String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            lines.add(SrtParser.stripTags(line));
        }
        String sentence = String.join(" ", lines).trim();
        if (!SrtParser.hasLetter(sentence)) {
            return text;
        }
        String translated = mlKitSentence(translator, sentence, lines);
        return splitBalanced(translated, Math.max(1, lines.size()));
    }

    private static List<String> splitLines(String text) {
        List<String> out = new ArrayList<>();
        if (text != null) {
            for (String line : text.split("\n", -1)) {
                out.add(line);
            }
        }
        return out;
    }

    private static void fillRemaining(StringsResult result, List<String> texts) {
        while (result.texts.size() < texts.size()) {
            String t = texts.get(result.texts.size());
            result.texts.add(t == null ? "" : t);
        }
    }

    /**
     * Splits long text into translation chunks of at most
     * {@code maxChars}: whole paragraphs are kept together when they
     * fit; long paragraphs are split on sentence boundaries
     * (. ! ? ؟ 。 … and line breaks). Join results with "\n\n" to
     * restore paragraph spacing approximately.
     */
    public static List<String> chunkForTranslation(String text, int maxChars) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return chunks;
        }
        int cap = Math.max(100, maxChars);
        String[] paragraphs = text.split("\n\\s*\n");
        StringBuilder current = new StringBuilder();
        for (String paragraph : paragraphs) {
            String p = paragraph.trim();
            if (p.isEmpty()) {
                continue;
            }
            if (p.length() <= cap) {
                if (current.length() > 0 && current.length() + 2 + p.length() > cap) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                if (current.length() > 0) {
                    current.append("\n\n");
                }
                current.append(p);
            } else {
                if (current.length() > 0) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                for (String piece : splitSentences(p, cap)) {
                    chunks.add(piece);
                }
            }
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private static List<String> splitSentences(String paragraph, int cap) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int start = 0;
        int n = paragraph.length();
        for (int i = 0; i < n; i++) {
            char c = paragraph.charAt(i);
            boolean boundary = c == '.' || c == '!' || c == '?' || c == '؟'
                    || c == '。' || c == '\n';
            if (!boundary) {
                continue;
            }
            int end = i + 1;
            // Keep closing quotes/brackets with the sentence.
            while (end < n && "\"'»)]".indexOf(paragraph.charAt(end)) >= 0) {
                end++;
            }
            String sentence = paragraph.substring(start, end).trim();
            start = end;
            if (sentence.isEmpty()) {
                continue;
            }
            if (sentence.length() > cap) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                for (int j = 0; j < sentence.length(); j += cap) {
                    out.add(sentence.substring(j,
                            Math.min(sentence.length(), j + cap)));
                }
                continue;
            }
            if (current.length() > 0 && current.length() + 1 + sentence.length() > cap) {
                out.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(' ');
            }
            current.append(sentence);
        }
        String tail = paragraph.substring(start).trim();
        if (!tail.isEmpty()) {
            if (current.length() > 0 && current.length() + 1 + tail.length() > cap) {
                out.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(' ');
            }
            current.append(tail);
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    // ------------------------------------------------------------- ML Kit

    private static Result translateHardsubMlKit(List<HardsubCue> cues, String srcLang,
                                                String tgtLang, Progress progress,
                                                Cancel cancel) {
        Result result = new Result();
        Translator translator = newTranslator(srcLang, tgtLang);
        try {
            Tasks.await(translator.downloadModelIfNeeded(
                    new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    return result;
                }
                HardsubCue cue = cues.get(i);
                List<String> lines = stripped(cue.lines());
                String sentence = String.join(" ", lines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedText = String.join("\n", lines);
                } else {
                    String translated = mlKitSentence(translator, sentence, lines);
                    cue.translatedText = splitBalanced(translated, lines.size());
                }
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } catch (Exception e) {
            result.failed = true;
            result.cancelled = cancel != null && cancel.cancelled();
            return result;
        } finally {
            translator.close();
        }
    }

    private static Result translateSrtMlKit(List<SrtCue> cues, String srcLang,
                                            String tgtLang, Progress progress,
                                            Cancel cancel) {
        Result result = new Result();
        Translator translator = newTranslator(srcLang, tgtLang);
        try {
            Tasks.await(translator.downloadModelIfNeeded(
                    new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    return result;
                }
                SrtCue cue = cues.get(i);
                List<String> lines = stripped(cue.textLines);
                String sentence = String.join(" ", lines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedLines.addAll(lines);
                } else {
                    String translated = mlKitSentence(translator, sentence, lines);
                    cue.translatedLines.add(translated);
                }
                SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } catch (Exception e) {
            result.failed = true;
            result.cancelled = cancel != null && cancel.cancelled();
            return result;
        } finally {
            translator.close();
        }
    }

    private static Translator newTranslator(String srcLang, String tgtLang) {
        TranslatorOptions options = new TranslatorOptions.Builder()
                .setSourceLanguage(srcLang)
                .setTargetLanguage(tgtLang)
                .build();
        return Translation.getClient(options);
    }

    /** Whole-sentence ML Kit translation with per-line fallback. */
    private static String mlKitSentence(Translator translator, String sentence,
                                        List<String> lines) {
        try {
            String r = Tasks.await(translator.translate(sentence), 2, TimeUnit.MINUTES);
            if (r != null && !r.trim().isEmpty()) {
                return r.trim();
            }
        } catch (Exception ignored) {
            // Fall back to per-line below.
        }
        return mlKitBlock(translator, lines);
    }

    private static String mlKitBlock(Translator translator, List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (!SrtParser.hasLetter(line)) {
                out.add(line);
                continue;
            }
            String translated = line;
            try {
                String r = Tasks.await(translator.translate(line), 2, TimeUnit.MINUTES);
                if (r != null && !r.trim().isEmpty()) {
                    translated = r.trim();
                }
            } catch (Exception ignored) {
                // Keep original.
            }
            out.add(translated);
        }
        return String.join("\n", out);
    }

    // --------------------------------------------------------------- GGUF

    private static Result translateHardsubGguf(Context context, List<HardsubCue> cues,
                                               String srcLang, String tgtLang,
                                               String ggufPath, String ggufModelId,
                                               boolean ggufFallback,
                                               Progress progress, Cancel cancel) {
        Result result = new Result();
        GgufEngine engine = GgufEngine.load(context, ggufPath, ggufModelId);
        if (engine == null) {
            result.failed = true;
            return result;
        }
        Translator fallback = null;
        try {
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    return result;
                }
                HardsubCue cue = cues.get(i);
                List<String> lines = stripped(cue.lines());
                String sentence = String.join(" ", lines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedText = String.join("\n", lines);
                } else {
                    String prev = i > 0
                            ? String.join(" ", stripped(cues.get(i - 1).lines())) : null;
                    String out = engine.translate(sentence, prev, srcLang, tgtLang, false);
                    if (isRefusal(out)) {
                        out = engine.translate(sentence, prev, srcLang, tgtLang, true);
                    }
                    if (isRefusal(out)) {
                        out = engine.translate(String.join("\n", lines), prev,
                                srcLang, tgtLang, false);
                    }
                    if (isRefusal(out) && ggufFallback) {
                        if (fallback == null) {
                            fallback = newTranslator(srcLang, tgtLang);
                        }
                        out = mlKitBlock(fallback, lines);
                    }
                    cue.translatedText = (out == null || out.trim().isEmpty())
                            ? String.join("\n", lines)
                            : splitBalanced(out.trim(), lines.size());
                }
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } finally {
            if (fallback != null) {
                fallback.close();
            }
            engine.release();
        }
    }

    private static Result translateSrtGguf(Context context, List<SrtCue> cues,
                                           String srcLang, String tgtLang,
                                           String ggufPath, String ggufModelId,
                                           boolean ggufFallback,
                                           Progress progress, Cancel cancel) {
        Result result = new Result();
        GgufEngine engine = GgufEngine.load(context, ggufPath, ggufModelId);
        if (engine == null) {
            result.failed = true;
            return result;
        }
        Translator fallback = null;
        try {
            int total = cues.size();
            for (int i = 0; i < total; i++) {
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    return result;
                }
                SrtCue cue = cues.get(i);
                List<String> lines = stripped(cue.textLines);
                String sentence = String.join(" ", lines);
                if (!SrtParser.hasLetter(sentence)) {
                    cue.translatedLines.addAll(lines);
                } else {
                    String prev = null;
                    if (i > 0) {
                        prev = String.join(" ", stripped(cues.get(i - 1).textLines));
                    }
                    String out = engine.translate(sentence, prev, srcLang, tgtLang, false);
                    if (isRefusal(out)) {
                        out = engine.translate(sentence, prev, srcLang, tgtLang, true);
                    }
                    if (isRefusal(out)) {
                        out = engine.translate(String.join("\n", lines), prev,
                                srcLang, tgtLang, false);
                    }
                    if (isRefusal(out) && ggufFallback) {
                        if (fallback == null) {
                            fallback = newTranslator(srcLang, tgtLang);
                        }
                        out = mlKitBlock(fallback, lines);
                    }
                    if (out == null || out.trim().isEmpty()) {
                        cue.translatedLines.addAll(lines);
                    } else {
                        for (String l : out.split("\n")) {
                            String t = l.trim();
                            if (!t.isEmpty()) {
                                cue.translatedLines.add(t);
                            }
                        }
                        if (cue.translatedLines.isEmpty()) {
                            cue.translatedLines.addAll(lines);
                        }
                    }
                }
                SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
                if (progress != null) {
                    progress.onProgress(i + 1, total);
                }
            }
            return result;
        } finally {
            if (fallback != null) {
                fallback.close();
            }
            engine.release();
        }
    }

    /** Loaded GGUF model + prompt format (mirrors PipelineService). */
    private static final class GgufEngine {
        LlamaModel model;
        int promptFormat;
        int style;

        static GgufEngine load(Context context, String ggufPath, String ggufModelId) {
            if (ggufPath == null || ggufPath.isEmpty()) {
                return null;
            }
            GgufEngine engine = new GgufEngine();
            engine.style = AppPrefs.getGgufStyle(context);
            int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
            try {
                float temperature = GgufPromptBuilder.temperatureFor(
                        engine.style, new File(ggufPath).getName());
                LlamaConfig config = new LlamaConfig(
                        AppPrefs.GGUF_CONTEXT_SIZE, threads, 0, temperature, 0.9f, 40, -1);
                engine.model = SuspendAwait.await(cont ->
                        Llama.INSTANCE.loadModel(ggufPath, config, cont));
            } catch (Exception e) {
                return null;
            }
            if (ggufModelId != null
                    && !PipelineService.GGUF_MODEL_CUSTOM.equals(ggufModelId)) {
                GgufModelCatalog.Model catalogModel =
                        GgufModelCatalog.byFileName(ggufModelId);
                engine.promptFormat = catalogModel != null ? catalogModel.format
                        : GgufModelCatalog.formatForFile(new File(ggufPath).getName());
            } else {
                engine.promptFormat = GgufModelCatalog.formatForFile(
                        new File(ggufPath).getName());
            }
            return engine;
        }

        String translate(String block, String prevCue, String srcLang, String tgtLang,
                         boolean strongRetry) {
            String prompt = GgufPromptBuilder.buildPrompt(
                    promptFormat, srcLang, tgtLang, block, prevCue, strongRetry, style);
            try {
                LlamaResult result = SuspendAwait.await(cont ->
                        Llama.INSTANCE.complete(model, prompt, "",
                                AppPrefs.GGUF_MAX_TOKENS, cont));
                return GgufPromptBuilder.cleanOutput(
                        result.getText() == null ? "" : result.getText(), srcLang, tgtLang);
            } catch (Exception e) {
                return "";
            }
        }

        void release() {
            try {
                Llama.INSTANCE.releaseModel(model);
            } catch (Throwable ignored) {
                // Best effort.
            }
        }
    }

    // ------------------------------------------------------------ helpers

    private static List<String> stripped(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            out.add(SrtParser.stripTags(line));
        }
        return out;
    }

    /**
     * Re-splits a translated sentence into {@code lineCount} lines with
     * balanced word counts (keeps cover boxes shaped like the original).
     */
    static String splitBalanced(String text, int lineCount) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\n", " ").trim();
        if (lineCount <= 1 || flat.isEmpty()) {
            return flat;
        }
        String[] words = flat.split("\\s+");
        if (words.length <= lineCount) {
            return flat;
        }
        int perLine = (int) Math.ceil((double) words.length / lineCount);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                sb.append(i % perLine == 0 ? '\n' : ' ');
            }
            sb.append(words[i]);
        }
        return sb.toString();
    }

    private static boolean isRefusal(String cleaned) {
        if (cleaned == null || cleaned.trim().isEmpty()) {
            return true;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        String[] markers = {"i can't", "i cannot", "i'm sorry", "i am sorry",
                "as an ai", "i won't",
                "نمی‌توانم", "نمیتوانم", "متأسفم", "متاسفم", "نمی‌تونم"};
        for (String m : markers) {
            if (lower.contains(m)) {
                return true;
            }
        }
        return false;
    }
}
