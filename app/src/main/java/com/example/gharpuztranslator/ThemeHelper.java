package com.example.gharpuztranslator;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.util.TypedValue;

import androidx.appcompat.app.AppCompatDelegate;

/**
 * Theme helper (v6): 8 accent colours + pure-black (AMOLED) mode.
 *
 * Accents are applied as full activity themes (one style per accent,
 * plus one AMOLED variant per accent) so the visible accent really
 * changes everywhere: buttons, switches and progress bars all read
 * colorPrimary / colorSecondary from the theme. Backgrounds come from
 * the gharpuzBg / gharpuzSurface / gharpuzCard theme attributes, so the
 * AMOLED variant can turn them true black in dark mode.
 *
 * Call {@link #applyTheme(Activity)} BEFORE super.onCreate() in every
 * activity (it replaces AppPrefs.applyTheme for the night mode too).
 */
public final class ThemeHelper {

    private ThemeHelper() {
    }

    public static final String ACCENT_PINK = "pink";
    public static final String ACCENT_PURPLE = "purple";
    public static final String ACCENT_BLUE = "blue";
    public static final String ACCENT_TEAL = "teal";
    public static final String ACCENT_GREEN = "green";
    public static final String ACCENT_ORANGE = "orange";
    public static final String ACCENT_RED = "red";
    public static final String ACCENT_BROWN = "brown";

    public static final String[] ACCENT_KEYS = {
            ACCENT_PINK, ACCENT_PURPLE, ACCENT_BLUE, ACCENT_TEAL,
            ACCENT_GREEN, ACCENT_ORANGE, ACCENT_RED, ACCENT_BROWN
    };

    /** Main accent colour per key (same order as ACCENT_KEYS). */
    public static final int[] ACCENT_COLORS = {
            0xFFF74E8C, // pink (Samsung pink, v6 default)
            0xFF7C5CFF, // purple (v5 default)
            0xFF2196F3, // blue
            0xFF009688, // teal
            0xFF4CAF50, // green
            0xFFFF9800, // orange
            0xFFF44336, // red
            0xFF795548  // brown
    };

    /** Darker variant per accent (colorPrimaryVariant). */
    public static final int[] ACCENT_DARK_COLORS = {
            0xFFC9336E,
            0xFF5E3FD6,
            0xFF1565C0,
            0xFF00796B,
            0xFF388E3C,
            0xFFEF6C00,
            0xFFD32F2F,
            0xFF5D4037
    };

    public static String accentKey(Context context) {
        String key = AppPrefs.prefs(context).getString(AppPrefs.KEY_ACCENT, ACCENT_PINK);
        for (String k : ACCENT_KEYS) {
            if (k.equals(key)) {
                return key;
            }
        }
        return ACCENT_PINK;
    }

    public static int accentIndex(Context context) {
        String key = accentKey(context);
        for (int i = 0; i < ACCENT_KEYS.length; i++) {
            if (ACCENT_KEYS[i].equals(key)) {
                return i;
            }
        }
        return 0;
    }

    /** The main accent colour for the saved accent key. */
    public static int accentColor(Context context) {
        return ACCENT_COLORS[accentIndex(context)];
    }

    /** The accent colour for a key, without reading prefs. */
    public static int accentColorForKey(String key) {
        for (int i = 0; i < ACCENT_KEYS.length; i++) {
            if (ACCENT_KEYS[i].equals(key)) {
                return ACCENT_COLORS[i];
            }
        }
        return ACCENT_COLORS[0];
    }

    public static boolean isAmoled(Context context) {
        return AppPrefs.prefs(context).getBoolean(AppPrefs.KEY_AMOLED, false);
    }

    /** True when dark mode is effectively active for the saved theme pref. */
    public static boolean isDarkEffective(Context context) {
        String themePref = AppPrefs.prefs(context).getString(AppPrefs.KEY_THEME, "dark");
        if ("light".equals(themePref)) {
            return false;
        }
        if ("dark".equals(themePref)) {
            return true;
        }
        int night = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    /** AMOLED black only applies in dark mode; in light mode it is ignored. */
    public static boolean amoledActive(Context context) {
        return isAmoled(context) && isDarkEffective(context);
    }

    /** Style resource for the saved accent (+ AMOLED variant when active). */
    public static int themeStyleRes(Context context) {
        boolean amoled = amoledActive(context);
        switch (accentKey(context)) {
            case ACCENT_PURPLE:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentPurple_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentPurple;
            case ACCENT_BLUE:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentBlue_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentBlue;
            case ACCENT_TEAL:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentTeal_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentTeal;
            case ACCENT_GREEN:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentGreen_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentGreen;
            case ACCENT_ORANGE:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentOrange_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentOrange;
            case ACCENT_RED:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentRed_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentRed;
            case ACCENT_BROWN:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentBrown_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentBrown;
            case ACCENT_PINK:
            default:
                return amoled ? R.style.Theme_GharpuzTranslator_AccentPink_Amoled
                        : R.style.Theme_GharpuzTranslator_AccentPink;
        }
    }

    /**
     * Applies night mode + the accent/AMOLED theme. Call before
     * super.onCreate() / setContentView() in every activity.
     */
    public static void applyTheme(Activity activity) {
        String themePref = AppPrefs.prefs(activity).getString(AppPrefs.KEY_THEME, "dark");
        AppCompatDelegate.setDefaultNightMode(AppPrefs.themeModeForPref(themePref));
        activity.setTheme(themeStyleRes(activity));
    }

    /** Resolves a theme attribute (e.g. R.attr.gharpuzBg) to a colour int. */
    public static int resolveColor(Context context, int attr) {
        TypedValue value = new TypedValue();
        Resources.Theme theme = context.getTheme();
        if (theme != null && theme.resolveAttribute(attr, value, true)) {
            if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return value.data;
            }
            if (value.resourceId != 0) {
                try {
                    return context.getColor(value.resourceId);
                } catch (Resources.NotFoundException ignored) {
                    // Fall through to the fallback below.
                }
            }
        }
        return Color.TRANSPARENT;
    }

    /** Accent colour at ~12% opacity, for selected-row/card fills. */
    public static int accentTintColor(Context context) {
        int accent = accentColor(context);
        return Color.argb(31, Color.red(accent), Color.green(accent), Color.blue(accent));
    }

    /** Accent colour at ~12% opacity for a given accent (accent picker). */
    public static int accentTintColorForKey(String key) {
        int accent = accentColorForKey(key);
        return Color.argb(31, Color.red(accent), Color.green(accent), Color.blue(accent));
    }
}
