package com.example.gharpuztranslator;

/**
 * Catalog of downloadable GGUF translation models.
 *
 * Every URL and byte size below was verified against Hugging Face
 * (repo API + file list + HEAD on the resolve URL) on 2026-11-24.
 *
 * 1. Hy-MT2 1.8B (Tencent, dedicated MT model, Apache-2.0):
 *    repo tencent/Hy-MT2-1.8B-GGUF, file Hy-MT2-1.8B-Q4_K_M.gguf,
 *    1,133,080,448 bytes. Persian (fa) is in its 33-language list.
 *    Prompt format + temperature 0.7 from its README (chat template
 *    in the GGUF metadata); note the README says this GGUF depends
 *    on the STQ kernel (llama.cpp PR #22836), which the older
 *    llama.cpp inside llama-android 0.1.1 may not have — the phone
 *    test decides whether it actually runs.
 * 2. TranslateGemma 4B (Google, dedicated MT model, Gemma licence):
 *    GGUF mradermacher/translategemma-4b-it-GGUF (quant of the gated
 *    google/translategemma-4b-it), file translategemma-4b-it.Q4_K_M.gguf,
 *    2,489,909,760 bytes. Prompt format is the official chat template
 *    (from the GGUF metadata): Gemma 3 &lt;start_of_turn&gt; markers
 *    with the "professional translator" instruction; Persian (fa) is
 *    in the template's language map. No temperature recommendation
 *    on the card, so the proven 0.7 default is kept.
 * 3. MiLMMT-46 4B (Xiaomi, Gemma licence):
 *    GGUF mradermacher/MiLMMT-46-4B-v0.1-GGUF (quant of
 *    xiaomi-research/MiLMMT-46-4B-v0.1), file
 *    MiLMMT-46-4B-v0.1.Q4_K_M.gguf, 2,867,472,640 bytes. Persian is
 *    one of its 46 languages. Prompt format is the plain-text format
 *    from its README (no chat markers, no BOS added by the caller),
 *    and the README uses greedy decoding (temperature 0, top_k 1).
 *
 * NOT included: Qwen3-MT-4B — Qwen/Qwen3-MT-4B is gated (HTTP 401),
 * no reputable GGUF (bartowski / unsloth) exists, and its prompt
 * format could not be verified (re-checked Nov 2026: author searches
 * return zero hits). NLLB-200 is also NOT included: it needs a
 * separate ONNX engine, it is not a GGUF model. OPUS-MT en-fa ONNX
 * does not exist either (no en-fa pair on HF/Xenova at all).
 *
 * v5 additions (verified 2026-11-24, HF API + README + tech report):
 * 4. Index-Translate 2B (IndexTeam, Apache-2.0, Oct 2026):
 *    repo IndexTeam/Index-Translate-2B-GGUF, file
 *    Index-Translate-2B.Q4_K_M.gguf, 1,312,164,352 bytes. Persian
 *    (fas_Arab / pes_Arab) is in its 150-language inventory. Prompt:
 *    Qwen3.5 chat template (&lt;|im_start|&gt;user ... &lt;|im_end|&gt;,
 *    generation &lt;|im_start|&gt;assistant), greedy (temp 0),
 *    thinking disabled; user text is the README's Chinese instruction
 *    ("请将以下文本翻译为{target}，直接输出翻译结果，不要进行任何解释。").
 *    In its own report it beats Hy-MT2-1.8B on FLORES COMET-22
 *    (0.8655 vs 0.8522) — the newest, lightest specialist.
 * 5. Index-Translate 9B (IndexTeam, Apache-2.0):
 *    repo IndexTeam/Index-Translate-9B-GGUF, file
 *    Index-Translate-9B.Q4_K_M.gguf, 5,780,090,304 bytes. Same
 *    template and prompt as the 2B. Flagship-only: 5.78 GB download
 *    and ~6 GB RAM; offered as an optional "best quality" download.
 *
 * Quality of every model here is unproven on this phone until
 * tested — the catalog strings say so.
 */
public class GgufModelCatalog {

    /** Phone-proven strategy B (manual Gemma 4 format); also the default for user-picked files. */
    public static final int FORMAT_GEMMA4 = 0;
    /** Hy-MT2 Hunyuan chat format. */
    public static final int FORMAT_HUNYUAN = 1;
    /** TranslateGemma official template (Gemma 3 markers). */
    public static final int FORMAT_GEMMA3_TRANSLATE = 2;
    /** MiLMMT-46 plain-text prompt, greedy decoding. */
    public static final int FORMAT_PLAIN_MT = 3;
    /** Index-Translate Qwen3.5 chat template, greedy decoding. */
    public static final int FORMAT_INDEX = 4;

    /** Proven default temperature (GGUF Test v2, strategy B). */
    public static final float DEFAULT_TEMPERATURE = 0.7f;

    public static class Model {
        public final String fileName;
        public final String displayName;
        public final long sizeBytes;
        public final String repoId;
        public final String license;
        public final int format;
        public final float temperature;
        public final int descResId;

        Model(String fileName, String displayName, long sizeBytes, String repoId,
              String license, int format, float temperature, int descResId) {
            this.fileName = fileName;
            this.displayName = displayName;
            this.sizeBytes = sizeBytes;
            this.repoId = repoId;
            this.license = license;
            this.format = format;
            this.temperature = temperature;
            this.descResId = descResId;
        }

        public String url() {
            return "https://huggingface.co/" + repoId + "/resolve/main/" + fileName;
        }
    }

    public static final Model[] MODELS = {
            new Model("Index-Translate-2B.Q4_K_M.gguf", "Index-Translate 2B", 1312164352L,
                    "IndexTeam/Index-Translate-2B-GGUF", "Apache-2.0",
                    FORMAT_INDEX, 0.0f, R.string.desc_index2),
            new Model("Hy-MT2-1.8B-Q4_K_M.gguf", "Hy-MT2 1.8B", 1133080448L,
                    "tencent/Hy-MT2-1.8B-GGUF", "Apache-2.0",
                    FORMAT_HUNYUAN, 0.7f, R.string.desc_hymt2),
            new Model("translategemma-4b-it.Q4_K_M.gguf", "TranslateGemma 4B", 2489909760L,
                    "mradermacher/translategemma-4b-it-GGUF", "Gemma",
                    FORMAT_GEMMA3_TRANSLATE, 0.7f, R.string.desc_translategemma),
            new Model("MiLMMT-46-4B-v0.1.Q4_K_M.gguf", "MiLMMT-46 4B", 2867472640L,
                    "mradermacher/MiLMMT-46-4B-v0.1-GGUF", "Gemma",
                    FORMAT_PLAIN_MT, 0.0f, R.string.desc_milmmt),
            new Model("Index-Translate-9B.Q4_K_M.gguf", "Index-Translate 9B", 5780090304L,
                    "IndexTeam/Index-Translate-9B-GGUF", "Apache-2.0",
                    FORMAT_INDEX, 0.0f, R.string.desc_index9),
    };

    public static Model byFileName(String fileName) {
        if (fileName == null) {
            return null;
        }
        for (Model m : MODELS) {
            if (m.fileName.equals(fileName)) {
                return m;
            }
        }
        return null;
    }

    public static boolean isCatalogFile(String fileName) {
        return byFileName(fileName) != null;
    }

    /** Prompt format for a model file; user-picked files use strategy B. */
    public static int formatForFile(String fileName) {
        Model m = byFileName(fileName);
        return m == null ? FORMAT_GEMMA4 : m.format;
    }

    /** Load-time temperature for a model file; user-picked files use 0.7. */
    public static float temperatureForFile(String fileName) {
        Model m = byFileName(fileName);
        return m == null ? DEFAULT_TEMPERATURE : m.temperature;
    }
}
