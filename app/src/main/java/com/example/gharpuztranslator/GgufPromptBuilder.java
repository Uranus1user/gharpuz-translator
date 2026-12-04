package com.example.gharpuztranslator;

import java.util.Locale;

/**
 * Per-model prompt builders for GGUF translation, plus shared output cleaning.
 *
 * The llama-android complete() call receives the prompt as a raw string
 * with an empty system prompt — the same approach as the phone-proven
 * strategy B (v2): each model's documented format is built by hand
 * here instead of relying on the GGUF chat template at runtime.
 *
 * Two layers, kept separate:
 * - STYLE (the CONTENT: what to ask and how) — AppPrefs.GGUF_STYLE_*.
 *   The style is chosen by the user in Settings and applies to every
 *   model. The default (STANDARD) is strategy B exactly as proven on
 *   the phone in GGUF Test v2.
 * - FORMAT (the WRAPPING: chat markers per model) — GgufModelCatalog
 *   FORMAT_*. The format is chosen by the model file.
 *
 * Styles:
 * - STANDARD (default): strategy B. Empty system prompt, user turn =
 *   "Translate the following {src} text to {tgt}. Output only the
 *   translation.\n\n{text}", temp 0.7.
 * - SIMPLE: strategy D from the GGUF test ("Translate this {src}
 *   sentence to {tgt}:\n{Src}: {text}\n{Tgt}:"), temp 0.7. The test
 *   showed B and D were both best; D's first line is usually right
 *   but it can ramble afterwards.
 * - STRICT: standard + "Output ONLY the translation, nothing else.
 *   No explanation, no extra lines.", temp 0.0 (deterministic).
 * - FEWSHOT: standard + one short example pair before the real text
 *   (only for pairs in the built-in table; otherwise behaves like
 *   standard), temp 0.7.
 * - CONTEXT (test only): standard + the previous cue as labelled
 *   context. v7 added this context to the DEFAULT path and it broke
 *   on the user's model: the model translated the context label and
 *   the previous line itself and that text was burned into the video
 *   ("خط قبلی (تنها برای زمینه اطلاع — نیازی به ترجمه نیست): دردناک",
 *   seen 2026-11-25). The default path therefore contains NO context
 *   any more; context is only sent when the user explicitly picks
 *   this style.
 *
 * Formats (all verified against the model card / README / GGUF metadata):
 * - GEMMA4 (strategy B, also the default for user-picked .gguf files):
 *   manual Gemma 4 format "&lt;bos&gt;&lt;|turn&gt;user\n...&lt;turn|&gt;\n&lt;|turn&gt;model\n".
 * - HUNYUAN (Hy-MT2): Hunyuan chat format from the GGUF metadata and
 *   the README's instruction ("Translate the following text into
 *   {target}. Note that you should only output the translated result
 *   without any additional explanation:"). No system prompt (the
 *   README says the model has no default system prompt).
 * - GEMMA3_TRANSLATE (TranslateGemma): the official chat template
 *   rendered by hand — "&lt;bos&gt;&lt;start_of_turn&gt;user\nYou are a
 *   professional {src} ({code}) to {tgt} ({code}) translator. ... Please
 *   translate the following {src} text into {tgt}:\n\n\n{text}
 *   &lt;end_of_turn&gt;\n&lt;start_of_turn&gt;model\n".
 * - PLAIN_MT (MiLMMT-46): the README's plain-text prompt
 *   ("Translate this from {src} to {tgt}:\n{src}: {text}\n{tgt}:")
 *   with no chat markers; the README uses greedy decoding.
 * - INDEX (Index-Translate 2B/9B): Qwen3.5 chat template from the
 *   official GGUF README — "&lt;|im_start|&gt;user\n{Chinese
 *   instruction}\n\n{text}&lt;|im_end|&gt;\n&lt;|im_start|&gt;assistant\n",
 *   thinking disabled, greedy decoding (temperature 0). The target
 *   language name is written in Chinese (波斯语 = Persian, 英语 =
 *   English), matching the README's Chinese instruction.
 *
 * The "strong retry" variant (after a refusal) keeps each format's
 * structure and adds an exactness clause inside its instruction.
 */
public class GgufPromptBuilder {

    // Hunyuan special tokens. Written with escapes (U+FF5C FULLWIDTH
    // VERTICAL LINE, U+2581 LOWER ONE EIGHTH BLOCK) so the source file
    // encoding can never corrupt them:
    //   <｜hy_begin▁of▁sentence｜>  <｜hy_User｜>  <｜hy_Assistant｜>
    private static final String HY_BOS = "<\uFF5Chy_begin\u2581of\u2581sentence\uFF5C>";
    private static final String HY_USER = "<\uFF5Chy_User\uFF5C>";
    private static final String HY_ASST = "<\uFF5Chy_Assistant\uFF5C>";
    private static final String HY_MARK = "<\uFF5Chy_";

    /**
     * @param format     one of GgufModelCatalog.FORMAT_*.
     * @param srcLang    source language code, e.g. "en".
     * @param tgtLang    target language code, e.g. "fa".
     * @param block      the cue text to translate (one whole sentence).
     * @param prevCue    previous cue's source text; used ONLY by the
     *                   CONTEXT style, ignored by every other style.
     * @param strongRetry true after a refusal: exactness clause is added.
     * @param style      one of AppPrefs.GGUF_STYLE_*.
     */
    public static String buildPrompt(int format, String srcLang, String tgtLang,
                                     String block, String prevCue, boolean strongRetry,
                                     int style) {
        switch (format) {
            case GgufModelCatalog.FORMAT_HUNYUAN:
                return hunyuanPrompt(srcLang, tgtLang, block, prevCue, strongRetry, style);
            case GgufModelCatalog.FORMAT_GEMMA3_TRANSLATE:
                return gemma3TranslatePrompt(srcLang, tgtLang, block, prevCue, strongRetry, style);
            case GgufModelCatalog.FORMAT_PLAIN_MT:
                return plainMtPrompt(srcLang, tgtLang, block, prevCue, strongRetry, style);
            case GgufModelCatalog.FORMAT_INDEX:
                return indexPrompt(srcLang, tgtLang, block, prevCue, strongRetry, style);
            default:
                return gemma4Prompt(srcLang, tgtLang, block, prevCue, strongRetry, style);
        }
    }

    /**
     * Old 6-arg form: the standard style (the default path never
     * contains previous-line context any more — see the class doc).
     */
    public static String buildPrompt(int format, String srcLang, String tgtLang,
                                     String block, String prevCue, boolean strongRetry) {
        return buildPrompt(format, srcLang, tgtLang, block, prevCue, strongRetry,
                AppPrefs.GGUF_STYLE_STANDARD);
    }

    /**
     * Load-time temperature for a style + model file. STRICT is greedy
     * (0.0); every other style keeps the model's own temperature
     * (MiLMMT-46 and Index are greedy 0.0, Hy-MT2 / TranslateGemma /
     * user files use the proven 0.7).
     */
    public static float temperatureFor(int style, String fileName) {
        if (style == AppPrefs.GGUF_STYLE_STRICT) {
            return 0.0f;
        }
        return GgufModelCatalog.temperatureForFile(fileName);
    }

    /** Display name string resource for a style (current-style displays). */
    public static int styleNameRes(int style) {
        switch (style) {
            case AppPrefs.GGUF_STYLE_SIMPLE:
                return R.string.gguf_style_simple;
            case AppPrefs.GGUF_STYLE_STRICT:
                return R.string.gguf_style_strict;
            case AppPrefs.GGUF_STYLE_FEWSHOT:
                return R.string.gguf_style_fewshot;
            case AppPrefs.GGUF_STYLE_CONTEXT:
                return R.string.gguf_style_context;
            default:
                return R.string.gguf_style_standard;
        }
    }

    /** Context line, or "" when there is no previous cue. */
    private static String contextLine(String prevCue) {
        if (prevCue == null || prevCue.trim().isEmpty()) {
            return "";
        }
        return "Previous line (for context only — do not translate it): "
                + prevCue.trim() + "\n\n";
    }

    /**
     * One short example pair for the few-shot style, or null when the
     * pair is not in the table — the style then behaves like standard
     * (no example is invented). "Good morning." is used for every
     * pair so the example stays short and unambiguous.
     */
    private static String[] exampleFor(String srcLang, String tgtLang) {
        if ("en".equals(srcLang)) {
            switch (tgtLang) {
                case "fa":
                    return new String[]{"Good morning.", "صبح بخیر."};
                case "de":
                    return new String[]{"Good morning.", "Guten Morgen."};
                case "fr":
                    return new String[]{"Good morning.", "Bonjour."};
                case "es":
                    return new String[]{"Good morning.", "Buenos días."};
                case "ar":
                    return new String[]{"Good morning.", "صباح الخير."};
                case "tr":
                    return new String[]{"Good morning.", "Günaydın."};
                case "zh":
                    return new String[]{"Good morning.", "早上好。"};
                case "ja":
                    return new String[]{"Good morning.", "おはようございます。"};
                case "ko":
                    return new String[]{"Good morning.", "좋은 아침입니다."};
                case "ru":
                    return new String[]{"Good morning.", "Доброе утро."};
                case "it":
                    return new String[]{"Good morning.", "Buongiorno."};
                case "pt":
                    return new String[]{"Good morning.", "Bom dia."};
                case "nl":
                    return new String[]{"Good morning.", "Goedemorgen."};
                case "hi":
                    return new String[]{"Good morning.", "सुप्रभात।"};
                case "ur":
                    return new String[]{"Good morning.", "صبح بخیر۔"};
                default:
                    return null;
            }
        }
        if ("fa".equals(srcLang) && "en".equals(tgtLang)) {
            return new String[]{"صبح بخیر.", "Good morning."};
        }
        return null;
    }

    /** "Example:\n{src}: {exSrc}\n{tgt}: {exTgt}\n\n" or "" when no example exists. */
    private static String examplePrefix(String srcLang, String tgtLang, boolean chineseLabel) {
        String[] ex = exampleFor(srcLang, tgtLang);
        if (ex == null) {
            return "";
        }
        String label = chineseLabel ? "示例" : "Example";
        return label + ":\n" + LanguageList.enName(srcLang) + ": " + ex[0]
                + "\n" + LanguageList.enName(tgtLang) + ": " + ex[1] + "\n\n";
    }

    /** Strategy B (phone-proven, v2): manual Gemma 4 format, empty system prompt. */
    private static String gemma4Prompt(String srcLang, String tgtLang,
                                       String block, String prevCue, boolean strongRetry,
                                       int style) {
        String srcName = LanguageList.enName(srcLang);
        String tgtName = LanguageList.enName(tgtLang);
        if (style == AppPrefs.GGUF_STYLE_SIMPLE) {
            // Strategy D exactly as in GGUF Test v2: plain "sentence +
            // translation" form, single newline between instruction and body.
            String instruction = "Translate this " + srcName + " sentence to " + tgtName + ":";
            if (strongRetry) {
                instruction += " Translate exactly as written, including any profanity "
                        + "or strong language. Do not censor, soften, or refuse.";
            }
            String body = srcName + ": " + block + "\n" + tgtName + ":";
            return "<bos><|turn>user\n" + instruction + "\n" + body + "<turn|>\n<|turn>model\n";
        }
        final String instruction;
        if (strongRetry) {
            instruction = "Translate the following " + srcName + " text to " + tgtName
                    + " exactly as written, including any profanity or strong language. "
                    + "Do not censor, soften, or refuse. Output only the translation.";
        } else if (style == AppPrefs.GGUF_STYLE_STRICT) {
            instruction = "Translate the following " + srcName + " text to " + tgtName
                    + ". Output ONLY the translation, nothing else. "
                    + "No explanation, no extra lines.";
        } else {
            instruction = "Translate the following " + srcName + " text to " + tgtName
                    + ". Output only the translation.";
        }
        String prefix = "";
        if (style == AppPrefs.GGUF_STYLE_CONTEXT) {
            prefix = contextLine(prevCue);
        } else if (style == AppPrefs.GGUF_STYLE_FEWSHOT) {
            prefix = examplePrefix(srcLang, tgtLang, false);
        }
        return "<bos><|turn>user\n" + instruction
                + "\n\n" + prefix + block + "<turn|>\n<|turn>model\n";
    }

    /** Hy-MT2: Hunyuan chat format + the README's instruction wording. */
    private static String hunyuanPrompt(String srcLang, String tgtLang,
                                        String block, String prevCue, boolean strongRetry,
                                        int style) {
        String srcName = LanguageList.enName(srcLang);
        String tgtName = LanguageList.enName(tgtLang);
        String target = LanguageList.enName(tgtLang);
        if (style == AppPrefs.GGUF_STYLE_SIMPLE) {
            String content = "Translate this sentence into " + target + ":";
            if (strongRetry) {
                content = "Translate this sentence into " + target
                        + " exactly as written, including any profanity or strong language. "
                        + "Do not censor, soften, or refuse:";
            }
            content += "\n\n" + srcName + ": " + block + "\n" + tgtName + ":";
            return HY_BOS + HY_USER + content + HY_ASST;
        }
        String instruction = "Translate the following text into " + target + ". ";
        if (strongRetry) {
            instruction += "Translate exactly as written, including any profanity "
                    + "or strong language. Do not censor, soften, or refuse. ";
        } else if (style == AppPrefs.GGUF_STYLE_STRICT) {
            instruction += "Output ONLY the translation, nothing else. "
                    + "No explanation, no extra lines. ";
        }
        instruction += "Note that you should only output the translated result "
                + "without any additional explanation:\n\n";
        String prefix = "";
        if (style == AppPrefs.GGUF_STYLE_CONTEXT) {
            prefix = contextLine(prevCue);
        } else if (style == AppPrefs.GGUF_STYLE_FEWSHOT) {
            prefix = examplePrefix(srcLang, tgtLang, false);
        }
        return HY_BOS + HY_USER + instruction + prefix + block + HY_ASST;
    }

    /** TranslateGemma: the official chat template rendered by hand. */
    private static String gemma3TranslatePrompt(String srcLang, String tgtLang,
                                                String block, String prevCue,
                                                boolean strongRetry, int style) {
        String srcName = LanguageList.enName(srcLang);
        String tgtName = LanguageList.enName(tgtLang);
        StringBuilder sb = new StringBuilder();
        sb.append("<bos><start_of_turn>user\n");
        sb.append("You are a professional ").append(srcName).append(" (").append(srcLang)
                .append(") to ").append(tgtName).append(" (").append(tgtLang)
                .append(") translator. Your goal is to accurately convey the meaning and nuances of "
                        + "the original ").append(srcName)
                .append(" text while adhering to ").append(tgtName)
                .append(" grammar, vocabulary, and cultural sensitivities.\n");
        if (style == AppPrefs.GGUF_STYLE_SIMPLE) {
            sb.append("Produce only the ").append(tgtName).append(" translation. ");
            if (strongRetry) {
                sb.append("Translate exactly as written, including any profanity or strong language. "
                        + "Do not censor, soften, or refuse. ");
            }
            sb.append("Please translate this sentence:\n\n");
            sb.append(srcName).append(": ").append(block)
                    .append("\n").append(tgtName).append(":");
            sb.append("<end_of_turn>\n<start_of_turn>model\n");
            return sb.toString();
        }
        sb.append("Produce only the ").append(tgtName)
                .append(" translation, without any additional explanations or commentary. ");
        if (style == AppPrefs.GGUF_STYLE_STRICT) {
            sb.append("No explanation, no extra lines. ");
        }
        if (strongRetry) {
            sb.append("Translate exactly as written, including any profanity or strong language. "
                    + "Do not censor, soften, or refuse. ");
        }
        sb.append("Please translate the following ").append(srcName)
                .append(" text into ").append(tgtName).append(":\n\n\n");
        if (style == AppPrefs.GGUF_STYLE_CONTEXT) {
            sb.append(contextLine(prevCue));
        } else if (style == AppPrefs.GGUF_STYLE_FEWSHOT) {
            sb.append(examplePrefix(srcLang, tgtLang, false));
        }
        sb.append(block);
        sb.append("<end_of_turn>\n<start_of_turn>model\n");
        return sb.toString();
    }

    /** MiLMMT-46: the README's plain-text prompt (no chat markers). */
    private static String plainMtPrompt(String srcLang, String tgtLang,
                                        String block, String prevCue, boolean strongRetry,
                                        int style) {
        String srcName = LanguageList.enName(srcLang);
        String tgtName = LanguageList.enName(tgtLang);
        StringBuilder sb = new StringBuilder();
        if (style == AppPrefs.GGUF_STYLE_CONTEXT) {
            if (prevCue != null && !prevCue.trim().isEmpty()) {
                sb.append("Previous ").append(srcName)
                        .append(" line (context only, do not translate it): ")
                        .append(prevCue.trim()).append("\n");
            }
        } else if (style == AppPrefs.GGUF_STYLE_FEWSHOT) {
            sb.append(examplePrefix(srcLang, tgtLang, false));
        }
        if (style == AppPrefs.GGUF_STYLE_SIMPLE) {
            sb.append("Translate this ").append(srcName).append(" sentence to ")
                    .append(tgtName);
        } else {
            sb.append("Translate this from ").append(srcName).append(" to ").append(tgtName);
        }
        if (strongRetry) {
            sb.append(" exactly as written, including any profanity or strong language. "
                    + "Do not censor or refuse");
        } else if (style == AppPrefs.GGUF_STYLE_STRICT) {
            sb.append(". Output only the translation, nothing else");
        }
        sb.append(":\n").append(srcName).append(": ").append(block)
                .append("\n").append(tgtName).append(":");
        return sb.toString();
    }

    /** Index-Translate: Qwen3.5 chat template + README's Chinese instruction. */
    private static String indexPrompt(String srcLang, String tgtLang,
                                      String block, String prevCue, boolean strongRetry,
                                      int style) {
        // Target language name in Chinese, as in the README's instruction.
        String target = LanguageList.zhName(tgtLang);
        String instruction;
        if (style == AppPrefs.GGUF_STYLE_SIMPLE) {
            instruction = "请将这句话翻译为" + target + "，直接输出翻译结果。";
        } else {
            instruction = "请将以下文本翻译为" + target
                    + "，直接输出翻译结果，不要进行任何解释。";
        }
        if (strongRetry) {
            instruction += "请严格按原文翻译，包括任何粗俗语言，不要审查或拒绝。";
        } else if (style == AppPrefs.GGUF_STYLE_STRICT) {
            instruction += "只输出翻译结果，不要任何解释或额外内容。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<|im_start|>user\n").append(instruction).append("\n\n");
        if (style == AppPrefs.GGUF_STYLE_CONTEXT) {
            if (prevCue != null && !prevCue.trim().isEmpty()) {
                sb.append("上一句（仅作参考，不要翻译）: ").append(prevCue.trim()).append("\n\n");
            }
        } else if (style == AppPrefs.GGUF_STYLE_FEWSHOT) {
            sb.append(examplePrefix(srcLang, tgtLang, true));
        }
        sb.append(block)
                .append("<|im_end|>\n<|im_start|>assistant\n");
        return sb.toString();
    }

    /**
     * Trims model output: cuts at any chat/EOS marker (all formats),
     * cuts a continued turn ("English:" / "Persian:" on a new line,
     * e.g. MiLMMT starting another turn), strips a leading label.
     * The en/fa default keeps the old call sites working.
     */
    public static String cleanOutput(String raw) {
        return cleanOutput(raw, "en", "fa");
    }

    /** Same as {@link #cleanOutput(String)} with the pair's own language names. */
    public static String cleanOutput(String raw, String srcLang, String tgtLang) {
        if (raw == null) {
            return "";
        }
        String out = raw;
        int cut = out.length();
        String srcEn = LanguageList.enName(srcLang);
        String tgtEn = LanguageList.enName(tgtLang);
        String srcFa = LanguageList.faName(srcLang);
        String tgtFa = LanguageList.faName(tgtLang);
        String[] markers = {"<turn|>", "<|turn>", "<bos>", "<end_of_turn>",
                "<start_of_turn>", "<eos>", HY_MARK,
                "<|im_start|>", "<|im_end|>",
                "\nEnglish:", "\nPersian:", "\nانگلیسی:", "\nفارسی:",
                "\n" + srcEn + ":", "\n" + tgtEn + ":",
                "\n" + srcFa + ":", "\n" + tgtFa + ":"};
        for (String m : markers) {
            int i = out.indexOf(m);
            if (i >= 0) {
                cut = Math.min(cut, i);
            }
        }
        out = out.substring(0, cut).trim();
        String lower = out.toLowerCase(Locale.ROOT);
        String[] prefixes = {"persian:", "english:", "translation:",
                "ترجمه:", "فارسی:", "انگلیسی:",
                srcEn.toLowerCase(Locale.ROOT) + ":",
                tgtEn.toLowerCase(Locale.ROOT) + ":",
                srcFa + ":", tgtFa + ":"};
        for (String p : prefixes) {
            if (lower.startsWith(p)) {
                out = out.substring(p.length()).trim();
                break;
            }
        }
        return out;
    }
}
