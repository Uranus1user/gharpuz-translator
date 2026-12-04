package com.example.gharpuztranslator;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.SwitchCompat;

import java.io.File;

/**
 * Settings (v1.0): regrouped into General, Translation, Appearance,
 * Background jobs, Storage and About. Every group is collapsible (state
 * remembered), choices are dropdowns, explanations follow the
 * "always show explanations" switch, and the Telegram channel button
 * carries an animated watermelon ({@link MelonView}).
 */
public class SettingsActivity extends AppCompatActivity {

    private static final String TELEGRAM_URL = "https://t.me/Gharpu_z";
    private static final String[] THEMES = {"dark", "light", "system"};
    private static final int[] STYLE_DESCS = {
            R.string.desc_gguf_style_standard, R.string.desc_gguf_style_simple,
            R.string.desc_gguf_style_strict, R.string.desc_gguf_style_fewshot,
            R.string.desc_gguf_style_context};

    private TextView tvStorageSize;
    private View btnDeleteAllModels;
    private TextView tvGgufStyleDesc;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tvStorageSize = findViewById(R.id.tvStorageSize);
        btnDeleteAllModels = findViewById(R.id.btnDeleteAllModels);
        tvGgufStyleDesc = findViewById(R.id.tvGgufStyleDesc);

        UiKit.collapsible(findViewById(R.id.hdrGeneral), findViewById(R.id.bodyGeneral), "set_general", true);
        UiKit.collapsible(findViewById(R.id.hdrTranslation), findViewById(R.id.bodyTranslation), "set_translation", true);
        UiKit.collapsible(findViewById(R.id.hdrAppearance), findViewById(R.id.bodyAppearance), "set_appearance", false);
        UiKit.collapsible(findViewById(R.id.hdrJobs), findViewById(R.id.bodyJobs), "set_jobs", false);
        UiKit.collapsible(findViewById(R.id.hdrStorage), findViewById(R.id.bodyStorage), "set_storage", false);
        UiKit.collapsible(findViewById(R.id.hdrAbout), findViewById(R.id.bodyAbout), "set_about", true);

        setupGeneral();
        setupTranslation();
        setupAppearance();
        setupJobs();
        applyHintVisibility();
        ((TextView) findViewById(R.id.tvAboutVersion)).setText(
                getString(R.string.about_version_format, BuildConfig.VERSION_NAME));
        findViewById(R.id.cardTelegram).setOnClickListener(v -> openTelegram());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStorageUi();
    }

    // ------------------------------------------------------------ general

    private void setupGeneral() {
        UiKit.spinner(findViewById(R.id.spUserMode), new String[]{
                getString(R.string.mode_auto), getString(R.string.mode_manual)},
                AppPrefs.isAutoMode(this) ? 0 : 1, pos -> setUserMode(pos == 0));
        SwitchCompat hints = findViewById(R.id.switchShowHints);
        hints.setChecked(UiKit.hintsAlwaysShown(this));
        hints.setOnCheckedChangeListener((b, c) -> {
            AppPrefs.prefs(this).edit().putBoolean("show_hints", c).apply();
            applyHintVisibility();
        });
        findViewById(R.id.btnOpenTutorial).setOnClickListener(v ->
                startActivity(new Intent(this, TutorialActivity.class)));
        findViewById(R.id.btnResetHiddenMsgs).setOnClickListener(v -> {
            AppPrefs.resetHiddenMessages(this);
            toast(R.string.reset_msgs_done);
        });
    }

    /** Explanations in Settings follow the same switch as other screens. */
    private void applyHintVisibility() {
        boolean show = UiKit.hintsAlwaysShown(this);
        setTaggedVisibility((ViewGroup) findViewById(android.R.id.content), show);
    }

    private void setTaggedVisibility(ViewGroup g, boolean show) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if ("hint".equals(c.getTag())) {
                c.setVisibility(show ? View.VISIBLE : View.GONE);
            } else if (c instanceof ViewGroup) {
                setTaggedVisibility((ViewGroup) c, show);
            }
        }
    }

    private void setUserMode(boolean auto) {
        AppPrefs.setUserMode(this, auto ? AppPrefs.MODE_AUTO : AppPrefs.MODE_MANUAL);
        AppPrefs.setModeChosen(this, true);
        if (auto) {
            new Thread(() -> {
                DeviceScan.Result result = DeviceScan.scan(SettingsActivity.this);
                DeviceScan.applyRecommendation(SettingsActivity.this, result);
                final String text = DeviceScan.recommendationText(SettingsActivity.this, result);
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
                        setupTranslation();
                    }
                });
            }, "device-scan").start();
        }
    }

    // ------------------------------------------------------------ translation

    private void setupTranslation() {
        UiKit.spinner(findViewById(R.id.spDefEngine), new String[]{
                getString(R.string.engine_mlkit), getString(R.string.engine_gguf)},
                AppPrefs.engineIsGguf(this) ? 1 : 0, pos -> AppPrefs.setEngine(this, pos == 1));
        String[] names = LanguageList.displayNames();
        UiKit.spinner(findViewById(R.id.spSetDefSrc), names,
                Math.max(0, LanguageList.indexOf(AppPrefs.getSourceLang(this))),
                pos -> AppPrefs.setSourceLang(this, LanguageList.codeAt(pos)));
        UiKit.spinner(findViewById(R.id.spSetDefTgt), names,
                Math.max(0, LanguageList.indexOf(AppPrefs.getTargetLang(this))),
                pos -> AppPrefs.setTargetLang(this, LanguageList.codeAt(pos)));
        int style = AppPrefs.getGgufStyle(this);
        UiKit.spinner(findViewById(R.id.spGgufStyle), new String[]{
                getString(R.string.gguf_style_standard), getString(R.string.gguf_style_simple),
                getString(R.string.gguf_style_strict), getString(R.string.gguf_style_fewshot),
                getString(R.string.gguf_style_context)}, style, pos -> {
                    AppPrefs.setGgufStyle(this, pos);
                    tvGgufStyleDesc.setText(STYLE_DESCS[pos]);
                });
        tvGgufStyleDesc.setText(STYLE_DESCS[Math.max(0, Math.min(4, style))]);
    }

    // ------------------------------------------------------------ appearance

    private void setupAppearance() {
        String theme = AppPrefs.prefs(this).getString(AppPrefs.KEY_THEME, "dark");
        int tsel = 0;
        for (int i = 0; i < THEMES.length; i++) {
            if (THEMES[i].equals(theme)) {
                tsel = i;
            }
        }
        UiKit.spinner(findViewById(R.id.spTheme), new String[]{getString(R.string.theme_dark),
                getString(R.string.theme_light), getString(R.string.theme_system)}, tsel, pos -> {
                    AppPrefs.prefs(this).edit().putString(AppPrefs.KEY_THEME, THEMES[pos]).apply();
                    AppCompatDelegate.setDefaultNightMode(AppPrefs.themeModeForPref(THEMES[pos]));
                    recreate();
                });
        int[] accentNames = {R.string.accent_pink, R.string.accent_purple, R.string.accent_blue,
                R.string.accent_teal, R.string.accent_green, R.string.accent_orange,
                R.string.accent_red, R.string.accent_brown};
        String[] labels = new String[ThemeHelper.ACCENT_KEYS.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = "● " + getString(accentNames[Math.min(i, accentNames.length - 1)]);
        }
        Spinner spAccent = findViewById(R.id.spAccent);
        UiKit.spinner(spAccent, labels, ThemeHelper.accentIndex(this), pos -> {
            AppPrefs.prefs(this).edit()
                    .putString(AppPrefs.KEY_ACCENT, ThemeHelper.ACCENT_KEYS[pos]).apply();
            recreate();
        });
        SwitchCompat amoled = findViewById(R.id.switchAmoled);
        amoled.setChecked(ThemeHelper.isAmoled(this));
        amoled.setOnCheckedChangeListener((b, c) -> {
            if (c != ThemeHelper.isAmoled(this)) {
                AppPrefs.prefs(this).edit().putBoolean(AppPrefs.KEY_AMOLED, c).apply();
                recreate();
            }
        });
    }

    // ------------------------------------------------------------ jobs / storage

    private void setupJobs() {
        SwitchCompat notifs = findViewById(R.id.switchPipeNotifs);
        notifs.setChecked(AppPrefs.prefs(this).getBoolean(AppPrefs.KEY_PIPE_NOTIFS, true));
        notifs.setOnCheckedChangeListener((b, c) ->
                AppPrefs.prefs(this).edit().putBoolean(AppPrefs.KEY_PIPE_NOTIFS, c).apply());
        SwitchCompat keep = findViewById(R.id.switchKeepScreen);
        keep.setChecked(AppPrefs.prefs(this).getBoolean(AppPrefs.KEY_KEEP_SCREEN, true));
        keep.setOnCheckedChangeListener((b, c) ->
                AppPrefs.prefs(this).edit().putBoolean(AppPrefs.KEY_KEEP_SCREEN, c).apply());
        findViewById(R.id.btnOpenAttach).setOnClickListener(v ->
                startActivity(new Intent(this, AttachActivity.class)));
        btnDeleteAllModels.setOnClickListener(v -> confirmDeleteAllModels());
    }

    private long[] countModels() {
        File dir = new File(getFilesDir(), "models");
        long count = 0;
        long total = 0;
        for (WhisperModelCatalog.Model m : WhisperModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                count++;
                total += f.length();
            }
        }
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            File f = new File(dir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                count++;
                total += f.length();
            }
        }
        return new long[]{count, total};
    }

    private void updateStorageUi() {
        long[] c = countModels();
        tvStorageSize.setText(getString(R.string.storage_size_format, (int) c[0],
                AppPrefs.formatSize(c[1])));
        btnDeleteAllModels.setEnabled(c[0] > 0);
    }

    private void confirmDeleteAllModels() {
        if (PipelineState.INSTANCE.running || AllInOneState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        long[] c = countModels();
        if (c[0] == 0) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_all_title)
                .setMessage(getString(R.string.dialog_delete_all_msg, (int) c[0],
                        AppPrefs.formatSize(c[1])))
                .setPositiveButton(R.string.dialog_delete_yes, (d, w) -> {
                    AppPrefs.deleteAllDownloadedModels(this);
                    updateStorageUi();
                    toast(R.string.delete_all_done);
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    // ------------------------------------------------------------ about

    /** Opens the channel in Telegram when installed, else in a browser. */
    private void openTelegram() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_URL)));
        } catch (Exception e) {
            toast(R.string.err_no_browser);
        }
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }
}
