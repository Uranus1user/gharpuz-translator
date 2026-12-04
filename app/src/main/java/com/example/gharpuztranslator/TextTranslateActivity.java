package com.example.gharpuztranslator;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.gms.tasks.Tasks;
import com.google.android.material.button.MaterialButton;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Free-text translation (v1.0 rewrite) for texts of ANY length.
 *
 * The text is split by {@link TextChunker} into line / sentence pieces
 * within the engine's comfortable size (ML Kit ~900 chars, GGUF ~350),
 * translated one after another on a background thread, and put back
 * together in the original order and layout. Progress is the share of
 * characters already translated (with ETA), the partial result is shown
 * while it runs, Cancel keeps what is done, and nothing heavy runs on
 * the main thread (no ANR) or is held twice in memory.
 */
public class TextTranslateActivity extends AppCompatActivity {

    private static final int REQ_OPEN_TXT = 5001;
    private static final int HISTORY_MAX = 20;
    private static final int HISTORY_TEXT_CAP = 4000;
    private static final int CHUNK_MLKIT = 900;
    private static final int CHUNK_GGUF = 350;
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;

    private Spinner spSrcLang;
    private Spinner spTgtLang;
    private Spinner spEngine;
    private TextView txtDetected;
    private TextView tvNoGguf;
    private EditText edtInput;
    private TextView txtCharCount;
    private MaterialButton btnTranslate;
    private MaterialButton btnCancel;
    private ProgressBar progressBar;
    private TextView txtStatus;
    private View outputCard;
    private TextView txtOutput;
    private TextView txtHistoryEmpty;
    private LinearLayout historyContainer;
    private View btnClearHistory;

    private boolean srcAuto = true;
    private String srcLang = "en";
    private String tgtLang = "fa";
    private String lastDetected;
    private int translateMode = PipelineService.TRANSLATE_MLKIT;
    private final List<GgufModelCatalog.Model> ggufModels = new ArrayList<>();
    private String selectedGgufDownloaded;
    private File customGgufFile;
    private volatile boolean running = false;
    private volatile boolean cancelFlag = false;
    private boolean destroyed = false;
    private String lastResult = "";
    private final List<String[]> history = new ArrayList<>(); // {source, result, src, tgt}
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_text_translate);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        spSrcLang = findViewById(R.id.spSrcLang);
        spTgtLang = findViewById(R.id.spTgtLang);
        spEngine = findViewById(R.id.spEngine);
        txtDetected = findViewById(R.id.txtDetected);
        tvNoGguf = findViewById(R.id.tvNoGguf);
        edtInput = findViewById(R.id.edtInput);
        txtCharCount = findViewById(R.id.txtCharCount);
        btnTranslate = findViewById(R.id.btnTranslate);
        btnCancel = findViewById(R.id.btnCancel);
        progressBar = findViewById(R.id.progressBar);
        txtStatus = findViewById(R.id.txtStatus);
        outputCard = findViewById(R.id.outputCard);
        txtOutput = findViewById(R.id.txtOutput);
        txtHistoryEmpty = findViewById(R.id.txtHistoryEmpty);
        historyContainer = findViewById(R.id.historyContainer);
        btnClearHistory = findViewById(R.id.btnClearHistory);
        UiKit.collapsible(findViewById(R.id.hdrHistory), findViewById(R.id.bodyHistory),
                "tx_history", false);

        loadPrefs();
        setupLanguageSpinners();
        wireButtons();
        loadHistory();
        updateHistoryUi();
        updateCharCount();
        updateRunningUi();

        // Text shared to the app ("Share → Gharpuz") is accepted too.
        Intent in = getIntent();
        if (in != null && Intent.ACTION_SEND.equals(in.getAction())) {
            String shared = in.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null) {
                edtInput.setText(shared);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        selectedGgufDownloaded = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, null);
        setupEngineSpinner();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        cancelFlag = true;
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_TXT && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            openTextFile(data.getData());
        }
    }

    // ------------------------------------------------------------ prefs / spinners

    private void loadPrefs() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        srcAuto = prefs.getBoolean(AppPrefs.KEY_TX_SRC_AUTO, true);
        String src = prefs.getString(AppPrefs.KEY_TX_SRC_LANG, "en");
        srcLang = LanguageList.isSupported(src) ? src : "en";
        String tgt = prefs.getString(AppPrefs.KEY_TX_TGT_LANG, AppPrefs.getTargetLang(this));
        tgtLang = LanguageList.isSupported(tgt) ? tgt : "fa";
        translateMode = prefs.getInt(AppPrefs.KEY_TX_TRANSLATE_MODE, PipelineService.TRANSLATE_MLKIT);
        if (translateMode != PipelineService.TRANSLATE_GGUF
                && translateMode != PipelineService.TRANSLATE_GGUF_CUSTOM) {
            translateMode = PipelineService.TRANSLATE_MLKIT;
        }
    }

    private void savePrefs() {
        AppPrefs.prefs(this).edit()
                .putBoolean(AppPrefs.KEY_TX_SRC_AUTO, srcAuto)
                .putString(AppPrefs.KEY_TX_SRC_LANG, srcLang)
                .putString(AppPrefs.KEY_TX_TGT_LANG, tgtLang)
                .putInt(AppPrefs.KEY_TX_TRANSLATE_MODE, translateMode)
                .apply();
    }

    private void setupLanguageSpinners() {
        String[] names = LanguageList.displayNames();
        String[] srcLabels = new String[names.length + 1];
        srcLabels[0] = getString(R.string.lang_auto);
        System.arraycopy(names, 0, srcLabels, 1, names.length);
        UiKit.spinner(spSrcLang, srcLabels, srcAuto ? 0 : LanguageList.indexOf(srcLang) + 1, pos -> {
            srcAuto = pos == 0;
            if (!srcAuto) {
                srcLang = LanguageList.codeAt(pos - 1);
            }
            txtDetected.setVisibility(View.GONE);
            savePrefs();
        });
        UiKit.spinner(spTgtLang, names, Math.max(0, LanguageList.indexOf(tgtLang)), pos -> {
            tgtLang = LanguageList.codeAt(pos);
            savePrefs();
        });
    }

    private void setupEngineSpinner() {
        ggufModels.clear();
        File dir = new File(getFilesDir(), "models");
        for (GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File f = new File(dir, model.fileName);
            if (f.exists() && f.length() == model.sizeBytes) {
                ggufModels.add(model);
            }
        }
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.engine_mlkit));
        int sel = 0;
        for (int i = 0; i < ggufModels.size(); i++) {
            labels.add(getString(R.string.ph_engine_gguf_item, ggufModels.get(i).displayName));
            if (translateMode == PipelineService.TRANSLATE_GGUF
                    && ggufModels.get(i).fileName.equals(selectedGgufDownloaded)) {
                sel = i + 1;
            }
        }
        if (customGgufFile != null) {
            labels.add(getString(R.string.pipe_tr_opt_custom));
            if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
                sel = labels.size() - 1;
            }
        }
        if (sel == 0) {
            translateMode = PipelineService.TRANSLATE_MLKIT;
        }
        UiKit.spinner(spEngine, labels.toArray(new String[0]), sel, pos -> {
            if (pos == 0) {
                translateMode = PipelineService.TRANSLATE_MLKIT;
            } else if (pos - 1 < ggufModels.size()) {
                translateMode = PipelineService.TRANSLATE_GGUF;
                selectedGgufDownloaded = ggufModels.get(pos - 1).fileName;
                AppPrefs.prefs(this).edit().putString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED,
                        selectedGgufDownloaded).apply();
            } else {
                translateMode = PipelineService.TRANSLATE_GGUF_CUSTOM;
            }
            savePrefs();
        });
        tvNoGguf.setVisibility(ggufModels.isEmpty() && customGgufFile == null
                ? View.VISIBLE : View.GONE);
    }

    private void wireButtons() {
        findViewById(R.id.btnSwap).setOnClickListener(v -> {
            String effectiveSrc = srcAuto ? (lastDetected != null ? lastDetected : srcLang) : srcLang;
            String newSrc = tgtLang;
            String newTgt = effectiveSrc.equals(newSrc) ? ("en".equals(newSrc) ? "fa" : "en")
                    : effectiveSrc;
            srcAuto = false;
            srcLang = newSrc;
            tgtLang = newTgt;
            savePrefs();
            setupLanguageSpinners();
            if (!lastResult.isEmpty()) {
                edtInput.setText(lastResult);
                outputCard.setVisibility(View.GONE);
                lastResult = "";
            }
        });
        edtInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateCharCount();
            }
        });
        findViewById(R.id.btnPaste).setOnClickListener(v -> pasteFromClipboard());
        findViewById(R.id.btnOpenFile).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/*");
            try {
                startActivityForResult(intent, REQ_OPEN_TXT);
            } catch (Exception e) {
                toast(R.string.err_read_file);
            }
        });
        findViewById(R.id.btnClear).setOnClickListener(v -> {
            edtInput.setText("");
            outputCard.setVisibility(View.GONE);
            lastResult = "";
            setStatus(null);
        });
        btnTranslate.setOnClickListener(v -> startTranslate(false));
        btnCancel.setOnClickListener(v -> {
            cancelFlag = true;
            setStatus(getString(R.string.ph_status_cancelling));
        });
        findViewById(R.id.btnCopy).setOnClickListener(v -> {
            if (!lastResult.isEmpty()) {
                copyText(lastResult);
                toast(R.string.ph_copied);
            }
        });
        findViewById(R.id.btnShare).setOnClickListener(v -> shareResult());
        findViewById(R.id.btnSaveTxt).setOnClickListener(v -> saveResult());
        btnClearHistory.setOnClickListener(v -> {
            history.clear();
            saveHistory();
            updateHistoryUi();
        });
    }

    private void updateCharCount() {
        int n = edtInput.getText() == null ? 0 : edtInput.getText().length();
        txtCharCount.setText(getString(R.string.tx_char_count, n));
    }

    private void pasteFromClipboard() {
        ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb == null || !cb.hasPrimaryClip() || cb.getPrimaryClip() == null
                || cb.getPrimaryClip().getItemCount() == 0) {
            toast(R.string.tx_clipboard_empty);
            return;
        }
        CharSequence text = cb.getPrimaryClip().getItemAt(0).coerceToText(this);
        if (text == null || text.length() == 0) {
            toast(R.string.tx_clipboard_empty);
            return;
        }
        edtInput.setText(text);
        edtInput.setSelection(edtInput.getText().length());
    }

    private void openTextFile(Uri uri) {
        setStatus(getString(R.string.ph_status_loading));
        executor.execute(() -> {
            String text = null;
            String error = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int r;
                    long total = 0;
                    while ((r = in.read(buf)) != -1) {
                        bos.write(buf, 0, r);
                        total += r;
                        if (total > MAX_FILE_BYTES) {
                            error = getString(R.string.tx_err_file_large);
                            break;
                        }
                    }
                    if (error == null) {
                        text = SubtitleIO.decode(bos.toByteArray());
                    }
                }
            } catch (Exception e) {
                error = getString(R.string.err_read_file);
            }
            final String t = text;
            final String err = error;
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                if (t == null) {
                    setStatus(err != null ? err : getString(R.string.err_read_file));
                    return;
                }
                setStatus(null);
                edtInput.setText(t);
            });
        });
    }

    // ------------------------------------------------------------ translate

    private void startTranslate(boolean modelsConfirmed) {
        if (running) {
            return;
        }
        final String text = edtInput.getText() == null ? "" : edtInput.getText().toString();
        if (text.trim().isEmpty()) {
            toast(R.string.tx_err_empty);
            return;
        }
        final String tgt = tgtLang;
        final boolean auto = srcAuto;
        final String manualSrc = srcLang;
        final int mode = translateMode;
        running = true;
        cancelFlag = false;
        updateRunningUi();
        progressBar.setIndeterminate(true);
        progressBar.setProgress(0);
        setStatus(getString(R.string.tx_status_preparing));
        executor.execute(() -> runTranslate(text, auto, manualSrc, tgt, mode, modelsConfirmed));
    }

    private void runTranslate(String text, boolean auto, String manualSrc, String tgt,
                              int mode, boolean modelsConfirmed) {
        try {
            String src = manualSrc;
            if (auto) {
                String detected = LangDetect.detect(text.length() > 4000
                        ? text.substring(0, 4000) : text);
                final String note;
                if (detected == null) {
                    src = manualSrc.equals(tgt) ? ("en".equals(tgt) ? "fa" : "en") : manualSrc;
                    note = getString(R.string.ph_detect_fallback, LanguageList.displayName(src));
                } else {
                    src = detected;
                    note = getString(R.string.ph_detected, LanguageList.displayName(src));
                }
                final String d = src;
                runOnUiThread(() -> {
                    if (!destroyed) {
                        lastDetected = d;
                        txtDetected.setText(note);
                        txtDetected.setVisibility(View.VISIBLE);
                    }
                });
            }
            if (src.equals(tgt)) {
                final String same = text;
                final String s = src;
                runOnUiThread(() -> {
                    if (!destroyed) {
                        showResult(same, same, s, tgt, false);
                        setStatus(getString(R.string.tx_same_lang));
                    }
                });
                return;
            }
            boolean gguf = mode != PipelineService.TRANSLATE_MLKIT;
            final List<TextChunker.Piece> pieces = TextChunker.split(text,
                    gguf ? CHUNK_GGUF : CHUNK_MLKIT);
            final long totalChars = Math.max(1, TextChunker.totalChars(pieces));
            final List<String> done = new ArrayList<>(pieces.size());
            final ProgressMeter meter = new ProgressMeter(1f);
            if (!gguf) {
                List<String> missing = missingModels(src, tgt);
                if (!missing.isEmpty() && !modelsConfirmed) {
                    runOnUiThread(() -> askDownload(missing));
                    return;
                }
                if (!translateMlKit(pieces, done, src, tgt, totalChars, meter, !missing.isEmpty())) {
                    return;
                }
            } else {
                File file = mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                        ? AppPrefs.getPipeGgufCustomFile(this)
                        : AppPrefs.getPipeGgufDownloadedFile(this);
                if (file == null) {
                    failUi(getString(mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                            ? R.string.err_pipe_gguf_no_custom
                            : R.string.err_pipe_gguf_no_downloaded));
                    return;
                }
                uiStatus(getString(R.string.ph_status_loading_model));
                List<String> inputs = new ArrayList<>();
                final long[] prefixChars = new long[pieces.size() + 1];
                for (int i = 0; i < pieces.size(); i++) {
                    inputs.add(pieces.get(i).text);
                    prefixChars[i + 1] = prefixChars[i] + pieces.get(i).text.length();
                }
                final long[] lastUi = {0};
                CueTranslator.StringsResult tr = CueTranslator.translateStrings(this, inputs, mode,
                        src, tgt, file.getAbsolutePath(),
                        mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                                ? PipelineService.GGUF_MODEL_CUSTOM : file.getName(),
                        AppPrefs.ggufFallbackEnabled(this),
                        (n, total) -> {
                            meter.setStageFraction(prefixChars[Math.min(n, pieces.size())]
                                    / (double) totalChars);
                            long now = SystemClock.uptimeMillis();
                            if (now - lastUi[0] > 300 || n == total) {
                                lastUi[0] = now;
                                postProgress(meter, n, total, null);
                            }
                        },
                        () -> cancelFlag);
                if (tr.failed && !tr.cancelled) {
                    failUi(getString(R.string.ph_err_translate_gguf));
                    return;
                }
                done.addAll(tr.texts);
                if (tr.cancelled || cancelFlag) {
                    finishPartial(pieces, done, text, src, tgt, true);
                    return;
                }
            }
            finishPartial(pieces, done, text, src, tgt, cancelFlag);
        } catch (Throwable t) {
            failUi(getString(R.string.ph_err_translate) + " (" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage()) + ")");
        } finally {
            running = false;
            runOnUiThread(() -> {
                if (!destroyed) {
                    updateRunningUi();
                }
            });
        }
    }

    /** ML Kit loop; returns false when it already reported an error. */
    private boolean translateMlKit(List<TextChunker.Piece> pieces, List<String> done, String src,
                                   String tgt, long totalChars, ProgressMeter meter,
                                   boolean needsDownload) {
        Translator translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(src).setTargetLanguage(tgt).build());
        try {
            if (needsDownload) {
                uiStatus(getString(R.string.ph_status_downloading_model));
            }
            try {
                Tasks.await(translator.downloadModelIfNeeded(
                        new DownloadConditions.Builder().build()), 10, TimeUnit.MINUTES);
            } catch (Exception e) {
                failUi(getString(R.string.ph_err_model_download, e.getClass().getSimpleName()));
                return false;
            }
            long charsDone = 0;
            long lastUi = 0;
            for (int i = 0; i < pieces.size(); i++) {
                if (cancelFlag) {
                    return true;
                }
                TextChunker.Piece p = pieces.get(i);
                String out = p.text;
                if (!p.isTrivial()) {
                    try {
                        String r = Tasks.await(translator.translate(p.text), 2, TimeUnit.MINUTES);
                        if (r != null && !r.trim().isEmpty()) {
                            out = r.trim();
                        }
                    } catch (Exception e) {
                        // One failed piece keeps its original text; go on.
                        out = p.text;
                    }
                }
                done.add(out);
                charsDone += p.text.length();
                meter.setStageFraction(charsDone / (double) totalChars);
                long now = SystemClock.uptimeMillis();
                if (now - lastUi > 400 || i == pieces.size() - 1) {
                    lastUi = now;
                    // Partial result so the user can read while it runs.
                    String partial = TextChunker.join(pieces.subList(0, done.size()), done);
                    postProgress(meter, i + 1, pieces.size(), partial);
                }
            }
            return true;
        } finally {
            translator.close();
        }
    }

    private void finishPartial(List<TextChunker.Piece> pieces, List<String> done, String text,
                               String src, String tgt, boolean cancelled) {
        int n = Math.min(done.size(), pieces.size());
        final String result = TextChunker.join(pieces.subList(0, n), done.subList(0, n));
        final boolean partial = cancelled && n < pieces.size();
        runOnUiThread(() -> {
            if (destroyed) {
                return;
            }
            progressBar.setIndeterminate(false);
            progressBar.setProgress(partial ? progressBar.getProgress() : 1000);
            showResult(text, result, src, tgt, partial);
            setStatus(partial ? getString(R.string.tx_partial, n, pieces.size())
                    : getString(R.string.tx_done_pieces, pieces.size()));
        });
    }

    private void postProgress(ProgressMeter meter, int n, int total, String partial) {
        final float exact = meter.exactPercent();
        final long eta = meter.etaSeconds();
        runOnUiThread(() -> {
            if (destroyed) {
                return;
            }
            progressBar.setIndeterminate(false);
            progressBar.setProgress(Math.max(progressBar.getProgress(), Math.round(exact * 10)));
            String s = getString(R.string.tx_progress, Math.round(exact), n, total);
            if (eta > 0) {
                s = s + " · " + getString(R.string.ex_eta, ProgressMeter.formatEta(eta));
            }
            setStatus(s);
            if (partial != null) {
                txtOutput.setText(partial);
                outputCard.setVisibility(View.VISIBLE);
            }
        });
    }

    private List<String> missingModels(String src, String tgt) {
        List<String> missing = new ArrayList<>();
        for (String lang : new String[]{src, tgt}) {
            if ("en".equals(lang)) {
                continue;
            }
            boolean ok;
            try {
                ok = Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(
                        new TranslateRemoteModel.Builder(lang).build()), 20, TimeUnit.SECONDS);
            } catch (Exception e) {
                ok = false;
            }
            if (!ok) {
                missing.add(lang);
            }
        }
        return missing;
    }

    private void askDownload(List<String> missing) {
        if (destroyed) {
            return;
        }
        StringBuilder names = new StringBuilder();
        for (String l : missing) {
            if (names.length() > 0) {
                names.append("، ");
            }
            names.append(LanguageList.displayName(l));
        }
        setStatus(null);
        progressBar.setVisibility(View.GONE);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ph_need_model_title)
                .setMessage(getString(R.string.ph_need_model_msg, names.toString()))
                .setPositiveButton(R.string.ph_download_now, (d, w) -> startTranslate(true))
                .setNeutralButton(R.string.ph_open_models, (d, w) -> {
                    Intent intent = new Intent(this, ModelsActivity.class);
                    intent.putExtra(ModelsActivity.EXTRA_TAB, ModelsActivity.TAB_GOOGLE);
                    intent.putExtra(ModelsActivity.EXTRA_GOOGLE_LANG, missing.get(0));
                    startActivity(intent);
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void uiStatus(String s) {
        runOnUiThread(() -> {
            if (!destroyed) {
                setStatus(s);
            }
        });
    }

    private void failUi(String message) {
        runOnUiThread(() -> {
            if (!destroyed) {
                progressBar.setVisibility(View.GONE);
                setStatus(message);
                txtStatus.setTextColor(getResources().getColor(R.color.error, getTheme()));
            }
        });
    }

    private void showResult(String source, String result, String src, String tgt, boolean partial) {
        lastResult = result;
        txtOutput.setText(result);
        outputCard.setVisibility(View.VISIBLE);
        if (!partial) {
            history.add(0, new String[]{cap(source), cap(result), src, tgt});
            while (history.size() > HISTORY_MAX) {
                history.remove(history.size() - 1);
            }
            saveHistory();
            updateHistoryUi();
        }
    }

    private static String cap(String s) {
        return s.length() > HISTORY_TEXT_CAP ? s.substring(0, HISTORY_TEXT_CAP) + "…" : s;
    }

    private void updateRunningUi() {
        btnTranslate.setEnabled(!running);
        btnCancel.setVisibility(running ? View.VISIBLE : View.GONE);
        progressBar.setVisibility(running ? View.VISIBLE : View.GONE);
        edtInput.setEnabled(!running);
    }

    private void setStatus(String text) {
        txtStatus.setTextColor(getResources().getColor(R.color.text_secondary, getTheme()));
        if (text == null || text.isEmpty()) {
            txtStatus.setVisibility(View.GONE);
            return;
        }
        txtStatus.setText(text);
        txtStatus.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------ result actions

    private void shareResult() {
        if (lastResult.isEmpty()) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        // Very long texts are shared as a file (Intent extras are size-limited).
        if (lastResult.length() > 50000) {
            try {
                File dir = new File(getFilesDir(), "textout");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new java.io.IOException("mkdir");
                }
                File f = new File(dir, "translation.txt");
                SrtWriter.writeFile(f, lastResult);
                Uri uri = androidx.core.content.FileProvider.getUriForFile(this,
                        "com.example.gharpuztranslator.fileprovider", f);
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {
                toast(R.string.ph_err_save);
                return;
            }
        } else {
            intent.putExtra(Intent.EXTRA_TEXT, lastResult);
        }
        startActivity(Intent.createChooser(intent, getString(R.string.ph_share)));
    }

    private void saveResult() {
        if (lastResult.isEmpty()) {
            return;
        }
        final String content = lastResult;
        final String name = "translation_" + new SimpleDateFormat("yyyyMMdd_HHmmss",
                Locale.US).format(new Date()) + ".txt";
        executor.execute(() -> {
            boolean ok;
            try {
                VideoOutput.saveSrt(this, name, content);
                ok = true;
            } catch (Exception e) {
                ok = false;
            }
            final boolean saved = ok;
            runOnUiThread(() -> {
                if (!destroyed) {
                    Toast.makeText(this, saved
                            ? getString(R.string.ed_saved_to, "Download/GharpuzTranslator/" + name)
                            : getString(R.string.ph_err_save), Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    // ------------------------------------------------------------ history

    private void loadHistory() {
        history.clear();
        String json = AppPrefs.prefs(this).getString(AppPrefs.KEY_TX_HISTORY, "");
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length() && history.size() < HISTORY_MAX; i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null || o.optString("s", "").isEmpty()) {
                    continue;
                }
                history.add(new String[]{cap(o.optString("s", "")), cap(o.optString("t", "")),
                        o.optString("sl", "en"), o.optString("tl", "fa")});
            }
        } catch (Exception ignored) {
            history.clear();
        }
    }

    private void saveHistory() {
        try {
            JSONArray array = new JSONArray();
            for (String[] e : history) {
                JSONObject o = new JSONObject();
                o.put("s", e[0]);
                o.put("t", e[1]);
                o.put("sl", e[2]);
                o.put("tl", e[3]);
                array.put(o);
            }
            AppPrefs.prefs(this).edit().putString(AppPrefs.KEY_TX_HISTORY, array.toString()).apply();
        } catch (Exception ignored) {
            // best effort
        }
    }

    private void updateHistoryUi() {
        historyContainer.removeAllViews();
        boolean empty = history.isEmpty();
        txtHistoryEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        btnClearHistory.setVisibility(empty ? View.GONE : View.VISIBLE);
        for (final String[] e : history) {
            View row = getLayoutInflater().inflate(R.layout.item_text_history, historyContainer, false);
            ((TextView) row.findViewById(R.id.txtHistLangs)).setText(getString(R.string.tx_hist_langs,
                    LanguageList.displayName(e[2]), LanguageList.displayName(e[3])));
            ((TextView) row.findViewById(R.id.txtHistSource)).setText(e[0].replace('\n', ' '));
            ((TextView) row.findViewById(R.id.txtHistResult)).setText(e[1].replace('\n', ' '));
            row.setOnClickListener(v -> {
                if (running) {
                    return;
                }
                edtInput.setText(e[0]);
                srcAuto = false;
                srcLang = LanguageList.isSupported(e[2]) ? e[2] : "en";
                tgtLang = LanguageList.isSupported(e[3]) ? e[3] : "fa";
                savePrefs();
                setupLanguageSpinners();
                txtDetected.setVisibility(View.GONE);
                lastResult = e[1];
                txtOutput.setText(e[1]);
                outputCard.setVisibility(View.VISIBLE);
            });
            historyContainer.addView(row);
        }
    }

    private void copyText(String text) {
        ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb != null) {
            try {
                cb.setPrimaryClip(ClipData.newPlainText("gharpuz", text));
            } catch (RuntimeException e) {
                // Huge clips can exceed the binder limit.
                toast(R.string.tx_err_copy_large);
            }
        }
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }
}
