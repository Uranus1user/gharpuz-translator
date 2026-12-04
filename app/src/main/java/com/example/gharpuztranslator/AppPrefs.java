package com.example.gharpuztranslator;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import java.io.File;
import java.util.Locale;

/**
 * Shared preferences keys and small static helpers used by every
 * activity in v5 (the single activity of v4 was split into
 * Home / Translate / Pipeline / Models / History / Settings).
 */
public final class AppPrefs {

    private AppPrefs() {
    }

    public static final String PREFS = "gharpuz_translator";
    // v1.1: first-run user mode. "auto" = the app scans the phone and
    // picks the best translation method; "manual" = the user chooses
    // everything. Default "manual" so upgrading users see no change.
    public static final String KEY_USER_MODE = "user_mode";
    public static final String KEY_MODE_CHOSEN = "user_mode_chosen";
    public static final String MODE_AUTO = "auto";
    public static final String MODE_MANUAL = "manual";
    // v1.1: "Don't show again" for the thermal (phone-hot) dialog.
    public static final String KEY_HIDE_THERMAL_DIALOG = "hide_thermal_dialog";

    public static String getUserMode(Context context) {
        String mode = prefs(context).getString(KEY_USER_MODE, MODE_MANUAL);
        return MODE_AUTO.equals(mode) ? MODE_AUTO : MODE_MANUAL;
    }

    public static void setUserMode(Context context, String mode) {
        prefs(context).edit().putString(KEY_USER_MODE,
                MODE_AUTO.equals(mode) ? MODE_AUTO : MODE_MANUAL).apply();
    }

    public static boolean isAutoMode(Context context) {
        return MODE_AUTO.equals(getUserMode(context));
    }

    public static boolean isModeChosen(Context context) {
        return prefs(context).getBoolean(KEY_MODE_CHOSEN, false);
    }

    public static void setModeChosen(Context context, boolean chosen) {
        prefs(context).edit().putBoolean(KEY_MODE_CHOSEN, chosen).apply();
    }

    public static boolean thermalDialogHidden(Context context) {
        return prefs(context).getBoolean(KEY_HIDE_THERMAL_DIALOG, false);
    }

    public static void setThermalDialogHidden(Context context, boolean hidden) {
        prefs(context).edit().putBoolean(KEY_HIDE_THERMAL_DIALOG, hidden).apply();
    }

    /** Clears every "Don't show again" choice (Settings reset row). */
    public static void resetHiddenMessages(Context context) {
        prefs(context).edit().remove(KEY_HIDE_THERMAL_DIALOG).apply();
    }

    public static final String KEY_ENGINE = "engine";
    public static final String KEY_GGUF_NAME = "gguf_model_name";
    public static final String KEY_GGUF_SIZE = "gguf_model_size";
    public static final String KEY_GGUF_FALLBACK = "gguf_mlkit_fallback";
    public static final String KEY_WHISPER_MODEL = "whisper_model_file";
    public static final String KEY_WHISPER_LANG = "whisper_lang";
    public static final String KEY_PIPE_TRANSLATE = "pipe_translate_mode";
    public static final String KEY_DEF_DIR = "def_dir";
    // v7: translation languages (ML Kit codes, e.g. "en", "fa", "de").
    // The old direction pref (KEY_DEF_DIR) is migrated once, below.
    public static final String KEY_SRC_LANG = "src_lang";
    public static final String KEY_TGT_LANG = "tgt_lang";
    // v7: pipeline translation target (defaults to the Translate screen's
    // target language when unset).
    public static final String KEY_PIPE_TGT_LANG = "pipe_tgt_lang";
    public static final String KEY_THEME = "theme";
    public static final String KEY_PIPE_NOTIFS = "pipe_notifs";
    public static final String KEY_KEEP_SCREEN = "gguf_keep_screen";
    public static final String KEY_VIDEO_URI = "pipe_video_uri";
    public static final String KEY_VIDEO_NAME = "pipe_video_name";
    // v6.3: pipeline translation source — downloaded catalog GGUF model
    // and user-picked .gguf file are separate from the Translate
    // screen's global GGUF file, so the two screens never fight.
    public static final String KEY_PIPE_GGUF_DOWNLOADED = "pipe_gguf_downloaded";
    public static final String KEY_PIPE_GGUF_CUSTOM_NAME = "pipe_gguf_custom_name";
    public static final String KEY_PIPE_GGUF_CUSTOM_SIZE = "pipe_gguf_custom_size";
    // v6: accent colour + pure-black (AMOLED) theme.
    public static final String KEY_ACCENT = "accent";
    public static final String KEY_AMOLED = "amoled";
    // v6: subtitle-attach (FFmpeg) options.
    public static final String KEY_ATTACH_MODE = "attach_mode";
    public static final String KEY_ATTACH_CONTAINER = "attach_container";
    public static final String KEY_ATTACH_OUT_FOLDER = "attach_out_folder";
    public static final String KEY_ATTACH_FONT_SIZE = "attach_font_size";
    public static final String KEY_ATTACH_FONT_COLOR = "attach_font_color";
    public static final String KEY_ATTACH_OUTLINE = "attach_outline";
    public static final String KEY_ATTACH_POSITION = "attach_position";
    public static final String KEY_ATTACH_FONT = "attach_font";
    public static final String KEY_ATTACH_SOFT_LANG = "attach_soft_lang";
    public static final String KEY_ATTACH_SOFT_TITLE = "attach_soft_title";
    public static final String KEY_ATTACH_SOFT_DEFAULT = "attach_soft_default";
    public static final String KEY_ATTACH_SOFT_FORCED = "attach_soft_forced";
    public static final String DIR_EN_FA = "en_to_fa";
    public static final String DIR_FA_EN = "fa_to_en";
    public static final String ENGINE_MLKIT = "mlkit";
    public static final String ENGINE_GGUF = "gguf";

    // v1.1: hardsub translate & cover options.
    public static final String KEY_HS_SRC_LANG = "hs_src_lang";
    public static final String KEY_HS_TGT_LANG = "hs_tgt_lang";
    public static final String KEY_HS_TRANSLATE_MODE = "hs_translate_mode";
    public static final String KEY_HS_OPACITY = "hs_opacity";
    public static final String KEY_HS_BOX_COLOR = "hs_box_color";
    public static final String KEY_HS_TEXT_COLOR = "hs_text_color";
    public static final String KEY_HS_FONT = "hs_font";
    public static final String KEY_HS_POSITION = "hs_position";
    public static final String KEY_HS_VIDEO_URI = "hs_video_uri";
    public static final String KEY_HS_VIDEO_NAME = "hs_video_name";
    public static final String HS_BOX_BLACK = "black";
    public static final String HS_BOX_WHITE = "white";
    public static final String HS_TEXT_WHITE = "white";
    public static final String HS_TEXT_YELLOW = "yellow";
    public static final String HS_TEXT_CYAN = "cyan";
    public static final String HS_TEXT_BLACK = "black";
    public static final int HS_POS_AUTO = 0;
    public static final int HS_POS_BOTTOM = 1;
    public static final int HS_POS_TOP = 2;

    // v1.1: "Also translate the video's on-screen / hardsub texts?"
    // option (feature 4), shared by Pipeline / Attach / All-in-one.
    public static final String KEY_OS_ENABLED = "os_enabled";
    public static final String KEY_OS_SCAN_AREA = "os_scan_area";
    public static final int OS_SCAN_SUBTITLE_ZONE = 0;
    public static final int OS_SCAN_FULL_FRAME = 1;

    // v1.1: all-in-one section options.
    public static final String KEY_AIO_VIDEO_URI = "aio_video_uri";
    public static final String KEY_AIO_VIDEO_NAME = "aio_video_name";
    public static final String KEY_AIO_TYPE = "aio_type";
    public static final String KEY_AIO_STREAM_INDEX = "aio_stream_index";
    public static final String KEY_AIO_SRC_LANG = "aio_src_lang";
    public static final String KEY_AIO_TGT_LANG = "aio_tgt_lang";
    public static final String KEY_AIO_TRANSLATE_MODE = "aio_translate_mode";
    public static final String KEY_AIO_OUTPUT = "aio_output";
    public static final String KEY_AIO_CONTAINER = "aio_container";
    public static final String KEY_AIO_REVIEW = "aio_review";
    public static final int AIO_TYPE_HARDSUB = 0;
    public static final int AIO_TYPE_SOFTSUB = 1;
    public static final int AIO_TYPE_SPEECH = 2;
    public static final int AIO_OUT_SOFT = 0;
    public static final int AIO_OUT_BURN = 1;
    public static final int AIO_OUT_SRT_ONLY = 2;

    // v1.1: timeline editor last video (draft restore).
    public static final String KEY_TL_VIDEO_URI = "tl_video_uri";
    public static final String KEY_TL_VIDEO_NAME = "tl_video_name";
    // v1.2: timeline editor video-area height ratio (0.20..0.65).
    public static final String KEY_TL_VIDEO_RATIO = "tl_video_ratio";
    public static final float TL_VIDEO_RATIO_DEFAULT = 0.38f;

    /** Timeline editor video height ratio, clamped to 0.20..0.65. */
    public static float tlVideoRatio(Context context) {
        float v = prefs(context).getFloat(KEY_TL_VIDEO_RATIO,
                TL_VIDEO_RATIO_DEFAULT);
        if (v < 0.20f) {
            return 0.20f;
        }
        return Math.min(v, 0.65f);
    }

    public static void setTlVideoRatio(Context context, float ratio) {
        float v = ratio < 0.20f ? 0.20f : Math.min(ratio, 0.65f);
        prefs(context).edit().putFloat(KEY_TL_VIDEO_RATIO, v).apply();
    }

    // v1.2: photo translation options.
    public static final String KEY_PH_SRC_AUTO = "ph_src_auto";
    public static final String KEY_PH_SRC_LANG = "ph_src_lang";
    public static final String KEY_PH_TGT_LANG = "ph_tgt_lang";
    public static final String KEY_PH_TRANSLATE_MODE = "ph_translate_mode";
    public static final String KEY_PH_RESULT_MODE = "ph_result_mode";
    public static final String KEY_PH_OPACITY = "ph_opacity";
    public static final String KEY_PH_BOX_COLOR = "ph_box_color";
    public static final String KEY_PH_TEXT_COLOR = "ph_text_color";
    public static final int PH_RESULT_OVERLAY = 0;
    public static final int PH_RESULT_LIST = 1;

    /** Photo cover opacity 0..100 (default 90). */
    public static int phOpacity(Context context) {
        int v = prefs(context).getInt(KEY_PH_OPACITY, 90);
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    // v1.2: text translation options + recent history (JSON array).
    public static final String KEY_TX_SRC_AUTO = "tx_src_auto";
    public static final String KEY_TX_SRC_LANG = "tx_src_lang";
    public static final String KEY_TX_TGT_LANG = "tx_tgt_lang";
    public static final String KEY_TX_TRANSLATE_MODE = "tx_translate_mode";
    public static final String KEY_TX_HISTORY = "tx_history";

    /** Hardsub cover opacity 0..100 (default 90). */
    public static int hsOpacity(Context context) {
        int v = prefs(context).getInt(KEY_HS_OPACITY, 90);
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    /** True when the "also translate on-screen texts" option is on. */
    public static boolean osEnabled(Context context) {
        return prefs(context).getBoolean(KEY_OS_ENABLED, false);
    }

    /** On-screen OCR scan area (default: full frame). */
    public static int osScanArea(Context context) {
        int v = prefs(context).getInt(KEY_OS_SCAN_AREA, OS_SCAN_FULL_FRAME);
        return v == OS_SCAN_SUBTITLE_ZONE ? OS_SCAN_SUBTITLE_ZONE : OS_SCAN_FULL_FRAME;
    }

    /** GGUF settings proven on the Galaxy A15 (GGUF Test v2, strategy B). */
    public static final int GGUF_CONTEXT_SIZE = 1024;
    public static final int GGUF_MAX_TOKENS = 128;

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** True when the default (and current) translation direction is English → Persian. */
    public static boolean isEnToFa(Context context) {
        return !DIR_FA_EN.equals(prefs(context).getString(KEY_DEF_DIR, DIR_EN_FA));
    }

    /**
     * Source language code (default "en"). Migrates the old en/fa
     * direction pref once: en→fa becomes src=en, fa→en becomes src=fa.
     */
    public static String getSourceLang(Context context) {
        SharedPreferences p = prefs(context);
        String code = p.getString(KEY_SRC_LANG, null);
        if (code != null && LanguageList.isSupported(code)) {
            return code;
        }
        String src = isEnToFa(context) ? "en" : "fa";
        p.edit().putString(KEY_SRC_LANG, src).apply();
        return src;
    }

    /** Target language code (default "fa"). Migrates the old direction pref once. */
    public static String getTargetLang(Context context) {
        SharedPreferences p = prefs(context);
        String code = p.getString(KEY_TGT_LANG, null);
        if (code != null && LanguageList.isSupported(code)) {
            return code;
        }
        String tgt = isEnToFa(context) ? "fa" : "en";
        p.edit().putString(KEY_TGT_LANG, tgt).apply();
        return tgt;
    }

    public static void setSourceLang(Context context, String code) {
        if (code == null || !LanguageList.isSupported(code)) {
            return;
        }
        prefs(context).edit().putString(KEY_SRC_LANG, code).apply();
    }

    public static void setTargetLang(Context context, String code) {
        if (code == null || !LanguageList.isSupported(code)) {
            return;
        }
        prefs(context).edit().putString(KEY_TGT_LANG, code).apply();
    }

    // v7.1: GGUF translation style (see GgufPromptBuilder).
    public static final String KEY_GGUF_STYLE = "gguf_style";
    public static final int GGUF_STYLE_STANDARD = 0;
    public static final int GGUF_STYLE_SIMPLE = 1;
    public static final int GGUF_STYLE_STRICT = 2;
    public static final int GGUF_STYLE_FEWSHOT = 3;
    public static final int GGUF_STYLE_CONTEXT = 4;

    /** GGUF translation style (default standard = phone-proven strategy B). */
    public static int getGgufStyle(Context context) {
        int style = prefs(context).getInt(KEY_GGUF_STYLE, GGUF_STYLE_STANDARD);
        if (style < GGUF_STYLE_STANDARD || style > GGUF_STYLE_CONTEXT) {
            return GGUF_STYLE_STANDARD;
        }
        return style;
    }

    public static void setGgufStyle(Context context, int style) {
        if (style < GGUF_STYLE_STANDARD || style > GGUF_STYLE_CONTEXT) {
            style = GGUF_STYLE_STANDARD;
        }
        prefs(context).edit().putInt(KEY_GGUF_STYLE, style).apply();
    }

    /** Pipeline translation target; defaults to the Translate screen's target. */
    public static String getPipeTargetLang(Context context) {
        String code = prefs(context).getString(KEY_PIPE_TGT_LANG, null);
        if (code != null && LanguageList.isSupported(code)) {
            return code;
        }
        return getTargetLang(context);
    }

    public static void setPipeTargetLang(Context context, String code) {
        if (code == null || !LanguageList.isSupported(code)) {
            return;
        }
        prefs(context).edit().putString(KEY_PIPE_TGT_LANG, code).apply();
    }

    public static boolean engineIsGguf(Context context) {
        return ENGINE_GGUF.equals(prefs(context).getString(KEY_ENGINE, ENGINE_MLKIT));
    }

    public static void setEngine(Context context, boolean gguf) {
        prefs(context).edit()
                .putString(KEY_ENGINE, gguf ? ENGINE_GGUF : ENGINE_MLKIT)
                .apply();
    }

    public static void setDirection(Context context, boolean enToFa) {
        prefs(context).edit()
                .putString(KEY_DEF_DIR, enToFa ? DIR_EN_FA : DIR_FA_EN)
                .apply();
    }

    /** The selected GGUF model file, or null when none is selected / the file is gone. */
    public static File getGgufModelFile(Context context) {
        String name = prefs(context).getString(KEY_GGUF_NAME, null);
        if (name == null) {
            return null;
        }
        File file = new File(new File(context.getFilesDir(), "models"), name);
        long size = prefs(context).getLong(KEY_GGUF_SIZE, -1);
        if (!file.exists() || (size >= 0 && file.length() != size)) {
            return null;
        }
        return file;
    }

    public static boolean ggufFallbackEnabled(Context context) {
        return prefs(context).getBoolean(KEY_GGUF_FALLBACK, true);
    }

    /** The downloaded catalog GGUF model selected for the pipeline, or null. */
    public static File getPipeGgufDownloadedFile(Context context) {
        String name = prefs(context).getString(KEY_PIPE_GGUF_DOWNLOADED, null);
        if (name == null) {
            return null;
        }
        GgufModelCatalog.Model m = GgufModelCatalog.byFileName(name);
        if (m == null) {
            return null;
        }
        File file = new File(new File(context.getFilesDir(), "models"), name);
        if (!file.exists() || file.length() != m.sizeBytes) {
            return null;
        }
        return file;
    }

    /** The user-picked .gguf file for the pipeline, or null (separate from
     * the Translate screen's GGUF file). */
    public static File getPipeGgufCustomFile(Context context) {
        String name = prefs(context).getString(KEY_PIPE_GGUF_CUSTOM_NAME, null);
        if (name == null) {
            return null;
        }
        File file = new File(new File(context.getFilesDir(), "models"), name);
        long size = prefs(context).getLong(KEY_PIPE_GGUF_CUSTOM_SIZE, -1);
        if (!file.exists() || (size >= 0 && file.length() != size)) {
            return null;
        }
        return file;
    }

    public static boolean pipeNotifsEnabled(Context context) {
        return prefs(context).getBoolean(KEY_PIPE_NOTIFS, true);
    }

    public static boolean keepScreenEnabled(Context context) {
        return prefs(context).getBoolean(KEY_KEEP_SCREEN, true);
    }

    public static int themeModeForPref(String themePref) {
        if ("light".equals(themePref)) {
            return AppCompatDelegate.MODE_NIGHT_NO;
        }
        if ("system".equals(themePref)) {
            return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        }
        return AppCompatDelegate.MODE_NIGHT_YES;
    }

    /** Applies the saved theme choice; call before super.onCreate / setContentView. */
    public static void applyTheme(Context context) {
        String themePref = prefs(context).getString(KEY_THEME, "dark");
        AppCompatDelegate.setDefaultNightMode(themeModeForPref(themePref));
    }

    public static String sanitizeFileName(String name) {
        if (name == null) {
            return "model.gguf";
        }
        String clean = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return clean.isEmpty() ? "model.gguf" : clean;
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) {
            return "?";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    /** Number of fully downloaded catalog models (whisper + GGUF). */
    public static int countDownloadedModels(Context context) {
        File dir = new File(context.getFilesDir(), "models");
        int count = 0;
        for (WhisperModelCatalog.Model m : WhisperModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                count++;
            }
        }
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                count++;
            }
        }
        return count;
    }

    /** Total bytes of fully downloaded catalog models (whisper + GGUF). */
    public static long totalDownloadedModelBytes(Context context) {
        File dir = new File(context.getFilesDir(), "models");
        long total = 0;
        for (WhisperModelCatalog.Model m : WhisperModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                total += f.length();
            }
        }
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                total += f.length();
            }
        }
        return total;
    }

    /** Deletes downloaded catalog models only (whisper + GGUF catalog). */
    public static void deleteAllDownloadedModels(Context context) {
        // Capture the selected model name BEFORE deleting the files.
        File selected = getGgufModelFile(context);
        File dir = new File(context.getFilesDir(), "models");
        for (WhisperModelCatalog.Model m : WhisperModelCatalog.MODELS) {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, m.fileName).delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, m.fileName + ".part").delete();
        }
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, m.fileName).delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, m.fileName + ".part").delete();
        }
        if (selected != null && GgufModelCatalog.isCatalogFile(selected.getName())) {
            prefs(context).edit().remove(KEY_GGUF_NAME).remove(KEY_GGUF_SIZE).apply();
        }
        prefs(context).edit().putString(KEY_WHISPER_MODEL, "").apply();
    }
}
