package com.example.gharpuztranslator;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.0: small shared UI helpers used to tidy every screen the same way:
 * collapsible sections, dropdown (Spinner) helpers, and "explanations"
 * (long hint texts) folded behind an ⓘ toggle on their card title.
 */
public final class UiKit {

    private UiKit() {
    }

    public interface IntCallback {
        void on(int position);
    }

    /** Spinner with the app's item layouts. */
    public static ArrayAdapter<String> adapter(Context c, String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(c, R.layout.item_spinner, items);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown);
        return a;
    }

    public static ArrayAdapter<String> adapter(Context c, List<String> items) {
        return adapter(c, items.toArray(new String[0]));
    }

    /**
     * Sets items + selection and a listener that only fires on real
     * user changes (not on the initial layout callback).
     */
    public static void spinner(Spinner sp, String[] items, int selected, IntCallback cb) {
        sp.setOnItemSelectedListener(null);
        sp.setAdapter(adapter(sp.getContext(), items));
        final int start = Math.max(0, Math.min(items.length - 1, selected));
        sp.setSelection(start, false);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int last = start;

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == last) {
                    return;
                }
                last = position;
                cb.on(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /**
     * Makes {@code header} toggle {@code body}; state is remembered under
     * {@code key}. A chevron is drawn at the end of the header text.
     */
    public static void collapsible(final TextView header, final View body,
                                   final String key, boolean defaultOpen) {
        final Context c = header.getContext();
        boolean open = AppPrefs.prefs(c).getBoolean("sec_" + key, defaultOpen);
        applyOpen(header, body, open);
        header.setClickable(true);
        header.setFocusable(true);
        header.setOnClickListener(v -> {
            boolean now = body.getVisibility() != View.VISIBLE;
            AppPrefs.prefs(c).edit().putBoolean("sec_" + key, now).apply();
            applyOpen(header, body, now);
        });
    }

    private static void applyOpen(TextView header, View body, boolean open) {
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        header.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                open ? R.drawable.ic_expand_less : R.drawable.ic_expand, 0);
        header.setCompoundDrawablePadding(dp(header.getContext(), 6));
        android.graphics.drawable.Drawable[] d = header.getCompoundDrawablesRelative();
        if (d[2] != null) {
            d[2].mutate().setTint(ContextCompat.getColor(header.getContext(),
                    R.color.text_secondary));
        }
        header.setContentDescription(header.getText());
        header.setTag(R.id.tag_open, open);
    }

    public static boolean hintsAlwaysShown(Context c) {
        return AppPrefs.prefs(c).getBoolean("show_hints", false);
    }

    /**
     * Folds long explanation texts of a screen. Every TextView tagged
     * "hint" in the layout is hidden (unless the user turned
     * "always show explanations" on in Settings) and the nearest
     * preceding "title"-tagged TextView gets an ⓘ that shows / hides
     * the hints that belong to it. Keeps screens short and readable
     * without losing the help text.
     */
    public static void foldHints(Activity activity) {
        View root = activity.findViewById(android.R.id.content);
        if (!(root instanceof ViewGroup)) {
            return;
        }
        boolean show = hintsAlwaysShown(activity);
        foldIn((ViewGroup) root, show);
    }

    private static void foldIn(ViewGroup group, boolean show) {
        TextView currentTitle = null;
        List<View> pending = new ArrayList<>();
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            Object tag = child.getTag();
            if ("title".equals(tag) && child instanceof TextView) {
                attach(currentTitle, pending, show);
                pending = new ArrayList<>();
                currentTitle = (TextView) child;
            } else if ("hint".equals(tag)) {
                pending.add(child);
            } else if (child instanceof ViewGroup) {
                foldIn((ViewGroup) child, show);
            }
        }
        attach(currentTitle, pending, show);
    }

    private static void attach(final TextView title, final List<View> hints, boolean show) {
        if (hints.isEmpty()) {
            return;
        }
        for (View h : hints) {
            h.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (title == null || show) {
            if (title == null && !show) {
                // No title to hang the toggle on: keep hints visible.
                for (View h : hints) {
                    h.setVisibility(View.VISIBLE);
                }
            }
            return;
        }
        final Context c = title.getContext();
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_info, 0);
        title.setCompoundDrawablePadding(dp(c, 6));
        android.graphics.drawable.Drawable[] d = title.getCompoundDrawablesRelative();
        if (d[2] != null) {
            d[2].mutate().setTint(ContextCompat.getColor(c, R.color.text_hint));
            int s = dp(c, 18);
            d[2].setBounds(0, 0, s, s);
            title.setCompoundDrawablesRelative(d[0], d[1], d[2], d[3]);
        }
        title.setContentDescription(title.getText() + " — " + c.getString(R.string.ui_show_help));
        title.setOnClickListener(v -> {
            boolean visible = hints.get(0).getVisibility() == View.VISIBLE;
            for (View h : hints) {
                h.setVisibility(visible ? View.GONE : View.VISIBLE);
            }
        });
    }

    public static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** A small bold section label added in code. */
    public static TextView sectionLabel(Context c, int textRes) {
        TextView t = new TextView(c);
        t.setText(textRes);
        t.setTextSize(13);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(ContextCompat.getColor(c, R.color.text_secondary));
        t.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return t;
    }

    private static TextView findTextView(View v, String text) {
        if (v instanceof TextView && !(v instanceof android.widget.Button)
                && text.contentEquals(((TextView) v).getText())) {
            return (TextView) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = findTextView(g.getChildAt(i), text);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    /**
     * Moves the views from the label {@code firstRes} up to (not
     * including) the view {@code untilId} (0 = to the end of that
     * container) into a new collapsible group with the header
     * {@code headerRes}. Used for "advanced" option groups. Views keep
     * their ids, so the screen's code is unaffected. Call BEFORE
     * {@link #foldHints(Activity)}.
     */
    public static void groupCollapsible(Activity a, int firstRes, int untilId, int headerRes,
                                        String key, boolean defaultOpen) {
        View root = a.findViewById(android.R.id.content);
        TextView first = findTextView(root, a.getString(firstRes));
        if (first == null || !(first.getParent() instanceof LinearLayout)) {
            return;
        }
        LinearLayout parent = (LinearLayout) first.getParent();
        int start = parent.indexOfChild(first);
        int end = parent.getChildCount();
        if (untilId != 0) {
            View until = parent.findViewById(untilId);
            if (until != null && until.getParent() == parent) {
                end = parent.indexOfChild(until);
            }
        }
        if (end <= start) {
            return;
        }
        List<View> moved = new ArrayList<>();
        for (int i = start; i < end; i++) {
            moved.add(parent.getChildAt(i));
        }
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        for (View v : moved) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            parent.removeView(v);
            body.addView(v, lp);
        }
        TextView header = new TextView(a);
        header.setText(headerRes);
        header.setTextSize(15);
        header.setTypeface(header.getTypeface(), Typeface.BOLD);
        header.setTextColor(ContextCompat.getColor(a, R.color.text_primary));
        header.setMinHeight(dp(a, 40));
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setBackgroundResource(R.drawable.bg_input);
        header.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(a, 12);
        parent.addView(header, start, hlp);
        parent.addView(body, start + 1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        collapsible(header, body, key, defaultOpen);
    }

    /**
     * Makes a whole card collapsible by its title label: everything
     * after the title inside the card is folded (closed by default).
     */
    public static void collapseCard(Activity a, int titleRes, String key, boolean defaultOpen) {
        View root = a.findViewById(android.R.id.content);
        TextView title = findTextView(root, a.getString(titleRes));
        if (title == null || !(title.getParent() instanceof LinearLayout)) {
            return;
        }
        LinearLayout parent = (LinearLayout) title.getParent();
        int start = parent.indexOfChild(title) + 1;
        if (start >= parent.getChildCount()) {
            return;
        }
        List<View> moved = new ArrayList<>();
        for (int i = start; i < parent.getChildCount(); i++) {
            moved.add(parent.getChildAt(i));
        }
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        for (View v : moved) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            parent.removeView(v);
            body.addView(v, lp);
        }
        parent.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        title.setTag("ctitle"); // not a hint title any more
        title.setMinHeight(dp(a, 36));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
        collapsible(title, body, key, defaultOpen);
    }
}
