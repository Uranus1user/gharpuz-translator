package com.example.gharpuztranslator;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

/**
 * The ONE visible-selected-state pattern for the whole app (v6).
 *
 * Selected option: accent-filled button / accent 2dp stroke + light
 * accent fill + a check icon at the end.
 * Unselected option: neutral surface fill + 1dp neutral stroke, no check.
 *
 * MaterialButton.setChecked() alone changes nothing visible with the
 * default button style, so every selector in the app must go through
 * here (engine, direction, theme, accent, tabs, pipeline language /
 * translation mode, model rows, attach mode and attach style options).
 */
public final class SelectedState {

    private SelectedState() {
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static int neutralStroke(Context context) {
        return context.getColor(R.color.divider);
    }

    /** Option button: selected = solid accent + check icon, else neutral. */
    public static void applyButton(MaterialButton btn, Context context, boolean selected) {
        if (btn == null) {
            return;
        }
        btn.setChecked(selected);
        int accent = ThemeHelper.accentColor(context);
        if (selected) {
            btn.setBackgroundTintList(ColorStateList.valueOf(accent));
            btn.setStrokeColor(ColorStateList.valueOf(accent));
            btn.setStrokeWidth(dp(context, 2));
            btn.setTextColor(Color.WHITE);
            btn.setIconResource(R.drawable.ic_check);
            btn.setIconGravity(MaterialButton.ICON_GRAVITY_END);
            btn.setIconTint(ColorStateList.valueOf(Color.WHITE));
        } else {
            btn.setBackgroundTintList(ColorStateList.valueOf(
                    ThemeHelper.resolveColor(context, R.attr.gharpuzSurface)));
            btn.setStrokeColor(ColorStateList.valueOf(neutralStroke(context)));
            btn.setStrokeWidth(dp(context, 1));
            btn.setTextColor(context.getColor(R.color.text_primary));
            btn.setIcon(null);
        }
    }

    /**
     * Accent-picker button: the button shows its own accent colour when
     * selected (instead of the current theme accent).
     */
    public static void applyAccentButton(MaterialButton btn, String accentKey,
                                         Context context, boolean selected) {
        if (btn == null) {
            return;
        }
        btn.setChecked(selected);
        int color = ThemeHelper.accentColorForKey(accentKey);
        if (selected) {
            btn.setBackgroundTintList(ColorStateList.valueOf(color));
            btn.setStrokeColor(ColorStateList.valueOf(color));
            btn.setStrokeWidth(dp(context, 2));
            btn.setTextColor(Color.WHITE);
            btn.setIconResource(R.drawable.ic_check);
            btn.setIconGravity(MaterialButton.ICON_GRAVITY_END);
            btn.setIconTint(ColorStateList.valueOf(Color.WHITE));
        } else {
            btn.setBackgroundTintList(ColorStateList.valueOf(
                    ThemeHelper.resolveColor(context, R.attr.gharpuzSurface)));
            btn.setStrokeColor(ColorStateList.valueOf(neutralStroke(context)));
            btn.setStrokeWidth(dp(context, 1));
            btn.setTextColor(context.getColor(R.color.text_primary));
            btn.setIcon(null);
        }
    }

    /** Selectable card (engine cards, attach mode cards). */
    public static void applyCard(MaterialCardView card, Context context, boolean selected) {
        if (card == null) {
            return;
        }
        int accent = ThemeHelper.accentColor(context);
        card.setStrokeColor(selected ? accent : neutralStroke(context));
        card.setStrokeWidth(selected ? dp(context, 2) : 0);
        card.setCardBackgroundColor(selected
                ? ThemeHelper.accentTintColor(context)
                : ThemeHelper.resolveColor(context, R.attr.gharpuzCard));
    }

    /** Background for a programmatic option row (model rows, pipeline rows). */
    public static GradientDrawable rowBackground(Context context, boolean selected) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(context, 12));
        int accent = ThemeHelper.accentColor(context);
        drawable.setStroke(selected ? dp(context, 2) : dp(context, 1),
                selected ? accent : neutralStroke(context));
        drawable.setColor(selected
                ? ThemeHelper.accentTintColor(context)
                : ThemeHelper.resolveColor(context, R.attr.gharpuzSurface));
        return drawable;
    }

    /** A 24dp check icon (accent tinted) to put at the end of a selected row. */
    public static ImageView checkIcon(Context context) {
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_check);
        icon.setColorFilter(ThemeHelper.accentColor(context), PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(context, 28), dp(context, 28));
        params.setMarginStart(dp(context, 8));
        icon.setLayoutParams(params);
        return icon;
    }

    /** Shows or hides a check ImageView that already exists in a layout. */
    public static void setCheckVisible(View checkView, boolean selected) {
        if (checkView != null) {
            checkView.setVisibility(selected ? View.VISIBLE : View.GONE);
        }
    }
}
