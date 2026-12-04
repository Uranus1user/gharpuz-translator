package com.example.gharpuztranslator;

import android.content.Context;
import android.widget.ArrayAdapter;

/**
 * The 59 languages of Google ML Kit on-device translation
 * (com.google.mlkit:translate:17.0.3), verified from the real AAR:
 * the TranslateLanguage class constants were parsed out of the
 * classes.jar in translate-17.0.3.aar (Google Maven), and the list was
 * cross-checked against TranslateLanguage.getAllLanguages() — 59 codes.
 *
 * The same ISO 639-1 codes are used for the whisper speech-language
 * picker (whisper supports 99 languages; its codes overlap this list).
 *
 * Order: English and Persian first (the defaults, most-used), then the
 * rest in the AAR's order. Every array below is aligned by index.
 */
public final class LanguageList {

    private LanguageList() {
    }

    /** ML Kit language codes (ISO 639-1). */
    public static final String[] CODES = {
            "en", "fa",
            "af", "sq", "ar", "be", "bg", "bn", "ca", "zh", "hr", "cs",
            "da", "nl", "eo", "et", "fi", "fr", "gl", "ka", "de", "el",
            "gu", "ht", "he", "hi", "hu", "is", "id", "ga", "it", "ja",
            "kn", "ko", "lt", "lv", "mk", "mr", "ms", "mt", "no", "pl",
            "pt", "ro", "ru", "sk", "sl", "es", "sv", "sw", "tl", "ta",
            "te", "th", "tr", "uk", "ur", "vi", "cy"
    };

    /**
     * v7: the ML Kit codes that whisper.cpp also supports for speech
     * recognition (53 of the 59). NOT in whisper's 99-language list, so
     * excluded from the speech-language dropdown (picking one would make
     * transcription fail): eo (Esperanto), gu (Gujarati), ht (Haitian
     * Creole), ga (Irish), mt (Maltese), tl (Tagalog). Same order as CODES.
     */
    public static final String[] WHISPER_CODES = {
            "en", "fa",
            "af", "sq", "ar", "be", "bg", "bn", "ca", "zh", "hr", "cs",
            "da", "nl", "et", "fi", "fr", "gl", "ka", "de", "el",
            "he", "hi", "hu", "is", "id", "it", "ja",
            "kn", "ko", "lt", "lv", "mk", "mr", "ms", "no", "pl",
            "pt", "ro", "ru", "sk", "sl", "es", "sv", "sw", "ta",
            "te", "th", "tr", "uk", "ur", "vi", "cy"
    };

    /** Persian display names, same order as CODES. */
    public static final String[] FA_NAMES = {
            "انگلیسی", "فارسی",
            "آفریکانس", "آلبانیایی", "عربی", "بلاروسی", "بلغاری", "بنگالی",
            "کاتالان", "چینی", "کرواتی", "چکی",
            "دانمارکی", "هلندی", "اسپرانتو", "استونیایی", "فنلاندی", "فرانسوی",
            "گالیسیایی", "گرجی", "آلمانی", "یونانی",
            "گجراتی", "کریول هائیتی", "عبری", "هندی", "مجاری", "ایسلندی",
            "اندونزیایی", "ایرلندی", "ایتالیایی", "ژاپنی",
            "کانارا", "کره‌ای", "لیتوانیایی", "لتونیایی", "مقدونی", "مراتی",
            "مالایی", "مالتی", "نروژی", "لهستانی",
            "پرتغالی", "رومانیایی", "روسی", "اسلواکی", "اسلوونیایی", "اسپانیایی",
            "سوئدی", "سواحلی", "تاگالوگ", "تامیل",
            "تلوگو", "تایلندی", "ترکی استانبولی", "اوکراینی", "اردو", "ویتنامی",
            "ولزی"
    };

    /** English display names, same order as CODES. */
    public static final String[] EN_NAMES = {
            "English", "Persian",
            "Afrikaans", "Albanian", "Arabic", "Belarusian", "Bulgarian", "Bengali",
            "Catalan", "Chinese", "Croatian", "Czech",
            "Danish", "Dutch", "Esperanto", "Estonian", "Finnish", "French",
            "Galician", "Georgian", "German", "Greek",
            "Gujarati", "Haitian Creole", "Hebrew", "Hindi", "Hungarian", "Icelandic",
            "Indonesian", "Irish", "Italian", "Japanese",
            "Kannada", "Korean", "Lithuanian", "Latvian", "Macedonian", "Marathi",
            "Malay", "Maltese", "Norwegian", "Polish",
            "Portuguese", "Romanian", "Russian", "Slovak", "Slovenian", "Spanish",
            "Swedish", "Swahili", "Tagalog", "Tamil",
            "Telugu", "Thai", "Turkish", "Ukrainian", "Urdu", "Vietnamese",
            "Welsh"
    };

    /**
     * Chinese display names, same order as CODES. Used only inside the
     * Index-Translate GGUF prompt, whose instruction is written in
     * Chinese ("请将以下文本翻译为{target}…"). Standard Chinese language
     * names; an unknown code falls back to its English name.
     */
    public static final String[] ZH_NAMES = {
            "英语", "波斯语",
            "南非荷兰语", "阿尔巴尼亚语", "阿拉伯语", "白俄罗斯语", "保加利亚语", "孟加拉语",
            "加泰罗尼亚语", "汉语", "克罗地亚语", "捷克语",
            "丹麦语", "荷兰语", "世界语", "爱沙尼亚语", "芬兰语", "法语",
            "加利西亚语", "格鲁吉语", "德语", "希腊语",
            "古吉拉特语", "海地克里奥尔语", "希伯来语", "印地语", "匈牙利语", "冰岛语",
            "印尼语", "爱尔兰语", "意大利语", "日语",
            "卡纳达语", "韩语", "立陶宛语", "拉脱维亚语", "马其顿语", "马拉地语",
            "马来语", "马耳他语", "挪威语", "波兰语",
            "葡萄牙语", "罗马尼亚语", "俄语", "斯洛伐克语", "斯洛文尼亚语", "西班牙语",
            "瑞典语", "斯瓦希里语", "他加禄语", "泰米尔语",
            "泰卢固语", "泰语", "土耳其语", "乌克兰语", "乌尔都语", "越南语",
            "威尔士语"
    };

    public static int indexOf(String code) {
        if (code == null) {
            return -1;
        }
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(code)) {
                return i;
            }
        }
        return -1;
    }

    public static boolean isSupported(String code) {
        return indexOf(code) >= 0;
    }

    /** Persian name ("فارسی"), or the code itself when unknown. */
    public static String faName(String code) {
        int i = indexOf(code);
        return i >= 0 ? FA_NAMES[i] : code;
    }

    /** English name ("Persian"), or the code itself when unknown. */
    public static String enName(String code) {
        int i = indexOf(code);
        return i >= 0 ? EN_NAMES[i] : code;
    }

    /** Chinese name ("波斯语"), or the English name when unknown. */
    public static String zhName(String code) {
        int i = indexOf(code);
        return i >= 0 ? ZH_NAMES[i] : enName(code);
    }

    /** Dropdown label: Persian name with the English name in parentheses. */
    public static String displayName(String code) {
        return faName(code) + " (" + enName(code) + ")";
    }

    /** All dropdown labels, in CODES order. */
    public static String[] displayNames() {
        String[] out = new String[CODES.length];
        for (int i = 0; i < CODES.length; i++) {
            out[i] = displayName(CODES[i]);
        }
        return out;
    }

    /** Language code at a spinner position (same order as displayNames). */
    public static String codeAt(int position) {
        if (position < 0 || position >= CODES.length) {
            return "en";
        }
        return CODES[position];
    }

    /**
     * Spinner adapter with the app's own item layouts (readable text in
     * both light and dark themes). The caller sets the selection from
     * {@link #indexOf(String)} and reads the code back with
     * {@link #codeAt(int)}.
     */
    public static ArrayAdapter<String> adapter(Context context) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context,
                R.layout.item_spinner, displayNames());
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        return adapter;
    }

    /** Position of a code inside WHISPER_CODES, or -1 when not supported. */
    public static int whisperIndexOf(String code) {
        if (code == null) {
            return -1;
        }
        for (int i = 0; i < WHISPER_CODES.length; i++) {
            if (WHISPER_CODES[i].equals(code)) {
                return i;
            }
        }
        return -1;
    }

    /** Whisper-supported code at a spinner position (same order as WHISPER_CODES). */
    public static String whisperCodeAt(int position) {
        if (position < 0 || position >= WHISPER_CODES.length) {
            return "en";
        }
        return WHISPER_CODES[position];
    }

    /**
     * Speech-language dropdown: "Auto" first, then only the languages
     * whisper.cpp can actually recognise.
     */
    public static ArrayAdapter<String> whisperAdapter(Context context, String autoLabel) {
        String[] labels = new String[WHISPER_CODES.length + 1];
        labels[0] = autoLabel;
        for (int i = 0; i < WHISPER_CODES.length; i++) {
            labels[i + 1] = displayName(WHISPER_CODES[i]);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context,
                R.layout.item_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        return adapter;
    }
}
