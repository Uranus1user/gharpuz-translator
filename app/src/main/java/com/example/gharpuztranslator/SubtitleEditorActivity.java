package com.example.gharpuztranslator;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Subtitle editor (v7): a timed list of cues from an SRT file; tap a
 * cue to edit its text and start/end times; Save writes the SRT back
 * to the same file. No video player — text only.
 */
public class SubtitleEditorActivity extends AppCompatActivity {

    /** SAF document Uri of the SRT file to edit (as a String). */
    public static final String EXTRA_SRT_URI = "srt_uri";
    /** Absolute path of the SRT file to edit (alternative to the Uri). */
    public static final String EXTRA_SRT_PATH = "srt_path";
    public static final String EXTRA_SRT_NAME = "srt_name";

    private static final Pattern TIME_LINE = Pattern.compile(
            "^(\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{1,3})\\s*-->\\s*(\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{1,3})(.*)$");

    private RecyclerView rvCues;
    private TextView tvEmpty;
    private final List<SrtCue> cues = new ArrayList<>();
    private CueAdapter adapter;
    private Uri srtUri;
    private File srtFile;
    private String srtName = "";
    private boolean dirty = false;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_editor);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> onBackPressed());
        findViewById(R.id.btnEditorSave).setOnClickListener(v -> saveFile());
        findViewById(R.id.btnEditorShare).setOnClickListener(v -> shareFile());
        rvCues = findViewById(R.id.rvEditorCues);
        tvEmpty = findViewById(R.id.tvEditorEmpty);
        rvCues.setLayoutManager(new LinearLayoutManager(this));
        adapter = new CueAdapter();
        rvCues.setAdapter(adapter);

        Intent intent = getIntent();
        if (intent != null) {
            String uriStr = intent.getStringExtra(EXTRA_SRT_URI);
            if (uriStr != null && !uriStr.isEmpty()) {
                srtUri = Uri.parse(uriStr);
            }
            String path = intent.getStringExtra(EXTRA_SRT_PATH);
            if (path != null && !path.isEmpty()) {
                srtFile = new File(path);
            }
            String name = intent.getStringExtra(EXTRA_SRT_NAME);
            if (name != null) {
                srtName = name;
            }
        }
        loadFile();
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!dirty) {
            super.onBackPressed();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.editor_save)
                .setMessage(R.string.editor_unsaved_msg)
                .setPositiveButton(R.string.editor_save,
                        (dialog, which) -> {
                            saveFile();
                            finish();
                        })
                .setNegativeButton(R.string.editor_discard,
                        (dialog, which) -> finish())
                .setNeutralButton(R.string.dialog_cancel, null)
                .show();
    }

    private void loadFile() {
        ioExecutor.execute(() -> {
            byte[] bytes = null;
            try {
                if (srtUri != null) {
                    try (InputStream in = getContentResolver().openInputStream(srtUri)) {
                        if (in != null) {
                            bytes = readAll(in);
                        }
                    }
                } else if (srtFile != null) {
                    try (InputStream in = new FileInputStream(srtFile)) {
                        bytes = readAll(in);
                    }
                }
            } catch (IOException ignored) {
                // bytes stays null -> error toast below.
            }
            final List<SrtCue> parsed = bytes != null
                    ? SrtParser.parse(decodeBytes(bytes)) : null;
            runOnUiThread(() -> {
                if (parsed == null || parsed.isEmpty()) {
                    tvEmpty.setVisibility(View.VISIBLE);
                    if (parsed == null) {
                        toast(R.string.err_read_file);
                    } else {
                        toast(R.string.editor_empty);
                    }
                    return;
                }
                cues.clear();
                cues.addAll(parsed);
                adapter.notifyDataSetChanged();
                tvEmpty.setVisibility(View.GONE);
            });
        });
    }

    private byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            baos.write(buffer, 0, read);
        }
        return baos.toByteArray();
    }

    private String decodeBytes(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2
                && (((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE)
                || ((bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF))) {
            return new String(bytes, StandardCharsets.UTF_16);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("windows-1256"));
        }
    }

    private void saveFile() {
        if (cues.isEmpty()) {
            return;
        }
        final String output = SrtParser.serialize(cues);
        ioExecutor.execute(() -> {
            boolean ok = false;
            try {
                if (srtUri != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(srtUri, "wt")) {
                        if (out != null) {
                            out.write(output.getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            ok = true;
                        }
                    }
                } else if (srtFile != null) {
                    try (FileOutputStream out = new FileOutputStream(srtFile)) {
                        out.write(output.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        ok = true;
                    }
                }
            } catch (IOException ignored) {
                ok = false;
            }
            final boolean success = ok;
            runOnUiThread(() -> {
                if (success) {
                    dirty = false;
                    toast(R.string.editor_saved);
                } else {
                    toast(R.string.editor_save_failed);
                }
            });
        });
    }

    private void shareFile() {
        Uri shareUri = null;
        if (srtUri != null) {
            shareUri = srtUri;
        } else if (srtFile != null && srtFile.exists()) {
            shareUri = FileProvider.getUriForFile(this,
                    "com.example.gharpuztranslator.fileprovider", srtFile);
        }
        if (shareUri == null) {
            toast(R.string.err_share_failed);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, shareUri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share_chooser_title)));
        } catch (Exception e) {
            toast(R.string.err_share_failed);
        }
    }

    /** Edit one cue: its text and its start/end times. */
    private void editCue(final int position) {
        final SrtCue cue = cues.get(position);
        Matcher m = TIME_LINE.matcher(cue.timestampLine == null ? "" : cue.timestampLine);
        final String start = m.matches() ? m.group(1) : "";
        final String end = m.matches() ? m.group(2) : "";
        final String suffix = m.matches() ? m.group(3) : "";

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        layout.setPadding(pad, pad, pad, pad);

        final EditText etStart = new EditText(this);
        etStart.setHint(R.string.editor_time_start);
        etStart.setText(start);
        etStart.setInputType(InputType.TYPE_CLASS_TEXT);
        layout.addView(etStart);

        final EditText etEnd = new EditText(this);
        etEnd.setHint(R.string.editor_time_end);
        etEnd.setText(end);
        etEnd.setInputType(InputType.TYPE_CLASS_TEXT);
        layout.addView(etEnd);

        final EditText etText = new EditText(this);
        etText.setHint(R.string.editor_text);
        etText.setText(String.join("\n", cue.textLines));
        etText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etText.setMinLines(3);
        layout.addView(etText);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.editor_edit_title)
                .setView(layout)
                .setPositiveButton(R.string.dialog_ok, null)
                .setNegativeButton(R.string.dialog_cancel, null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String newStart = etStart.getText() == null
                        ? "" : etStart.getText().toString().trim();
                String newEnd = etEnd.getText() == null
                        ? "" : etEnd.getText().toString().trim();
                if (!isValidTime(newStart) || !isValidTime(newEnd)) {
                    toast(R.string.err_editor_time);
                    return;
                }
                cue.timestampLine = normalizeTime(newStart) + " --> "
                        + normalizeTime(newEnd) + suffix;
                String text = etText.getText() == null ? "" : etText.getText().toString();
                cue.textLines.clear();
                for (String line : text.split("\n")) {
                    cue.textLines.add(line);
                }
                // A cue must keep at least one (possibly empty) line.
                if (cue.textLines.isEmpty()) {
                    cue.textLines.add("");
                }
                cue.translatedLines.clear();
                dirty = true;
                adapter.notifyItemChanged(position);
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    private static boolean isValidTime(String time) {
        if (time == null) {
            return false;
        }
        Matcher m = Pattern.compile(
                "^(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})$").matcher(time.trim());
        if (!m.matches()) {
            return false;
        }
        try {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            int sec = Integer.parseInt(m.group(3));
            int ms = Integer.parseInt(m.group(4));
            return h <= 99 && min <= 59 && sec <= 59 && ms <= 999;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** "00:01:02.5" -> "00:01:02,500" (SRT uses a comma, 3-digit ms). */
    private static String normalizeTime(String time) {
        String t = time.trim().replace('.', ',');
        int comma = t.indexOf(',');
        String ms = t.substring(comma + 1);
        while (ms.length() < 3) {
            ms += "0";
        }
        return t.substring(0, comma + 1) + ms;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private class CueAdapter extends RecyclerView.Adapter<CueAdapter.CueViewHolder> {

        @Override
        public CueViewHolder onCreateViewHolder(android.view.ViewGroup parent, int viewType) {
            android.view.View view = getLayoutInflater().inflate(
                    R.layout.item_editor_cue, parent, false);
            return new CueViewHolder(view);
        }

        @Override
        public void onBindViewHolder(CueViewHolder holder, int position) {
            SrtCue cue = cues.get(position);
            holder.tvMeta.setText(getString(R.string.editor_cue_meta,
                    position + 1, cue.timestampLine == null ? "" : cue.timestampLine));
            holder.tvText.setText(String.join("\n", cue.textLines));
            holder.itemView.setOnClickListener(v -> editCue(holder.getAdapterPosition()));
        }

        @Override
        public int getItemCount() {
            return cues.size();
        }

        class CueViewHolder extends RecyclerView.ViewHolder {
            final TextView tvMeta;
            final TextView tvText;

            CueViewHolder(android.view.View itemView) {
                super(itemView);
                tvMeta = itemView.findViewById(R.id.tvCueMeta);
                tvText = itemView.findViewById(R.id.tvCueText);
            }
        }
    }
}
