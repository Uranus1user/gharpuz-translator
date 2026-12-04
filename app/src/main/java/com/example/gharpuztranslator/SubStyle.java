package com.example.gharpuztranslator;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Subtitle look for the editor preview and the hard-sub burn (v1.0).
 * Sizes are in "720p units": the burn uses a 720-line ASS canvas and
 * the preview scales by the shown video height, so both match.
 */
public final class SubStyle {

    public static final int POS_BOTTOM = 0;
    public static final int POS_MIDDLE = 1;
    public static final int POS_TOP = 2;

    /** Named colours offered in the style dialog (ARGB). */
    public static final int[] COLORS = {
            0xFFFFFFFF, 0xFFFFEB3B, 0xFF00E5FF, 0xFF76FF03, 0xFFFF9800,
            0xFFFF4081, 0xFFE040FB, 0xFF000000, 0xFF424242, 0xFF1565C0};
    public static final int[] COLOR_NAMES = {
            R.string.col_white, R.string.col_yellow, R.string.col_cyan,
            R.string.col_green, R.string.col_orange, R.string.col_pink,
            R.string.col_purple, R.string.col_black, R.string.col_gray,
            R.string.col_blue};

    public int textColor = 0xFFFFFFFF;
    public int outlineColor = 0xFF000000;
    public float outlineWidth = 2f;
    public boolean boxEnabled = false;
    /** Box colour including alpha. */
    public int boxColor = 0xB3000000;
    public int sizePx = 36;
    public int position = POS_BOTTOM;
    public int marginV = 30;
    public boolean bold = false;
    public boolean shadow = true;
    /** Font key, see {@link FontStore}. */
    public String fontKey = FontStore.DEFAULT_KEY;

    private static final String P = "edstyle_";

    public static SubStyle load(Context context) {
        SharedPreferences p = AppPrefs.prefs(context);
        SubStyle s = new SubStyle();
        s.textColor = p.getInt(P + "text", s.textColor);
        s.outlineColor = p.getInt(P + "outline", s.outlineColor);
        s.outlineWidth = p.getFloat(P + "outline_w", s.outlineWidth);
        s.boxEnabled = p.getBoolean(P + "box", s.boxEnabled);
        s.boxColor = p.getInt(P + "box_color", s.boxColor);
        s.sizePx = clamp(p.getInt(P + "size", s.sizePx), 14, 96);
        s.position = clamp(p.getInt(P + "pos", s.position), 0, 2);
        s.marginV = clamp(p.getInt(P + "margin", s.marginV), 0, 300);
        s.bold = p.getBoolean(P + "bold", s.bold);
        s.shadow = p.getBoolean(P + "shadow", s.shadow);
        String font = p.getString(P + "font", s.fontKey);
        s.fontKey = font == null ? FontStore.DEFAULT_KEY : font;
        return s;
    }

    public void save(Context context) {
        AppPrefs.prefs(context).edit()
                .putInt(P + "text", textColor)
                .putInt(P + "outline", outlineColor)
                .putFloat(P + "outline_w", outlineWidth)
                .putBoolean(P + "box", boxEnabled)
                .putInt(P + "box_color", boxColor)
                .putInt(P + "size", sizePx)
                .putInt(P + "pos", position)
                .putInt(P + "margin", marginV)
                .putBoolean(P + "bold", bold)
                .putBoolean(P + "shadow", shadow)
                .putString(P + "font", fontKey)
                .apply();
    }

    public SubStyle copy() {
        SubStyle s = new SubStyle();
        s.textColor = textColor;
        s.outlineColor = outlineColor;
        s.outlineWidth = outlineWidth;
        s.boxEnabled = boxEnabled;
        s.boxColor = boxColor;
        s.sizePx = sizePx;
        s.position = position;
        s.marginV = marginV;
        s.bold = bold;
        s.shadow = shadow;
        s.fontKey = fontKey;
        return s;
    }

    public static int colorIndex(int color) {
        int rgb = color | 0xFF000000;
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == rgb) {
                return i;
            }
        }
        return 0;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
