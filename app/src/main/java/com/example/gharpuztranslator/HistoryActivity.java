package com.example.gharpuztranslator;

import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Translation history (v5, new): past SRT translations and video
 * pipelines, newest first. Tap an entry for details; delete one entry
 * or clear everything (with confirmation).
 */
public class HistoryActivity extends AppCompatActivity {

    private LinearLayout containerHistory;
    private TextView tvHistoryEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        containerHistory = findViewById(R.id.containerHistory);
        tvHistoryEmpty = findViewById(R.id.tvHistoryEmpty);
        findViewById(R.id.btnClearHistory).setOnClickListener(v -> confirmClearAll());
        rebuildRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuildRows();
    }

    private void rebuildRows() {
        containerHistory.removeAllViews();
        List<HistoryStore.Entry> entries = HistoryStore.list(this);
        tvHistoryEmpty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        findViewById(R.id.btnClearHistory).setEnabled(!entries.isEmpty());
        for (final HistoryStore.Entry entry : entries) {
            containerHistory.addView(buildRow(entry));
        }
    }

    private View buildRow(final HistoryStore.Entry entry) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(6);
        row.setLayoutParams(rowParams);
        // v6: theme-driven surface so AMOLED true black applies here too.
        row.setBackgroundColor(ThemeHelper.resolveColor(this, R.attr.gharpuzSurface));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(textsParams);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(entry.title.isEmpty()
                ? getString(R.string.nav_translate) : entry.title);
        tvTitle.setTextColor(getColor(R.color.text_primary));
        tvTitle.setTextSize(15);
        tvTitle.setTypeface(tvTitle.getTypeface(), android.graphics.Typeface.BOLD);
        texts.addView(tvTitle);

        TextView tvMeta = new TextView(this);
        String kind = HistoryStore.KIND_PIPELINE.equals(entry.kind)
                ? getString(R.string.history_kind_pipeline)
                : getString(R.string.history_kind_translate);
        tvMeta.setText(getString(R.string.history_meta_format,
                kind, entry.cueCount, formatDate(entry.timestampMs)));
        tvMeta.setTextColor(getColor(R.color.text_hint));
        tvMeta.setTextSize(12);
        texts.addView(tvMeta);

        row.addView(texts);

        MaterialButton btnDelete = new MaterialButton(this);
        btnDelete.setCornerRadius(dp(12));
        btnDelete.setTextSize(13);
        btnDelete.setText(R.string.btn_delete_short);
        btnDelete.setOnClickListener(v -> {
            HistoryStore.delete(this, entry.id);
            rebuildRows();
            Toast.makeText(this, R.string.history_item_deleted, Toast.LENGTH_SHORT).show();
        });
        row.addView(btnDelete);

        row.setOnClickListener(v -> onEntryTap(entry));
        return row;
    }

    /** v7: tap opens the subtitle in the editor when the app still has
     * its internal copy; otherwise it shows the details dialog. */
    private void onEntryTap(HistoryStore.Entry entry) {
        if (entry.outName != null && !entry.outName.isEmpty()) {
            File srtFile = new File(new File(getFilesDir(), "subtitles"), entry.outName);
            if (srtFile.exists()) {
                Intent intent = new Intent(this, SubtitleEditorActivity.class);
                intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_PATH,
                        srtFile.getAbsolutePath());
                intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_NAME, entry.outName);
                startActivity(intent);
                return;
            }
            Toast.makeText(this, R.string.err_history_file_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        showDetails(entry);
    }

    private void showDetails(HistoryStore.Entry entry) {
        String kind = HistoryStore.KIND_PIPELINE.equals(entry.kind)
                ? getString(R.string.history_kind_pipeline)
                : getString(R.string.history_kind_translate);
        String direction = LanguageList.displayName(entry.sourceLang)
                + " → " + LanguageList.displayName(entry.targetLang);
        String detail = getString(R.string.hist_label_kind) + " " + kind + "\n"
                + getString(R.string.hist_label_file) + " " + entry.title + "\n"
                + getString(R.string.hist_label_engine) + " " + entry.engine + "\n"
                + getString(R.string.hist_label_dir) + " " + direction + "\n"
                + getString(R.string.hist_label_cues) + " " + entry.cueCount + "\n"
                + getString(R.string.hist_label_duration) + " " + formatDuration(entry.durationSec) + "\n"
                + getString(R.string.hist_label_date) + " " + formatDate(entry.timestampMs);
        new AlertDialog.Builder(this)
                .setTitle(R.string.history_detail_title)
                .setMessage(detail)
                .setPositiveButton(R.string.dialog_cancel, null)
                .show();
    }

    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_clear_history_title)
                .setMessage(R.string.dialog_clear_history_msg)
                .setPositiveButton(R.string.dialog_delete_yes, (dialog, which) -> {
                    HistoryStore.clear(this);
                    rebuildRows();
                    Toast.makeText(this, R.string.history_deleted_msg,
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private String formatDate(long timestampMs) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(new Date(timestampMs));
    }

    private String formatDuration(long seconds) {
        if (seconds < 60) {
            return getString(R.string.dur_seconds, (int) seconds);
        }
        if (seconds < 3600) {
            return getString(R.string.dur_minutes, (int) (seconds / 60));
        }
        return getString(R.string.dur_hours_minutes,
                (int) (seconds / 3600), (int) ((seconds % 3600) / 60));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
