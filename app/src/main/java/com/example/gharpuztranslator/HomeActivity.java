package com.example.gharpuztranslator;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Home (v1.0): grouped sections — video tools (incl. the new subtitle
 * editor entry), text / photo translation, and a compact grid for
 * models, history, settings and the tutorial. All cards come from one
 * template, so the screen stays consistent and tidy.
 */
public class HomeActivity extends AppCompatActivity {

    private TextView tvHomeStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        // First run: show the mode choice once before Home.
        if (!AppPrefs.isModeChosen(this)) {
            startActivity(new Intent(this, FirstRunActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_home);
        tvHomeStatus = findViewById(R.id.tvHomeStatus);
        ((TextView) findViewById(R.id.tvHomeVersion)).setText(
                getString(R.string.about_version_format, BuildConfig.VERSION_NAME));

        LinearLayout video = findViewById(R.id.sectionVideo);
        card(video, R.drawable.ic_translate, R.string.v11_home_aio_title,
                R.string.v11_home_aio_desc, 0, v -> open(AllInOneActivity.class));
        card(video, R.drawable.ic_subtitles, R.string.home_card_editor,
                R.string.home_card_editor_desc, 0, v -> showEditorChooser());
        card(video, R.drawable.ic_video, R.string.home_card_pipeline,
                R.string.home_card_pipeline_desc, 0, v -> open(PipelineActivity.class));
        card(video, R.drawable.ic_text, R.string.home_card_translate,
                R.string.home_card_translate_desc, 0, v -> open(TranslateActivity.class));
        card(video, R.drawable.ic_image, R.string.v11_btn_hardsub,
                R.string.home_card_hardsub_desc, 0, v -> open(HardsubActivity.class));

        LinearLayout tr = findViewById(R.id.sectionTranslate);
        card(tr, R.drawable.ic_camera, R.string.home_card_photo,
                R.string.home_card_photo_desc, 0, v -> open(PhotoTranslateActivity.class));
        card(tr, R.drawable.ic_translate, R.string.home_card_text,
                R.string.home_card_text_desc, 0, v -> open(TextTranslateActivity.class));

        LinearLayout row1 = findViewById(R.id.toolsRow1);
        LinearLayout row2 = findViewById(R.id.toolsRow2);
        tile(row1, R.drawable.ic_download, R.string.home_card_models, v -> open(ModelsActivity.class));
        tile(row1, R.drawable.ic_history, R.string.home_card_history, v -> open(HistoryActivity.class));
        tile(row2, R.drawable.ic_settings, R.string.home_card_settings, v -> open(SettingsActivity.class));
        tile(row2, R.drawable.ic_help, R.string.home_card_tutorial, v -> open(TutorialActivity.class));
        askNotificationsOnce();
    }

    /**
     * v1.0: Android 13+ needs POST_NOTIFICATIONS for the progress
     * notifications of the background jobs (some screens never asked).
     * Asked once from Home; screens that need it ask again themselves.
     */
    private void askNotificationsOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (AppPrefs.prefs(this).getBoolean("asked_notifs_v10", false)) {
            return;
        }
        AppPrefs.prefs(this).edit().putBoolean("asked_notifs_v10", true).apply();
        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 901);
    }

    private void card(LinearLayout parent, int icon, int title, int desc, int badge,
                      View.OnClickListener l) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_home_card, parent, false);
        ((ImageView) v.findViewById(R.id.cardIcon)).setImageResource(icon);
        ((TextView) v.findViewById(R.id.cardTitle)).setText(title);
        ((TextView) v.findViewById(R.id.cardDesc)).setText(desc);
        if (badge != 0) {
            TextView b = v.findViewById(R.id.cardBadge);
            b.setText(badge);
            b.setVisibility(View.VISIBLE);
        }
        v.setContentDescription(getString(title));
        v.setOnClickListener(l);
        parent.addView(v);
    }

    private void tile(LinearLayout parent, int icon, int title, View.OnClickListener l) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_home_tile, parent, false);
        ((ImageView) v.findViewById(R.id.cardIcon)).setImageResource(icon);
        ((TextView) v.findViewById(R.id.cardTitle)).setText(title);
        v.setContentDescription(getString(title));
        v.setOnClickListener(l);
        parent.addView(v);
    }

    private void open(Class<?> cls) {
        startActivity(new Intent(this, cls));
    }

    /** Subtitle editor entry: how does the user want to start? */
    private void showEditorChooser() {
        final String[] modes = {
                TimelineEditorActivity.START_VIDEO_AND_SUB,
                TimelineEditorActivity.START_VIDEO_NEW,
                TimelineEditorActivity.START_SUB_ONLY,
                null};
        String[] labels = {
                getString(R.string.home_editor_video_sub),
                getString(R.string.home_editor_video_new),
                getString(R.string.home_editor_sub_only),
                getString(R.string.home_editor_continue)};
        new AlertDialog.Builder(this)
                .setTitle(R.string.home_card_editor)
                .setItems(labels, (d, which) -> {
                    Intent i = new Intent(this, TimelineEditorActivity.class);
                    if (modes[which] != null) {
                        i.putExtra(TimelineEditorActivity.EXTRA_START_MODE, modes[which]);
                    }
                    startActivity(i);
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tvHomeStatus != null) {
            updateStatus();
        }
    }

    private void updateStatus() {
        String engine = getString(AppPrefs.engineIsGguf(this)
                ? R.string.engine_gguf : R.string.engine_mlkit);
        int models = AppPrefs.countDownloadedModels(this);
        int history = HistoryStore.count(this);
        tvHomeStatus.setText(getString(R.string.home_status_format, engine, models, history));
    }
}
