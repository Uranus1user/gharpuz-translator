package com.example.gharpuztranslator;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


/**
 * All model downloads in one place (v5): tabs for Translator (GGUF
 * catalog + your own .gguf file), Speech (whisper models) and Google
 * (ML Kit Persian model). Every delete asks for confirmation first.
 */
public class ModelsActivity extends AppCompatActivity {

    private static final int REQ_PICK_MODEL = 1003;
    private static final int REQ_NOTIFICATIONS = 1005;

    /** Intent extra: which tab to open (TAB_GGUF / TAB_WHISPER / TAB_GOOGLE). */
    public static final String EXTRA_TAB = "tab";
    /** Intent extra: ML Kit language code to preselect on the Google tab. */
    public static final String EXTRA_GOOGLE_LANG = "google_lang";

    public static final int TAB_GGUF = 0;
    public static final int TAB_WHISPER = 1;
    public static final int TAB_GOOGLE = 2;

    // Views
    private TextView tvStorageSize;
    private MaterialButton btnDeleteAllModels;
    private MaterialButton btnTabGguf;
    private MaterialButton btnTabWhisper;
    private MaterialButton btnTabGoogle;
    private View sectionGguf;
    private View sectionWhisper;
    private View sectionGoogle;
    private LinearLayout containerGgufCatalog;
    private LinearLayout containerWhisperModels;
    private MaterialButton btnPickModel;
    private TextView tvGgufModelInfo;
    private ProgressBar progressGgufCopy;
    private TextView tvGgufStatus;
    private Spinner spGoogleLang;
    private TextView tvModelLangName;
    private TextView tvModelFaStatus;
    private ProgressBar progressModel;
    private MaterialButton btnDownloadModel;
    private MaterialButton btnDeleteModel;

    // State
    /** v7: per-language ML Kit model state (English is built-in). */
    private final Set<String> downloadedLangs = new HashSet<>();
    private String selectedGoogleLang = "fa";
    private boolean updatingSpinners = false;
    private File ggufModelFile;
    private boolean ggufCopying = false;
    private boolean ggufDownloading = false;
    private String ggufDownloadingFile = "";
    private final Map<String, TextView> ggufRowStatus = new HashMap<>();
    private final Map<String, ProgressBar> ggufRowProgress = new HashMap<>();
    private final Map<String, TextView> whisperRowStatus = new HashMap<>();
    private String selectedWhisperModel = "";
    private int currentTab = TAB_GGUF;
    // v1.1 hardware scan result (kept so "Apply suggestion" can use it).
    private DeviceScan.Result scanResult;
    private MaterialButton btnScanPhone;
    private TextView tvScanResult;
    private MaterialButton btnScanApply;
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private long lastSeenStateVersion = -1;
    private int lastPipelineStage = PipelineState.STAGE_IDLE;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_models);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tvStorageSize = findViewById(R.id.tvStorageSize);
        btnDeleteAllModels = findViewById(R.id.btnDeleteAllModels);
        btnTabGguf = findViewById(R.id.btnTabGguf);
        btnTabWhisper = findViewById(R.id.btnTabWhisper);
        btnTabGoogle = findViewById(R.id.btnTabGoogle);
        sectionGguf = findViewById(R.id.sectionGguf);
        sectionWhisper = findViewById(R.id.sectionWhisper);
        sectionGoogle = findViewById(R.id.sectionGoogle);
        containerGgufCatalog = findViewById(R.id.containerGgufCatalog);
        containerWhisperModels = findViewById(R.id.containerWhisperModels);
        btnPickModel = findViewById(R.id.btnPickModel);
        tvGgufModelInfo = findViewById(R.id.tvGgufModelInfo);
        progressGgufCopy = findViewById(R.id.progressGgufCopy);
        tvGgufStatus = findViewById(R.id.tvGgufStatus);
        spGoogleLang = findViewById(R.id.spGoogleLang);
        tvModelLangName = findViewById(R.id.tvModelLangName);
        tvModelFaStatus = findViewById(R.id.tvModelFaStatus);
        progressModel = findViewById(R.id.progressModel);
        btnDownloadModel = findViewById(R.id.btnDownloadModel);
        btnDeleteModel = findViewById(R.id.btnDeleteModel);

        btnTabGguf.setCheckable(true);
        btnTabWhisper.setCheckable(true);
        btnTabGoogle.setCheckable(true);
        btnTabGguf.setOnClickListener(v -> setTab(TAB_GGUF));
        btnTabWhisper.setOnClickListener(v -> setTab(TAB_WHISPER));
        btnTabGoogle.setOnClickListener(v -> setTab(TAB_GOOGLE));

        btnPickModel.setOnClickListener(v -> pickGgufModel());
        btnDownloadModel.setOnClickListener(v -> downloadSelectedModel());
        btnDeleteModel.setOnClickListener(v -> confirmDeleteModel());
        btnDeleteAllModels.setOnClickListener(v -> confirmDeleteAllModels());
        // v1.1 hardware scan: check this phone, suggest the best engine
        // and model, and let the user apply the suggestion.
        btnScanPhone = findViewById(R.id.btnScanPhone);
        tvScanResult = findViewById(R.id.tvScanResult);
        btnScanApply = findViewById(R.id.btnScanApply);
        btnScanPhone.setOnClickListener(v -> runPhoneScan());
        btnScanApply.setOnClickListener(v -> {
            if (scanResult != null) {
                DeviceScan.applyRecommendation(this, scanResult);
                toast(R.string.scan_applied);
                ggufModelFile = AppPrefs.getGgufModelFile(this);
                updateGgufUi();
                buildGgufCatalogRows();
            }
        });

        selectedWhisperModel = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_WHISPER_MODEL, "");
        ggufModelFile = AppPrefs.getGgufModelFile(this);

        // v7: open on the requested tab, preselecting a missing language.
        int startTab = TAB_GGUF;
        if (getIntent() != null) {
            startTab = getIntent().getIntExtra(EXTRA_TAB, TAB_GGUF);
            String lang = getIntent().getStringExtra(EXTRA_GOOGLE_LANG);
            if (lang != null && LanguageList.isSupported(lang)) {
                selectedGoogleLang = lang;
            }
        }
        updateGoogleLangUi();
        setTab(startTab);
        updateGgufUi();
        checkModels();
        updateStorageUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastSeenStateVersion = -1;
        pollHandler.removeCallbacks(pipelinePoller);
        pollHandler.post(pipelinePoller);
        buildGgufCatalogRows();
        buildWhisperModelRows();
        updateStorageUi();
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(pipelinePoller);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_PICK_MODEL) {
            onGgufModelPicked(data.getData());
        }
    }

    /** v1.1: scans this phone in the background and shows the plain
     * language recommendation. Applying it is the user's choice. */
    private void runPhoneScan() {
        btnScanPhone.setEnabled(false);
        tvScanResult.setText(R.string.firstrun_scanning);
        tvScanResult.setVisibility(View.VISIBLE);
        btnScanApply.setVisibility(View.GONE);
        ioExecutor.execute(() -> {
            DeviceScan.Result result = DeviceScan.scan(ModelsActivity.this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                btnScanPhone.setEnabled(true);
                scanResult = result;
                tvScanResult.setText(getString(R.string.firstrun_recommend_format,
                        DeviceScan.recommendationText(ModelsActivity.this, result)));
                tvScanResult.setVisibility(View.VISIBLE);
                btnScanApply.setVisibility(View.VISIBLE);
            });
        });
    }

    private void setTab(int tab) {
        currentTab = tab;
        // v6: visible selected state (accent fill + check) on the active tab.
        SelectedState.applyButton(btnTabGguf, this, tab == TAB_GGUF);
        SelectedState.applyButton(btnTabWhisper, this, tab == TAB_WHISPER);
        SelectedState.applyButton(btnTabGoogle, this, tab == TAB_GOOGLE);
        sectionGguf.setVisibility(tab == TAB_GGUF ? View.VISIBLE : View.GONE);
        sectionWhisper.setVisibility(tab == TAB_WHISPER ? View.VISIBLE : View.GONE);
        sectionGoogle.setVisibility(tab == TAB_GOOGLE ? View.VISIBLE : View.GONE);
    }

    private void pickGgufModel() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_MODEL);
    }

    /** Selected-model info for the custom-file card (no load/unload here). */
    private void updateGgufUi() {
        if (ggufModelFile != null) {
            tvGgufModelInfo.setText(getString(R.string.gguf_model_info,
                    ggufModelFile.getName(), AppPrefs.formatSize(ggufModelFile.length())));
        } else {
            tvGgufModelInfo.setText(R.string.gguf_no_model);
        }
        if (!ggufCopying) {
            tvGgufStatus.setText(R.string.gguf_status_selected);
            tvGgufStatus.setTextColor(getColor(R.color.text_secondary));
        }
        btnPickModel.setEnabled(!ggufCopying && !ggufDownloading);
    }

    /**
     * Deletes downloaded catalog models only (whisper + GGUF catalog).
     * A user-picked custom .gguf file is kept. A loaded GGUF model is
     * released by TranslateActivity when it next resumes (the file is
     * gone by then, see its onResume).
     */
    private void deleteAllDownloadedModels() {
        if (PipelineState.INSTANCE.running || ggufDownloading) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        AppPrefs.deleteAllDownloadedModels(this);
        if (ggufModelFile != null
                && GgufModelCatalog.isCatalogFile(ggufModelFile.getName())) {
            ggufModelFile = null;
        }
        selectedWhisperModel = "";
        buildWhisperModelRows();
        buildGgufCatalogRows();
        updateGgufUi();
        updateStorageUi();
        toast(R.string.delete_all_done);
    }

    /** Polls the pipeline state so whisper downloads refresh their rows. */
    private final Runnable pipelinePoller = new Runnable() {
        @Override
        public void run() {
            PipelineState state = PipelineState.INSTANCE;
            if (state.version != lastSeenStateVersion) {
                lastSeenStateVersion = state.version;
                updatePipelineUi();
            }
            pollHandler.postDelayed(this, 500);
        }
    };

    private void updatePipelineUi() {
        PipelineState state = PipelineState.INSTANCE;
        // While downloading, reflect progress inside the model row.
        if (state.running && state.stage == PipelineState.STAGE_DOWNLOADING
                && !state.modelFileName.isEmpty()) {
            TextView tv = whisperRowStatus.get(state.modelFileName);
            if (tv != null) {
                tv.setText(state.progressText.isEmpty()
                        ? getString(R.string.stage_downloading) : state.progressText);
                tv.setTextColor(getColor(R.color.text_secondary));
            }
        }
        // Refresh model rows when a job finishes (downloaded state changed).
        if (!state.running && lastPipelineStage != state.stage
                && (state.stage == PipelineState.STAGE_DONE
                || state.stage == PipelineState.STAGE_ERROR
                || state.stage == PipelineState.STAGE_CANCELLED)) {
            buildWhisperModelRows();
            updateStorageUi();
        }
        lastPipelineStage = state.stage;
    }


    /** v7: language dropdown for the Google (ML Kit) tab. */
    private void updateGoogleLangUi() {
        updatingSpinners = true;
        spGoogleLang.setAdapter(LanguageList.adapter(this));
        spGoogleLang.setSelection(LanguageList.indexOf(selectedGoogleLang));
        updatingSpinners = false;
        if (spGoogleLang.getOnItemSelectedListener() == null) {
            spGoogleLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(selectedGoogleLang)) {
                        selectedGoogleLang = code;
                        updateModelUi();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private void checkModels() {
        RemoteModelManager.getInstance()
                .getDownloadedModels(TranslateRemoteModel.class)
                .addOnSuccessListener(models -> {
                    downloadedLangs.clear();
                    for (TranslateRemoteModel model : models) {
                        if (model.getLanguage() != null) {
                            downloadedLangs.add(model.getLanguage());
                        }
                    }
                    updateModelUi();
                })
                .addOnFailureListener(e -> {
                    downloadedLangs.clear();
                    updateModelUi();
                });
    }

    /** v7: status of the language selected in the dropdown. */
    private void updateModelUi() {
        tvModelLangName.setText(LanguageList.displayName(selectedGoogleLang));
        boolean isEnglish = "en".equals(selectedGoogleLang);
        boolean ready = isEnglish || downloadedLangs.contains(selectedGoogleLang);
        if (ready) {
            tvModelFaStatus.setText(isEnglish
                    ? R.string.model_builtin : R.string.model_downloaded);
            tvModelFaStatus.setTextColor(getColor(R.color.success));
        } else {
            tvModelFaStatus.setText(R.string.model_not_downloaded);
            tvModelFaStatus.setTextColor(getColor(R.color.error));
        }
        btnDownloadModel.setEnabled(!ready);
        btnDeleteModel.setEnabled(ready && !isEnglish);
    }

    /** v7: download the language selected in the dropdown. */
    private void downloadSelectedModel() {
        if ("en".equals(selectedGoogleLang)) {
            toast(R.string.model_builtin);
            return;
        }
        final String code = selectedGoogleLang;
        TranslateRemoteModel model =
                new TranslateRemoteModel.Builder(code).build();
        DownloadConditions conditions = new DownloadConditions.Builder().build();
        progressModel.setVisibility(View.VISIBLE);
        tvModelFaStatus.setText(R.string.model_downloading);
        tvModelFaStatus.setTextColor(getColor(R.color.text_secondary));
        btnDownloadModel.setEnabled(false);
        RemoteModelManager.getInstance().download(model, conditions)
                .addOnSuccessListener(v -> {
                    progressModel.setVisibility(View.GONE);
                    downloadedLangs.add(code);
                    updateModelUi();
                    toast(getString(R.string.model_downloaded_msg,
                            LanguageList.displayName(code)));
                })
                .addOnFailureListener(e -> {
                    progressModel.setVisibility(View.GONE);
                    updateModelUi();
                    toast(R.string.err_download_failed);
                });
    }

    private void confirmDeleteModel() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_title)
                .setMessage(getString(R.string.dialog_delete_msg,
                        LanguageList.displayName(selectedGoogleLang)))
                .setPositiveButton(R.string.dialog_delete_yes, (dialog, which) -> deleteSelectedModel())
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    /** v7: delete the language selected in the dropdown. */
    private void deleteSelectedModel() {
        if ("en".equals(selectedGoogleLang)) {
            return;
        }
        final String code = selectedGoogleLang;
        TranslateRemoteModel model =
                new TranslateRemoteModel.Builder(code).build();
        RemoteModelManager.getInstance().deleteDownloadedModel(model)
                .addOnSuccessListener(v -> {
                    downloadedLangs.remove(code);
                    updateModelUi();
                    toast(getString(R.string.model_deleted_msg,
                            LanguageList.displayName(code)));
                })
                .addOnFailureListener(e -> toast(R.string.err_delete_failed));
    }

    private void buildGgufCatalogRows() {
        if (containerGgufCatalog == null) {
            return;
        }
        containerGgufCatalog.removeAllViews();
        ggufRowStatus.clear();
        ggufRowProgress.clear();
        boolean busy = ggufCopying || ggufDownloading
                || PipelineState.INSTANCE.running;
        for (final GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File file = new File(new File(getFilesDir(), "models"), model.fileName);
            boolean downloaded = file.exists() && file.length() == model.sizeBytes;
            boolean selected = ggufModelFile != null
                    && model.fileName.equals(ggufModelFile.getName());
            boolean downloading = ggufDownloading && model.fileName.equals(ggufDownloadingFile);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(6);
            row.setLayoutParams(rowParams);
            // v6: selected GGUF model = accent stroke + tint + check icon.
            row.setBackground(SelectedState.rowBackground(this, selected));
            if (downloaded) {
                final File modelFile = file;
                row.setOnClickListener(v -> {
                    if (ggufCopying || ggufDownloading) {
                        return;
                    }
                    setGgufModelFile(modelFile);
                    toast(R.string.gguf_copy_done);
                });
            }

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            texts.setLayoutParams(textsParams);

            TextView tvName = new TextView(this);
            tvName.setText(getString(R.string.model_name_size,
                    model.displayName, AppPrefs.formatSize(model.sizeBytes)));
            tvName.setTextColor(getColor(R.color.text_primary));
            tvName.setTextSize(15);
            tvName.setTypeface(tvName.getTypeface(), android.graphics.Typeface.BOLD);
            texts.addView(tvName);

            TextView tvDesc = new TextView(this);
            tvDesc.setText(model.descResId);
            tvDesc.setTextColor(getColor(R.color.text_hint));
            tvDesc.setTextSize(11);
            texts.addView(tvDesc);

            TextView tvStatus = new TextView(this);
            tvStatus.setTextSize(12);
            if (downloading) {
                tvStatus.setText(getString(R.string.gguf_downloading, 0));
                tvStatus.setTextColor(getColor(R.color.text_secondary));
            } else if (downloaded) {
                tvStatus.setText(selected
                        ? R.string.gguf_catalog_selected : R.string.model_ready_short);
                tvStatus.setTextColor(getColor(R.color.success));
            } else {
                tvStatus.setText(R.string.model_not_downloaded);
                tvStatus.setTextColor(getColor(R.color.error));
            }
            texts.addView(tvStatus);
            ggufRowStatus.put(model.fileName, tvStatus);

            ProgressBar pb = new ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setVisibility(downloading ? View.VISIBLE : View.GONE);
            texts.addView(pb);
            ggufRowProgress.put(model.fileName, pb);

            row.addView(texts);

            ImageView ivCheck = SelectedState.checkIcon(this);
            ivCheck.setVisibility(selected ? View.VISIBLE : View.GONE);
            row.addView(ivCheck);

            MaterialButton btnAction = new MaterialButton(this);
            btnAction.setCornerRadius(dp(12));
            btnAction.setTextSize(13);
            if (downloaded) {
                btnAction.setText(R.string.btn_delete_short);
                btnAction.setEnabled(!busy);
                btnAction.setOnClickListener(v -> confirmDeleteGgufModel(model));
            } else {
                btnAction.setText(R.string.btn_download_short);
                btnAction.setEnabled(!busy);
                btnAction.setOnClickListener(v -> startGgufCatalogDownload(model));
            }
            row.addView(btnAction);

            containerGgufCatalog.addView(row);
        }
    }

    private void startGgufCatalogDownload(final GgufModelCatalog.Model model) {
        if (ggufDownloading || ggufCopying
                || PipelineState.INSTANCE.running) {
            if (PipelineState.INSTANCE.running) {
                toast(R.string.err_pipeline_busy);
            }
            return;
        }
        long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
        if (free < model.sizeBytes + 100L * 1024 * 1024) {
            toast(R.string.err_gguf_no_space);
            return;
        }
        ggufDownloading = true;
        ggufDownloadingFile = model.fileName;
        buildGgufCatalogRows();
        ioExecutor.execute(() -> downloadGgufCatalogModel(model));
    }

    private void downloadGgufCatalogModel(GgufModelCatalog.Model model) {
        File dir = new File(getFilesDir(), "models");
        if (!dir.exists() && !dir.mkdirs()) {
            runOnUiThread(() -> {
                ggufDownloading = false;
                ggufDownloadingFile = "";
                buildGgufCatalogRows();
                toast(R.string.err_download_failed);
            });
            return;
        }
        File dest = new File(dir, model.fileName);
        File part = new File(dir, model.fileName + ".part");
        HttpURLConnection conn = null;
        boolean ok = false;
        try {
            URL url = new URL(model.url());
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "GharpuzTranslator");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + conn.getResponseCode());
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = model.sizeBytes;
            }
            long downloaded = 0;
            int lastPct = -1;
            final long totalF = total;
            final ProgressMeter dlMeter = new ProgressMeter(1f);
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    downloaded += read;
                    int pct = (int) Math.min(100, downloaded * 100 / total);
                    dlMeter.setStageFraction(downloaded / (double) total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        final int p = pct;
                        final long doneBytes = downloaded;
                        final long eta = dlMeter.etaSeconds();
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            TextView tv = ggufRowStatus.get(model.fileName);
                            if (tv != null) {
                                // v1.0: bytes done / total and an ETA.
                                String t = getString(R.string.dl_progress, p,
                                        AppPrefs.formatSize(doneBytes), AppPrefs.formatSize(totalF));
                                if (eta > 0) {
                                    t = t + " · " + getString(R.string.ex_eta,
                                            ProgressMeter.formatEta(eta));
                                }
                                tv.setText(t);
                            }
                            ProgressBar pb = ggufRowProgress.get(model.fileName);
                            if (pb != null) {
                                pb.setVisibility(View.VISIBLE);
                                pb.setProgress(p);
                            }
                        });
                    }
                }
                out.flush();
            }
            ok = part.length() == model.sizeBytes;
        } catch (Exception e) {
            ok = false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        if (!ok) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        } else {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            if (!part.renameTo(dest)) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                ok = false;
            }
        }
        final boolean success = ok;
        runOnUiThread(() -> {
            ggufDownloading = false;
            ggufDownloadingFile = "";
            buildGgufCatalogRows();
            updateStorageUi();
            toast(success ? R.string.pipe_model_downloaded : R.string.err_download_failed);
        });
    }

    private void confirmDeleteGgufModel(final GgufModelCatalog.Model model) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_model_title)
                .setMessage(getString(R.string.dialog_delete_model_msg,
                        model.displayName, AppPrefs.formatSize(model.sizeBytes)))
                .setPositiveButton(R.string.dialog_delete_yes,
                        (dialog, which) -> deleteGgufCatalogModel(model))
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private void deleteGgufCatalogModel(GgufModelCatalog.Model model) {
        File file = new File(new File(getFilesDir(), "models"), model.fileName);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        if (ggufModelFile != null && model.fileName.equals(ggufModelFile.getName())) {
            ggufModelFile = null;
            getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                    .remove(AppPrefs.KEY_GGUF_NAME).remove(AppPrefs.KEY_GGUF_SIZE).apply();
        }
        updateGgufUi();
        buildGgufCatalogRows();
        updateStorageUi();
    }

    private void buildWhisperModelRows() {
        containerWhisperModels.removeAllViews();
        whisperRowStatus.clear();
        boolean busy = PipelineState.INSTANCE.running;
        for (final WhisperModelCatalog.Model model : WhisperModelCatalog.MODELS) {
            boolean downloaded = PipelineService.isModelDownloaded(this, model);
            boolean selected = model.fileName.equals(selectedWhisperModel);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(6);
            row.setLayoutParams(rowParams);
            // v6: selected whisper model = accent stroke + tint + check icon.
            row.setBackground(SelectedState.rowBackground(this, selected));
            row.setOnClickListener(v -> {
                selectedWhisperModel = model.fileName;
                getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                        .putString(AppPrefs.KEY_WHISPER_MODEL, model.fileName).apply();
                buildWhisperModelRows();
            });

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            texts.setLayoutParams(textsParams);

            TextView tvName = new TextView(this);
            tvName.setText(getString(R.string.model_name_size,
                    model.displayName, AppPrefs.formatSize(model.sizeBytes)));
            tvName.setTextColor(getColor(R.color.text_primary));
            tvName.setTextSize(15);
            tvName.setTypeface(tvName.getTypeface(), android.graphics.Typeface.BOLD);
            texts.addView(tvName);

            TextView tvAcc = new TextView(this);
            tvAcc.setText(model.accuracyResId);
            tvAcc.setTextColor(getColor(R.color.text_hint));
            tvAcc.setTextSize(11);
            texts.addView(tvAcc);

            TextView tvStatus = new TextView(this);
            tvStatus.setTextSize(12);
            if (downloaded) {
                tvStatus.setText(R.string.model_ready_short);
                tvStatus.setTextColor(getColor(R.color.success));
            } else {
                tvStatus.setText(R.string.model_not_downloaded);
                tvStatus.setTextColor(getColor(R.color.error));
            }
            texts.addView(tvStatus);
            whisperRowStatus.put(model.fileName, tvStatus);

            row.addView(texts);

            ImageView ivCheck = SelectedState.checkIcon(this);
            ivCheck.setVisibility(selected ? View.VISIBLE : View.GONE);
            row.addView(ivCheck);

            MaterialButton btnAction = new MaterialButton(this);
            btnAction.setCornerRadius(dp(12));
            btnAction.setTextSize(13);
            if (downloaded) {
                btnAction.setText(R.string.btn_delete_short);
                btnAction.setEnabled(!busy);
                btnAction.setOnClickListener(v -> confirmDeleteWhisperModel(model));
            } else {
                btnAction.setText(R.string.btn_download_short);
                btnAction.setEnabled(!busy);
                btnAction.setOnClickListener(v -> startModelDownload(model));
            }
            row.addView(btnAction);

            containerWhisperModels.addView(row);
        }
    }

    private void startModelDownload(WhisperModelCatalog.Model model) {
        if (PipelineState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        requestNotificationPermission();
        Intent intent = new Intent(this, PipelineService.class);
        intent.setAction(PipelineService.ACTION_START_DOWNLOAD);
        intent.putExtra(PipelineService.EXTRA_MODEL_FILE, model.fileName);
        intent.putExtra(PipelineService.EXTRA_PIPE_NOTIFS,
                getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).getBoolean(AppPrefs.KEY_PIPE_NOTIFS, true));
        ContextCompat.startForegroundService(this, intent);
        buildWhisperModelRows();
    }

    private void confirmDeleteWhisperModel(final WhisperModelCatalog.Model model) {
        // Never delete the model a running pipeline is using.
        if (PipelineState.INSTANCE.running && model.fileName.equals(selectedWhisperModel)) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_model_title)
                .setMessage(getString(R.string.dialog_delete_model_msg,
                        model.displayName, AppPrefs.formatSize(model.sizeBytes)))
                .setPositiveButton(R.string.dialog_delete_yes, (dialog, which) -> {
                    File f = PipelineService.modelFile(this, model);
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    buildWhisperModelRows();
                    updateStorageUi();
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private void onGgufModelPicked(Uri uri) {
        String name = queryDisplayName(uri);
        if (name.isEmpty()) {
            name = "model.gguf";
        }
        if (!name.toLowerCase(Locale.US).endsWith(".gguf")) {
            toast(R.string.gguf_warn_ext);
        }
        long size = querySize(uri);

        File dir = new File(getFilesDir(), "models");
        if (!dir.exists() && !dir.mkdirs()) {
            toast(R.string.err_gguf_copy_failed);
            return;
        }
        File dest = new File(dir, AppPrefs.sanitizeFileName(name));

        if (dest.exists() && size > 0 && dest.length() == size) {
            setGgufModelFile(dest);
            toast(R.string.gguf_copy_done);
            return;
        }

        if (size > 0) {
            long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
            if (free < size + 100L * 1024 * 1024) {
                toast(R.string.err_gguf_no_space);
                return;
            }
        }

        ggufCopying = true;
        progressGgufCopy.setMax(100);
        progressGgufCopy.setProgress(0);
        progressGgufCopy.setVisibility(View.VISIBLE);
        tvGgufStatus.setText(getString(R.string.gguf_copying, 0));
        tvGgufStatus.setTextColor(getColor(R.color.text_secondary));
        updateGgufUi();
        final long expectedSize = size;
        ioExecutor.execute(() -> copyGgufModel(uri, dest, expectedSize));
    }

    private void copyGgufModel(Uri uri, File dest, long expectedSize) {
        long copied = 0;
        int lastPercent = -1;
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dest)) {
            if (in == null) {
                throw new IllegalStateException("Cannot open picked file");
            }
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                copied += read;
                if (expectedSize > 0) {
                    int percent = (int) (copied * 100 / expectedSize);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        final int p = percent;
                        runOnUiThread(() -> {
                            progressGgufCopy.setProgress(p);
                            tvGgufStatus.setText(getString(R.string.gguf_copying, p));
                        });
                    }
                }
            }
            out.flush();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            runOnUiThread(() -> {
                ggufCopying = false;
                progressGgufCopy.setVisibility(View.GONE);
                updateGgufUi();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        if (expectedSize > 0 && dest.length() != expectedSize) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            runOnUiThread(() -> {
                ggufCopying = false;
                progressGgufCopy.setVisibility(View.GONE);
                updateGgufUi();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        runOnUiThread(() -> {
            ggufCopying = false;
            progressGgufCopy.setVisibility(View.GONE);
            setGgufModelFile(dest);
            toast(R.string.gguf_copy_done);
        });
    }

    private void setGgufModelFile(File file) {
        ggufModelFile = file;
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putString(AppPrefs.KEY_GGUF_NAME, file.getName())
                .putLong(AppPrefs.KEY_GGUF_SIZE, file.length())
                .apply();
        updateGgufUi();
        buildGgufCatalogRows();
    }

    private void updateStorageUi() {
        if (tvStorageSize == null) {
            return;
        }
        File dir = new File(getFilesDir(), "models");
        int count = 0;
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
        tvStorageSize.setText(getString(R.string.storage_size_format, count, AppPrefs.formatSize(total)));
        if (btnDeleteAllModels != null) {
            btnDeleteAllModels.setEnabled(count > 0);
        }
    }

    private void confirmDeleteAllModels() {
        if (PipelineState.INSTANCE.running || ggufDownloading) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        File dir = new File(getFilesDir(), "models");
        int count = 0;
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
        if (count == 0) {
            return;
        }
        final int deleteCount = count;
        final long deleteTotal = total;
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_all_title)
                .setMessage(getString(R.string.dialog_delete_all_msg,
                        deleteCount, AppPrefs.formatSize(deleteTotal)))
                .setPositiveButton(R.string.dialog_delete_yes,
                        (dialog, which) -> deleteAllDownloadedModels())
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void toast(int resId) {
        toast(getString(resId));
    }

    private String queryDisplayName(Uri uri) {
        String name = "";
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
            // Display name is cosmetic; ignore failures.
        }
        return name == null ? "" : name;
    }

    private long querySize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    return cursor.getLong(idx);
                }
            }
        } catch (Exception ignored) {
            // Unknown size.
        }
        return -1;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this,
                        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }
}
