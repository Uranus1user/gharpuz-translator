package com.example.gharpuztranslator;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature-4 review screen (v1.1): lists the on-screen texts the OCR
 * found, with their translations, so the user can delete wrong
 * detections (watermarks, logos) and fix translated text before the
 * patches are burned. "Save and continue" writes the edited list
 * back to the patch file and returns RESULT_OK; leaving with Back
 * returns RESULT_CANCELED, which the caller treats as "continue
 * without patches".
 */
public class OnScreenReviewActivity extends AppCompatActivity {

    public static final String EXTRA_PATCH_PATH = "os_patch_path";

    private TextView tvOsCount;
    private ListView lvCues;
    private TextView tvEmpty;
    private MaterialButton btnSave;

    private File patchFile;
    private final List<HardsubCue> cues = new ArrayList<>();
    private CueAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_onscreen_review);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tvOsCount = findViewById(R.id.tvOsCount);
        lvCues = findViewById(R.id.lvCues);
        tvEmpty = findViewById(R.id.tvEmpty);
        btnSave = findViewById(R.id.btnSave);

        String path = getIntent() == null ? null
                : getIntent().getStringExtra(EXTRA_PATCH_PATH);
        if (path == null || path.isEmpty()) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        patchFile = new File(path);
        // The patch file is small (one line per cue); loading it
        // directly is fine. PatchCueStore.load never throws: a
        // missing/damaged file loads as an empty list.
        cues.addAll(PatchCueStore.load(patchFile));

        adapter = new CueAdapter(this, cues, new CueAdapter.OnCueAction() {
            @Override
            public void onEdit(int position) {
                showEditDialog(position);
            }

            @Override
            public void onDelete(int position) {
                if (position >= 0 && position < cues.size()) {
                    cues.remove(position);
                    adapter.notifyDataSetChanged();
                    updateCountUi();
                }
            }
        });
        lvCues.setAdapter(adapter);
        updateCountUi();

        btnSave.setOnClickListener(v -> saveAndFinish());
    }

    private void updateCountUi() {
        tvOsCount.setText(getString(R.string.os_review_count_format, cues.size()));
        tvEmpty.setVisibility(cues.isEmpty() ? View.VISIBLE : View.GONE);
        lvCues.setVisibility(cues.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showEditDialog(final int position) {
        if (position < 0 || position >= cues.size()) {
            return;
        }
        final HardsubCue cue = cues.get(position);
        final EditText input = new EditText(this);
        input.setText(cue.displayText());
        input.setSelection(input.getText() == null ? 0 : input.getText().length());
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        new AlertDialog.Builder(this)
                .setTitle(R.string.os_edit_title)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String text = input.getText() == null
                            ? "" : input.getText().toString().trim();
                    cue.translatedText = text;
                    adapter.notifyDataSetChanged();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void saveAndFinish() {
        try {
            PatchCueStore.save(patchFile, cues);
        } catch (IOException e) {
            Toast.makeText(this, R.string.os_err_save, Toast.LENGTH_SHORT).show();
            return;
        }
        setResult(RESULT_OK);
        finish();
    }

    /** List adapter for the review rows (static: no Activity leak). */
    private static class CueAdapter extends BaseAdapter {

        interface OnCueAction {
            void onEdit(int position);

            void onDelete(int position);
        }

        private static class ViewHolder {
            TextView tvCueTime;
            TextView tvCueOriginal;
            TextView tvCueTranslated;
            MaterialButton btnEdit;
            MaterialButton btnDelete;
        }

        private final Context context;
        private final List<HardsubCue> cues;
        private final OnCueAction action;

        CueAdapter(Context context, List<HardsubCue> cues, OnCueAction action) {
            this.context = context;
            this.cues = cues;
            this.action = action;
        }

        @Override
        public int getCount() {
            return cues.size();
        }

        @Override
        public Object getItem(int position) {
            return cues.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(final int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = LayoutInflater.from(context)
                        .inflate(R.layout.item_onscreen_cue, parent, false);
                holder = new ViewHolder();
                holder.tvCueTime = convertView.findViewById(R.id.tvCueTime);
                holder.tvCueOriginal = convertView.findViewById(R.id.tvCueOriginal);
                holder.tvCueTranslated = convertView.findViewById(R.id.tvCueTranslated);
                holder.btnEdit = convertView.findViewById(R.id.btnEdit);
                holder.btnDelete = convertView.findViewById(R.id.btnDelete);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }
            HardsubCue cue = cues.get(position);
            holder.tvCueTime.setText(SrtWriter.formatShort(cue.startMs)
                    + " → " + SrtWriter.formatShort(cue.endMs));
            holder.tvCueOriginal.setText(cue.text == null ? "" : cue.text);
            holder.tvCueTranslated.setText(cue.displayText());
            holder.btnEdit.setOnClickListener(v -> action.onEdit(position));
            holder.btnDelete.setOnClickListener(v -> action.onDelete(position));
            return convertView;
        }
    }
}
