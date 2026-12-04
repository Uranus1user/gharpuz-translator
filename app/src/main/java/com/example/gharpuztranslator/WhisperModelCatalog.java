package com.example.gharpuztranslator;

/**
 * Catalog of downloadable whisper.cpp ggml models.
 *
 * Files are hosted by the whisper.cpp project on Hugging Face:
 * https://huggingface.co/ggerganov/whisper.cpp/resolve/main/&lt;file&gt;
 * Every URL and byte size below was verified with an HTTP HEAD request.
 *
 * Accuracy figures are the published word error rates (WER) on the English
 * LibriSpeech test-clean set from the Whisper paper / independent benchmarks
 * (tiny ~7.5%, base ~5.0%, small ~3.4%, medium ~2.9%, large-v3-turbo ~2%).
 * Persian speech usually has a higher error rate than English.
 */
public class WhisperModelCatalog {

    public static class Model {
        public final String fileName;
        public final String displayName;
        public final long sizeBytes;
        public final int accuracyResId;

        Model(String fileName, String displayName, long sizeBytes, int accuracyResId) {
            this.fileName = fileName;
            this.displayName = displayName;
            this.sizeBytes = sizeBytes;
            this.accuracyResId = accuracyResId;
        }

        public String url() {
            return BASE_URL + fileName;
        }
    }

    private static final String BASE_URL =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/";

    public static final Model[] MODELS = {
            new Model("ggml-tiny.bin", "Tiny", 77691713L, R.string.acc_tiny),
            new Model("ggml-base.bin", "Base", 147951465L, R.string.acc_base),
            new Model("ggml-small.bin", "Small", 487601967L, R.string.acc_small),
            new Model("ggml-medium.bin", "Medium", 1533763059L, R.string.acc_medium),
            new Model("ggml-large-v3-turbo.bin", "Large v3 Turbo", 1624555275L, R.string.acc_turbo),
            new Model("ggml-tiny-q5_1.bin", "Tiny (Q5)", 32152673L, R.string.acc_tiny_q5),
            new Model("ggml-base-q5_1.bin", "Base (Q5)", 59707625L, R.string.acc_base_q5),
            new Model("ggml-small-q5_1.bin", "Small (Q5)", 190085487L, R.string.acc_small_q5),
            new Model("ggml-medium-q5_0.bin", "Medium (Q5)", 539212467L, R.string.acc_medium_q5),
            new Model("ggml-large-v3-turbo-q5_0.bin", "Large v3 Turbo (Q5)", 574041195L, R.string.acc_turbo_q5),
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
}
