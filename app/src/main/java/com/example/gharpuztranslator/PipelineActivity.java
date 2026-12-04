package com.example.gharpuztranslator;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.material.button.MaterialButton;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


/**
 * Video -&gt; subtitle pipeline screen (v5): pick a video, choose a
 * downloaded whisper model, speech language, translation mode, output
 * name, then start/stop the foreground PipelineService. Model downloads
 * live in ModelsActivity; this screen only selects downloaded models.
 */
public class PipelineActivity extends AppCompatActivity {

    private static final int REQ_PICK_VIDEO = 1004;
    private static final int REQ_NOTIFICATIONS = 1005;
    private static final int REQ_PICK_CUSTOM_GGUF = 1006;
    private static final int REQ_OS_REVIEW = 1007;

    /** Intent extra: open the app and show the pipeline stop-confirm dialog. */
    public static final String EXTRA_CONFIRM_STOP = "confirm_stop_pipeline";

    // Views
    private MaterialButton btnPickVideo;
    private TextView tvVideoName;
    private LinearLayout containerWhisperModels;
    private Spinner spPipeLang;
    private Spinner spPipeTargetLang;
    private LinearLayout containerPipeTranslate;
    private LinearLayout layoutPipeGgufDownloaded;
    private LinearLayout containerPipeGgufDownloaded;
    private TextView tvPipeNoDownloadedGguf;
    private MaterialButton btnPipeOpenModels;
    private LinearLayout layoutPipeGgufCustom;
    private MaterialButton btnPipePickCustomGguf;
    private TextView tvPipeCustomGgufInfo;
    private ProgressBar progressPipeGgufCopy;
    private TextView tvPipeGgufCopyStatus;
    private MaterialButton btnPipeStart;
    private MaterialButton btnAttachVideo;
    private MaterialButton btnEditPipe;
    private MaterialButton btnSharePipe;
    private ProgressBar progressPipe;
    private TextView tvPipeProgress;
    private TextView tvPipeEta;
    private MaterialButton btnPipeStop;
    private TextView tvPipeStatus;
    private EditText etPipeOutName;
    // v1.1 tools card
    private SwitchCompat swOnScreen;
    private RadioGroup rgOsScanArea;
    private TextView tvOsStatus;
    private MaterialButton btnOsStop;

    // State
    private Uri videoUri;
    private String videoName = "";
    private String selectedWhisperModel = "";
    private String whisperLang = "auto";
    private int pipeTranslateMode = PipelineService.TRANSLATE_NONE;
    /** v7: translation target language (default = Translate screen's target). */
    private String pipeTargetLang = "fa";
    /** Languages whose ML Kit model is downloaded (English is built-in). */
    private final Set<String> downloadedLangs = new HashSet<>();
    /** True while the dropdowns are being filled programmatically. */
    private boolean updatingSpinners = false;
    // v6.3: pipeline translation source — downloaded catalog model vs.
    // the user's own .gguf file (separate from the Translate screen).
    private String selectedPipeGgufDownloaded = "";
    private File pipeCustomGgufFile;
    private boolean pipeGgufCopying = false;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    // v1.1 thermal dialog (phone-hot). The worker thread waits for the
    // user's decision; the dialog is shown from the UI poller.
    private AlertDialog thermalDialog;
    private boolean thermalDialogShowing = false;
    private final Map<String, TextView> whisperRowStatus = new HashMap<>();
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private long lastSeenStateVersion = -1;
    private int lastPipelineStage = PipelineState.STAGE_IDLE;
    // v1.1 on-screen texts (feature 4): reviewed patch file for the
    // current result; null until the on-screen job + review finished.
    private String osPatchPath;
    private boolean osReviewLaunched = false;
    private boolean osJobStartedHere = false;
    private long lastSeenOsVersion = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pipeline);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.groupCollapsible(this, R.string.pipe_out_name_title, R.id.btnPipeStart,
                R.string.ui_advanced, "pipe_adv", false);
        UiKit.collapseCard(this, R.string.v11_tools_title, "pipe_tools", false);
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnPickVideo = findViewById(R.id.btnPickVideo);
        tvVideoName = findViewById(R.id.tvVideoName);
        containerWhisperModels = findViewById(R.id.containerWhisperModels);
        spPipeLang = findViewById(R.id.spPipeLang);
        spPipeTargetLang = findViewById(R.id.spPipeTargetLang);
        containerPipeTranslate = findViewById(R.id.containerPipeTranslate);
        layoutPipeGgufDownloaded = findViewById(R.id.layoutPipeGgufDownloaded);
        containerPipeGgufDownloaded = findViewById(R.id.containerPipeGgufDownloaded);
        tvPipeNoDownloadedGguf = findViewById(R.id.tvPipeNoDownloadedGguf);
        btnPipeOpenModels = findViewById(R.id.btnPipeOpenModels);
        layoutPipeGgufCustom = findViewById(R.id.layoutPipeGgufCustom);
        btnPipePickCustomGguf = findViewById(R.id.btnPipePickCustomGguf);
        tvPipeCustomGgufInfo = findViewById(R.id.tvPipeCustomGgufInfo);
        progressPipeGgufCopy = findViewById(R.id.progressPipeGgufCopy);
        tvPipeGgufCopyStatus = findViewById(R.id.tvPipeGgufCopyStatus);
        btnPipeStart = findViewById(R.id.btnPipeStart);
        btnAttachVideo = findViewById(R.id.btnAttachVideo);
        btnAttachVideo.setOnClickListener(v -> openAttach());
        btnEditPipe = findViewById(R.id.btnEditPipe);
        btnEditPipe.setOnClickListener(v -> openEditor());
        btnSharePipe = findViewById(R.id.btnSharePipe);
        btnSharePipe.setOnClickListener(v -> sharePipeSrt());
        progressPipe = findViewById(R.id.progressPipe);
        tvPipeProgress = findViewById(R.id.tvPipeProgress);
        tvPipeEta = findViewById(R.id.tvPipeEta);
        btnPipeStop = findViewById(R.id.btnPipeStop);
        tvPipeStatus = findViewById(R.id.tvPipeStatus);
        etPipeOutName = findViewById(R.id.etPipeOutName);

        // v1.1 tools card: hardsub mode, timeline editor, on-screen texts.
        findViewById(R.id.btnHardsub).setOnClickListener(v ->
                startActivity(new Intent(this, HardsubActivity.class)));
        findViewById(R.id.btnTimelineEditor).setOnClickListener(v ->
                openTimelineEditor());
        swOnScreen = findViewById(R.id.swOnScreen);
        swOnScreen.setChecked(AppPrefs.osEnabled(this));
        swOnScreen.setOnCheckedChangeListener((buttonView, isChecked) ->
                AppPrefs.prefs(this).edit()
                        .putBoolean(AppPrefs.KEY_OS_ENABLED, isChecked).apply());
        rgOsScanArea = findViewById(R.id.rgOsScanArea);
        rgOsScanArea.check(AppPrefs.osScanArea(this) == AppPrefs.OS_SCAN_SUBTITLE_ZONE
                ? R.id.rbOsZone : R.id.rbOsFull);
        rgOsScanArea.setOnCheckedChangeListener((group, checkedId) ->
                AppPrefs.prefs(this).edit().putInt(AppPrefs.KEY_OS_SCAN_AREA,
                        checkedId == R.id.rbOsZone
                                ? AppPrefs.OS_SCAN_SUBTITLE_ZONE
                                : AppPrefs.OS_SCAN_FULL_FRAME).apply());
        tvOsStatus = findViewById(R.id.tvOsStatus);
        btnOsStop = findViewById(R.id.btnOsStop);
        btnOsStop.setOnClickListener(v -> showOsStopConfirm());

        SharedPreferences prefs = AppPrefs.prefs(this);
        selectedWhisperModel = prefs.getString(AppPrefs.KEY_WHISPER_MODEL, "");
        whisperLang = prefs.getString(AppPrefs.KEY_WHISPER_LANG, "auto");
        // v7: a speech language whisper.cpp cannot recognise would fail
        // transcription — fall back to auto (old prefs only held auto/en/fa,
        // but never trust a stored value).
        if (!"auto".equals(whisperLang)
                && LanguageList.whisperIndexOf(whisperLang) < 0) {
            whisperLang = "auto";
            prefs.edit().putString(AppPrefs.KEY_WHISPER_LANG, "auto").apply();
        }
        pipeTranslateMode = prefs.getInt(AppPrefs.KEY_PIPE_TRANSLATE,
                PipelineService.TRANSLATE_NONE);
        pipeTargetLang = AppPrefs.getPipeTargetLang(this);
        // v6.3: restore the pipeline's own GGUF choices (never the
        // Translate screen's global file).
        selectedPipeGgufDownloaded = prefs.getString(
                AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, "");
        pipeCustomGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        String savedUri = prefs.getString(AppPrefs.KEY_VIDEO_URI, null);
        if (savedUri != null) {
            videoUri = Uri.parse(savedUri);
            videoName = prefs.getString(AppPrefs.KEY_VIDEO_NAME, "");
            if (!videoName.isEmpty()) {
                tvVideoName.setText(getString(R.string.video_info, videoName));
            }
        }

        btnPickVideo.setOnClickListener(v -> pickVideo());

        updateWhisperLangUi();
        updatePipeTargetLangUi();

        btnPipeOpenModels.setOnClickListener(v -> openModels());
        btnPipePickCustomGguf.setOnClickListener(v -> pickPipeCustomGguf());

        btnPipeStart.setOnClickListener(v -> startPipeline());
        btnPipeStop.setOnClickListener(v -> stopPipeline());

        updatePipeTranslateUi();
        buildWhisperModelRows();
        updatePipelineUi();
        updatePipeOutNameField(true);
        checkModels();
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            getIntent().removeExtra(EXTRA_CONFIRM_STOP);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (PipelineState.INSTANCE.running) {
                    showStopConfirmDialog();
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastSeenStateVersion = -1;
        lastSeenOsVersion = -1;
        pollHandler.removeCallbacks(pipelinePoller);
        pollHandler.post(pipelinePoller);
        buildWhisperModelRows();
        updatePipeTranslateUi();
        checkModels();
        onResumeThermalCheck();
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(pipelinePoller);
        // Dismiss the thermal dialog while away (its onDismiss handler
        // only resumes as-is when the decision is still undecided, so a
        // WAIT_DOWNLOAD choice is preserved).
        if (thermalDialogShowing && thermalDialog != null) {
            thermalDialog.dismiss();
        }
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            intent.removeExtra(EXTRA_CONFIRM_STOP);
            if (PipelineState.INSTANCE.running) {
                showStopConfirmDialog();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // v1.1: on-screen review result (no data Uri involved).
        if (requestCode == REQ_OS_REVIEW) {
            PipelineState state = PipelineState.INSTANCE;
            if (resultCode == RESULT_OK) {
                osPatchPath = OnScreenState.INSTANCE.patchPath;
            } else {
                // Review cancelled: continue without patches.
                osPatchPath = "";
            }
            updateOsUi();
            if (state.resultName != null && !state.resultName.isEmpty()
                    && videoUri != null) {
                File srtFile = new File(new File(getFilesDir(), "subtitles"),
                        state.resultName);
                if (srtFile.exists()) {
                    openAttachWithPatches(srtFile, state.resultName);
                }
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_PICK_VIDEO) {
            // v1.1: a new video invalidates previously reviewed patches.
            osPatchPath = null;
            osReviewLaunched = false;
            onVideoPicked(data.getData());
        } else if (requestCode == REQ_PICK_CUSTOM_GGUF) {
            onPipeCustomGgufPicked(data.getData());
        }
    }

    /** v7: which ML Kit models are downloaded (English is built-in). */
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
                })
                .addOnFailureListener(e -> downloadedLangs.clear());
    }

    private boolean isPipeLangReady(String code) {
        return "en".equals(code) || downloadedLangs.contains(code);
    }

    /** v7: the spoken language of the video (auto -> Translate screen's source). */
    private String effectiveSourceLang() {
        return "auto".equals(whisperLang) ? AppPrefs.getSourceLang(this) : whisperLang;
    }

    /** v6: open the subtitle-attach screen for the finished pipeline SRT. */
    private void openAttach() {
        PipelineState state = PipelineState.INSTANCE;
        if (videoUri == null || state.resultName == null || state.resultName.isEmpty()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        File srtFile = new File(new File(getFilesDir(), "subtitles"), state.resultName);
        if (!srtFile.exists()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        // v1.1 feature 4: with the on-screen toggle on, first read +
        // translate the video's on-screen texts and let the user review
        // them; the attach screen then receives the reviewed patches.
        if (AppPrefs.osEnabled(this) && osPatchPath == null) {
            startOnScreenJob();
            return;
        }
        openAttachWithPatches(srtFile, state.resultName);
    }

    private void openAttachWithPatches(File srtFile, String srtName) {
        Intent intent = new Intent(this, AttachActivity.class);
        intent.putExtra(AttachActivity.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(AttachActivity.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(AttachActivity.EXTRA_SRT_PATH, srtFile.getAbsolutePath());
        intent.putExtra(AttachActivity.EXTRA_SRT_NAME, srtName);
        if (osPatchPath != null && !osPatchPath.isEmpty()) {
            intent.putExtra(AttachActivity.EXTRA_PATCH_PATH, osPatchPath);
        }
        startActivity(intent);
    }

    /** v1.1: open the timeline subtitle editor (with the result SRT when ready). */
    private void openTimelineEditor() {
        Intent intent = new Intent(this, TimelineEditorActivity.class);
        if (videoUri != null) {
            intent.putExtra(TimelineEditorActivity.EXTRA_VIDEO_URI, videoUri.toString());
            intent.putExtra(TimelineEditorActivity.EXTRA_VIDEO_NAME, videoName);
        }
        PipelineState state = PipelineState.INSTANCE;
        if (state.resultName != null && !state.resultName.isEmpty()) {
            File srtFile = new File(new File(getFilesDir(), "subtitles"),
                    state.resultName);
            if (srtFile.exists()) {
                intent.putExtra(TimelineEditorActivity.EXTRA_SRT_PATH,
                        srtFile.getAbsolutePath());
            }
        }
        startActivity(intent);
    }

    // ------------------------------------------------- v1.1 on-screen texts

    private void startOnScreenJob() {
        if (OnScreenState.INSTANCE.running || videoUri == null) {
            return;
        }
        int mode = pipeTranslateMode == PipelineService.TRANSLATE_NONE
                ? PipelineService.TRANSLATE_MLKIT : pipeTranslateMode;
        File ggufFile = null;
        String ggufModelId = null;
        if (mode == PipelineService.TRANSLATE_GGUF) {
            ggufFile = AppPrefs.getPipeGgufDownloadedFile(this);
            if (ggufFile != null) {
                ggufModelId = ggufFile.getName();
            }
        } else if (mode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            ggufFile = AppPrefs.getPipeGgufCustomFile(this);
            ggufModelId = PipelineService.GGUF_MODEL_CUSTOM;
        }
        if ((mode == PipelineService.TRANSLATE_GGUF
                || mode == PipelineService.TRANSLATE_GGUF_CUSTOM)
                && ggufFile == null) {
            // No GGUF file available: fall back to ML Kit for the patches.
            mode = PipelineService.TRANSLATE_MLKIT;
        }
        osReviewLaunched = false;
        osJobStartedHere = true;
        Intent intent = new Intent(this, OnScreenService.class);
        intent.setAction(OnScreenService.ACTION_START);
        intent.putExtra(OnScreenService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(OnScreenService.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(OnScreenService.EXTRA_SRC_LANG, effectiveSourceLang());
        intent.putExtra(OnScreenService.EXTRA_TGT_LANG, pipeTargetLang);
        intent.putExtra(OnScreenService.EXTRA_TRANSLATE_MODE, mode);
        intent.putExtra(OnScreenService.EXTRA_GGUF_PATH,
                ggufFile != null ? ggufFile.getAbsolutePath() : null);
        intent.putExtra(OnScreenService.EXTRA_GGUF_MODEL_ID, ggufModelId);
        intent.putExtra(OnScreenService.EXTRA_SCAN_AREA, AppPrefs.osScanArea(this));
        ContextCompat.startForegroundService(this, intent);
        updateOsUi();
    }

    private void updateOsUi() {
        OnScreenState os = OnScreenState.INSTANCE;
        if (os.running) {
            tvOsStatus.setText(os.progressText.isEmpty()
                    ? getString(R.string.v11_os_stage_ocr)
                    : os.progressText + " — "
                            + getString(R.string.percent_format, os.progressPct));
            tvOsStatus.setVisibility(View.VISIBLE);
            btnOsStop.setVisibility(View.VISIBLE);
            return;
        }
        btnOsStop.setVisibility(View.GONE);
        if (os.stage == OnScreenState.STAGE_READY && !osReviewLaunched
                && osJobStartedHere) {
            osReviewLaunched = true;
            if (os.cueCount <= 0) {
                // Nothing found: continue to attach without patches.
                tvOsStatus.setText(R.string.v11_os_none_found);
                tvOsStatus.setVisibility(View.VISIBLE);
                osPatchPath = "";
                PipelineState state = PipelineState.INSTANCE;
                if (state.resultName != null && !state.resultName.isEmpty()) {
                    File srtFile = new File(new File(getFilesDir(), "subtitles"),
                            state.resultName);
                    if (srtFile.exists()) {
                        openAttachWithPatches(srtFile, state.resultName);
                    }
                }
            } else {
                tvOsStatus.setText(os.progressText);
                tvOsStatus.setVisibility(View.VISIBLE);
                Intent review = new Intent(this, OnScreenReviewActivity.class);
                review.putExtra(OnScreenReviewActivity.EXTRA_PATCH_PATH, os.patchPath);
                startActivityForResult(review, REQ_OS_REVIEW);
            }
        } else if (os.stage == OnScreenState.STAGE_ERROR) {
            tvOsStatus.setText(os.errorText);
            tvOsStatus.setVisibility(View.VISIBLE);
        } else if (os.stage == OnScreenState.STAGE_CANCELLED) {
            tvOsStatus.setText(R.string.v11_os_cancelled);
            tvOsStatus.setVisibility(View.VISIBLE);
        } else if (osPatchPath != null && !osPatchPath.isEmpty()) {
            tvOsStatus.setText(R.string.v11_os_prepared);
            tvOsStatus.setVisibility(View.VISIBLE);
        }
    }

    private void showOsStopConfirm() {
        if (!OnScreenState.INSTANCE.running) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_stop_title)
                .setMessage(R.string.dialog_stop_msg)
                .setPositiveButton(R.string.dialog_stop_yes, (dialog, which) -> {
                    Intent intent = new Intent(this, OnScreenService.class);
                    intent.setAction(OnScreenService.ACTION_STOP);
                    startService(intent);
                })
                .setNegativeButton(R.string.dialog_stop_no, null)
                .show();
    }

    /** v7: open the finished pipeline SRT in the subtitle editor. */
    private void openEditor() {
        PipelineState state = PipelineState.INSTANCE;
        if (state.resultName == null || state.resultName.isEmpty()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        File srtFile = new File(new File(getFilesDir(), "subtitles"), state.resultName);
        if (!srtFile.exists()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        Intent intent = new Intent(this, SubtitleEditorActivity.class);
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_PATH, srtFile.getAbsolutePath());
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_NAME, state.resultName);
        startActivity(intent);
    }

    /** v7: share the finished pipeline SRT with any app. */
    private void sharePipeSrt() {
        PipelineState state = PipelineState.INSTANCE;
        if (state.resultName == null || state.resultName.isEmpty()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        File srtFile = new File(new File(getFilesDir(), "subtitles"), state.resultName);
        if (!srtFile.exists()) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        Uri uri = FileProvider.getUriForFile(this,
                "com.example.gharpuztranslator.fileprovider", srtFile);
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share_chooser_title)));
        } catch (Exception e) {
            toast(R.string.err_share_failed);
        }
    }

    private void openModels() {
        startActivity(new Intent(this, ModelsActivity.class));
    }

    /** v7: an ML Kit model is missing: offer to open ModelsActivity on it. */
    private void promptOpenModels() {
        String src = effectiveSourceLang();
        String missing = null;
        if (!isPipeLangReady(src) && !"en".equals(src)) {
            missing = src;
        } else if (!isPipeLangReady(pipeTargetLang) && !"en".equals(pipeTargetLang)) {
            missing = pipeTargetLang;
        }
        Intent intent = new Intent(this, ModelsActivity.class);
        intent.putExtra(ModelsActivity.EXTRA_TAB, ModelsActivity.TAB_GOOGLE);
        if (missing != null) {
            intent.putExtra(ModelsActivity.EXTRA_GOOGLE_LANG, missing);
        }
        final Intent openIntent = intent;
        String message = missing == null
                ? getString(R.string.dialog_open_models_msg)
                : getString(R.string.dialog_open_models_msg_lang,
                        LanguageList.displayName(missing));
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_open_models_title)
                .setMessage(message)
                .setPositiveButton(R.string.dialog_open_models_yes,
                        (dialog, which) -> startActivity(openIntent))
                .setNegativeButton(R.string.dialog_no, null)
                .show();
    }

    /**
     * Whisper model selector: only downloaded models can be picked here.
     * A model that is not downloaded yet shows a button to ModelsActivity.
     */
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
            // v6: one visible selected-state pattern (accent stroke + tint + check).
            row.setBackground(SelectedState.rowBackground(this, selected));
            if (downloaded) {
                row.setOnClickListener(v -> {
                    selectedWhisperModel = model.fileName;
                    AppPrefs.prefs(this).edit()
                            .putString(AppPrefs.KEY_WHISPER_MODEL, model.fileName).apply();
                    buildWhisperModelRows();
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

            if (!downloaded) {
                MaterialButton btnAction = new MaterialButton(this);
                btnAction.setCornerRadius(dp(12));
                btnAction.setTextSize(13);
                btnAction.setText(R.string.btn_download_short);
                btnAction.setEnabled(!busy);
                btnAction.setOnClickListener(v -> openModels());
                row.addView(btnAction);
            }

            containerWhisperModels.addView(row);
        }
    }

    // ------------------------------------------------- video -> subtitle

    private void pickVideo() {
        startActivityForResult(VideoPickers.videoPickerIntent(), REQ_PICK_VIDEO);
    }

    private void onVideoPicked(Uri uri) {
        // v1.2: all containers are pickable; validate by probe.
        VideoPickers.probeAsync(this, uri, this::runOnUiThread, probe -> {
            if (isDestroyed() || isFinishing()) {
                return;
            }
            if (probe == null || !probe.hasVideo) {
                toast(R.string.err_not_video);
                return;
            }
            applyVideoPicked(uri);
        });
    }

    private void applyVideoPicked(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Temporary grant is enough while the process lives.
        }
        videoUri = uri;
        videoName = queryDisplayName(uri);
        if (videoName.isEmpty()) {
            videoName = "video";
        }
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putString(AppPrefs.KEY_VIDEO_URI, uri.toString())
                .putString(AppPrefs.KEY_VIDEO_NAME, videoName)
                .apply();
        tvVideoName.setText(getString(R.string.video_info, videoName));
        updatePipeOutNameField(true);
    }

    private void setWhisperLang(String lang) {
        whisperLang = lang;
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putString(AppPrefs.KEY_WHISPER_LANG, lang).apply();
        updateWhisperLangUi();
        updatePipeOutNameField(false);
    }

    /** v7: speech-language dropdown (auto + whisper-supported languages). */
    private void updateWhisperLangUi() {
        updatingSpinners = true;
        spPipeLang.setAdapter(LanguageList.whisperAdapter(this,
                getString(R.string.lang_auto)));
        int idx = LanguageList.whisperIndexOf(whisperLang);
        int pos = "auto".equals(whisperLang) || idx < 0 ? 0 : idx + 1;
        spPipeLang.setSelection(pos);
        updatingSpinners = false;
        if (spPipeLang.getOnItemSelectedListener() == null) {
            spPipeLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = position == 0 ? "auto" : LanguageList.whisperCodeAt(position - 1);
                    if (code != null && !code.equals(whisperLang)) {
                        setWhisperLang(code);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    /** v7: translation target-language dropdown. */
    private void updatePipeTargetLangUi() {
        updatingSpinners = true;
        spPipeTargetLang.setAdapter(LanguageList.adapter(this));
        spPipeTargetLang.setSelection(LanguageList.indexOf(pipeTargetLang));
        updatingSpinners = false;
        if (spPipeTargetLang.getOnItemSelectedListener() == null) {
            spPipeTargetLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(pipeTargetLang)) {
                        pipeTargetLang = code;
                        AppPrefs.setPipeTargetLang(PipelineActivity.this, pipeTargetLang);
                        updatePipeOutNameField(false);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private void setPipeTranslateMode(int mode) {
        pipeTranslateMode = mode;
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putInt(AppPrefs.KEY_PIPE_TRANSLATE, mode).apply();
        updatePipeTranslateUi();
        updatePipeOutNameField(false);
    }

    /**
     * v6.3: 4 explicit translation options (no translation / Google /
     * downloaded model / my own file), each a row with a title, a
     * one-line description and the SelectedState check — the chosen one
     * is unmistakable. Sub-sections below appear only for their mode.
     */
    private void updatePipeTranslateUi() {
        buildPipeTranslateOptions();
        boolean downloadedMode = pipeTranslateMode == PipelineService.TRANSLATE_GGUF;
        boolean customMode = pipeTranslateMode == PipelineService.TRANSLATE_GGUF_CUSTOM;
        layoutPipeGgufDownloaded.setVisibility(downloadedMode ? View.VISIBLE : View.GONE);
        layoutPipeGgufCustom.setVisibility(customMode ? View.VISIBLE : View.GONE);
        if (downloadedMode) {
            buildPipeGgufDownloadedRows();
        }
        if (customMode) {
            updatePipeCustomGgufInfo();
        }
        // v7.1: current GGUF translation style, when a GGUF mode is on
        // (the style itself is changed in Settings).
        if (downloadedMode || customMode) {
            TextView tvStyle = new TextView(this);
            tvStyle.setText(getString(R.string.gguf_style_format,
                    getString(GgufPromptBuilder.styleNameRes(AppPrefs.getGgufStyle(this)))));
            tvStyle.setTextColor(getColor(R.color.text_secondary));
            tvStyle.setTextSize(13);
            LinearLayout.LayoutParams styleParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            styleParams.topMargin = dp(10);
            tvStyle.setLayoutParams(styleParams);
            containerPipeTranslate.addView(tvStyle);

            TextView tvStyleHint = new TextView(this);
            tvStyleHint.setText(R.string.hint_gguf_style);
            tvStyleHint.setTextColor(getColor(R.color.text_hint));
            tvStyleHint.setTextSize(11);
            LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            hintParams.topMargin = dp(4);
            tvStyleHint.setLayoutParams(hintParams);
            containerPipeTranslate.addView(tvStyleHint);
        }
    }

    private void buildPipeTranslateOptions() {
        containerPipeTranslate.removeAllViews();
        addPipeTranslateOption(R.string.pipe_tr_opt_none,
                R.string.desc_pipe_tr_none,
                PipelineService.TRANSLATE_NONE,
                pipeTranslateMode == PipelineService.TRANSLATE_NONE);
        addPipeTranslateOption(R.string.pipe_tr_opt_google,
                R.string.desc_pipe_tr_google,
                PipelineService.TRANSLATE_MLKIT,
                pipeTranslateMode == PipelineService.TRANSLATE_MLKIT);
        addPipeTranslateOption(R.string.pipe_tr_opt_downloaded,
                R.string.desc_pipe_tr_downloaded,
                PipelineService.TRANSLATE_GGUF,
                pipeTranslateMode == PipelineService.TRANSLATE_GGUF);
        addPipeTranslateOption(R.string.pipe_tr_opt_custom,
                R.string.desc_pipe_tr_custom,
                PipelineService.TRANSLATE_GGUF_CUSTOM,
                pipeTranslateMode == PipelineService.TRANSLATE_GGUF_CUSTOM);
    }

    private void addPipeTranslateOption(int titleRes, int descRes,
                                        final int mode, boolean selected) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(6);
        row.setLayoutParams(rowParams);
        row.setBackground(SelectedState.rowBackground(this, selected));
        row.setOnClickListener(v -> setPipeTranslateMode(mode));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(textsParams);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleRes);
        tvTitle.setTextColor(getColor(R.color.text_primary));
        tvTitle.setTextSize(15);
        tvTitle.setTypeface(tvTitle.getTypeface(), android.graphics.Typeface.BOLD);
        texts.addView(tvTitle);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(descRes);
        tvDesc.setTextColor(getColor(R.color.text_hint));
        tvDesc.setTextSize(11);
        texts.addView(tvDesc);

        row.addView(texts);

        ImageView ivCheck = SelectedState.checkIcon(this);
        ivCheck.setVisibility(selected ? View.VISIBLE : View.GONE);
        row.addView(ivCheck);

        containerPipeTranslate.addView(row);
    }

    /** Sub-list of GGUF models actually downloaded (catalog files, full size). */
    private void buildPipeGgufDownloadedRows() {
        containerPipeGgufDownloaded.removeAllViews();
        File dir = new File(getFilesDir(), "models");
        int downloadedCount = 0;
        for (final GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File file = new File(dir, model.fileName);
            if (!file.exists() || file.length() != model.sizeBytes) {
                continue;
            }
            downloadedCount++;
            boolean selected = model.fileName.equals(selectedPipeGgufDownloaded);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(6);
            row.setLayoutParams(rowParams);
            row.setBackground(SelectedState.rowBackground(this, selected));
            row.setOnClickListener(v -> {
                selectedPipeGgufDownloaded = model.fileName;
                AppPrefs.prefs(this).edit()
                        .putString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, model.fileName).apply();
                buildPipeGgufDownloadedRows();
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
            tvAcc.setText(model.descResId);
            tvAcc.setTextColor(getColor(R.color.text_hint));
            tvAcc.setTextSize(11);
            texts.addView(tvAcc);

            TextView tvStatus = new TextView(this);
            tvStatus.setText(R.string.model_ready_short);
            tvStatus.setTextColor(getColor(R.color.success));
            tvStatus.setTextSize(12);
            texts.addView(tvStatus);

            row.addView(texts);

            ImageView ivCheck = SelectedState.checkIcon(this);
            ivCheck.setVisibility(selected ? View.VISIBLE : View.GONE);
            row.addView(ivCheck);

            containerPipeGgufDownloaded.addView(row);
        }

        boolean noneDownloaded = downloadedCount == 0;
        tvPipeNoDownloadedGguf.setVisibility(noneDownloaded ? View.VISIBLE : View.GONE);
        btnPipeOpenModels.setVisibility(noneDownloaded ? View.VISIBLE : View.GONE);
    }

    private void updatePipeCustomGgufInfo() {
        if (pipeCustomGgufFile != null) {
            tvPipeCustomGgufInfo.setText(getString(R.string.gguf_model_info,
                    pipeCustomGgufFile.getName(),
                    AppPrefs.formatSize(pipeCustomGgufFile.length())));
        } else {
            tvPipeCustomGgufInfo.setText(R.string.gguf_no_model);
        }
        btnPipePickCustomGguf.setEnabled(!pipeGgufCopying);
        if (!pipeGgufCopying) {
            progressPipeGgufCopy.setVisibility(View.GONE);
            tvPipeGgufCopyStatus.setVisibility(View.GONE);
        }
    }

    private void pickPipeCustomGguf() {
        if (pipeGgufCopying) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_CUSTOM_GGUF);
    }

    /** Copy the user's own .gguf into filesDir/models — the pipeline's own key,
     * so the Translate screen's global GGUF file is never touched. */
    private void onPipeCustomGgufPicked(Uri uri) {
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
        String cleanName = AppPrefs.sanitizeFileName(name);
        // Never overwrite a catalog model with a same-named custom file.
        if (GgufModelCatalog.isCatalogFile(cleanName)) {
            cleanName = "custom_" + cleanName;
        }
        File dest = new File(dir, cleanName);

        if (dest.exists() && size > 0 && dest.length() == size) {
            setPipeCustomGgufFile(dest);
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

        pipeGgufCopying = true;
        progressPipeGgufCopy.setMax(100);
        progressPipeGgufCopy.setProgress(0);
        progressPipeGgufCopy.setVisibility(View.VISIBLE);
        tvPipeGgufCopyStatus.setText(getString(R.string.gguf_copying, 0));
        tvPipeGgufCopyStatus.setVisibility(View.VISIBLE);
        btnPipePickCustomGguf.setEnabled(false);
        final long expectedSize = size;
        ioExecutor.execute(() -> copyPipeCustomGguf(uri, dest, expectedSize));
    }

    private void copyPipeCustomGguf(Uri uri, File dest, long expectedSize) {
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
                            progressPipeGgufCopy.setProgress(p);
                            tvPipeGgufCopyStatus.setText(getString(R.string.gguf_copying, p));
                        });
                    }
                }
            }
            out.flush();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            runOnUiThread(() -> {
                pipeGgufCopying = false;
                updatePipeCustomGgufInfo();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        if (expectedSize > 0 && dest.length() != expectedSize) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            runOnUiThread(() -> {
                pipeGgufCopying = false;
                updatePipeCustomGgufInfo();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        runOnUiThread(() -> {
            pipeGgufCopying = false;
            setPipeCustomGgufFile(dest);
            toast(R.string.gguf_copy_done);
        });
    }

    private void setPipeCustomGgufFile(File file) {
        pipeCustomGgufFile = file;
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_PIPE_GGUF_CUSTOM_NAME, file.getName())
                .putLong(AppPrefs.KEY_PIPE_GGUF_CUSTOM_SIZE, file.length())
                .apply();
        updatePipeCustomGgufInfo();
    }

    private long querySize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0) {
                    return cursor.getLong(idx);
                }
            }
        } catch (Exception ignored) {
            // Size is only a nicety; copy proceeds without it.
        }
        return -1;
    }

    private void startPipeline() {
        if (PipelineState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        // v1.1: a new run invalidates previously reviewed patches.
        osPatchPath = null;
        osReviewLaunched = false;
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        WhisperModelCatalog.Model model = WhisperModelCatalog.byFileName(selectedWhisperModel);
        if (model == null) {
            toast(R.string.err_no_whisper_model);
            return;
        }
        if (pipeTranslateMode != PipelineService.TRANSLATE_NONE) {
            String src = effectiveSourceLang();
            if (src.equals(pipeTargetLang)) {
                toast(R.string.err_same_lang);
                return;
            }
        }
        if (pipeTranslateMode == PipelineService.TRANSLATE_MLKIT) {
            String src = effectiveSourceLang();
            if (!isPipeLangReady(src) || !isPipeLangReady(pipeTargetLang)) {
                promptOpenModels();
                return;
            }
        }
        // v6.3: resolve the GGUF file from the chosen source — downloaded
        // catalog model or the user's own file — never the Translate
        // screen's global GGUF file.
        File ggufFile = null;
        String ggufModelId = null;
        if (pipeTranslateMode == PipelineService.TRANSLATE_GGUF) {
            ggufFile = AppPrefs.getPipeGgufDownloadedFile(this);
            if (ggufFile == null) {
                toast(R.string.err_pipe_gguf_no_downloaded);
                return;
            }
            ggufModelId = ggufFile.getName();
        } else if (pipeTranslateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            ggufFile = AppPrefs.getPipeGgufCustomFile(this);
            if (ggufFile == null) {
                toast(R.string.err_pipe_gguf_no_custom);
                return;
            }
            ggufModelId = PipelineService.GGUF_MODEL_CUSTOM;
        }
        requestNotificationPermission();

        Intent intent = new Intent(this, PipelineService.class);
        intent.setAction(PipelineService.ACTION_START_PIPELINE);
        intent.putExtra(PipelineService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(PipelineService.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(PipelineService.EXTRA_MODEL_FILE, model.fileName);
        intent.putExtra(PipelineService.EXTRA_WHISPER_LANG, whisperLang);
        intent.putExtra(PipelineService.EXTRA_TRANSLATE_MODE, pipeTranslateMode);
        // v7: source/target language codes (source = spoken language,
        // "auto" resolves inside the service to the Translate default).
        intent.putExtra(PipelineService.EXTRA_SRC_LANG, effectiveSourceLang());
        intent.putExtra(PipelineService.EXTRA_TGT_LANG, pipeTargetLang);
        intent.putExtra(PipelineService.EXTRA_GGUF_PATH,
                ggufFile != null ? ggufFile.getAbsolutePath() : null);
        intent.putExtra(PipelineService.EXTRA_GGUF_MODEL_ID, ggufModelId);
        intent.putExtra(PipelineService.EXTRA_GGUF_FALLBACK, AppPrefs.ggufFallbackEnabled(this));
        intent.putExtra(PipelineService.EXTRA_PIPE_OUT_NAME,
                SubtitleFileName.sanitize(
                        etPipeOutName.getText() == null ? "" : etPipeOutName.getText().toString(),
                        pipeDefaultOutName()));
        intent.putExtra(PipelineService.EXTRA_PIPE_NOTIFS,
                getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).getBoolean(AppPrefs.KEY_PIPE_NOTIFS, true));
        ContextCompat.startForegroundService(this, intent);
        buildWhisperModelRows();
    }

    private void stopPipeline() {
        if (!PipelineState.INSTANCE.running) {
            return;
        }
        showStopConfirmDialog();
    }

    private void showStopConfirmDialog() {
        if (!PipelineState.INSTANCE.running) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_stop_title)
                .setMessage(R.string.dialog_stop_msg)
                .setPositiveButton(R.string.dialog_stop_yes, (dialog, which) -> doStopPipeline())
                .setNegativeButton(R.string.dialog_stop_no, null)
                .show();
    }

    private void doStopPipeline() {
        if (!PipelineState.INSTANCE.running) {
            return;
        }
        Intent intent = new Intent(this, PipelineService.class);
        intent.setAction(PipelineService.ACTION_STOP);
        startService(intent);
    }

    private void updatePipelineUi() {
        PipelineState state = PipelineState.INSTANCE;
        boolean running = state.running;

        // v1.1 thermal: show the hot-phone dialog while the service waits
        // for a decision, dismiss it when the service moved on (decision
        // made or timeout).
        if (state.thermalHot
                && state.thermalDecision == PipelineState.THERMAL_UNDECIDED
                && !thermalDialogShowing) {
            showThermalDialog();
        } else if (!state.thermalHot && thermalDialogShowing) {
            dismissThermalDialog();
        }

        btnPickVideo.setEnabled(!running);
        btnPipeStart.setEnabled(!running && !pipeGgufCopying);
        btnPipeStop.setVisibility(running ? View.VISIBLE : View.GONE);
        // v6: after a pipeline finishes, offer to attach its SRT to the video.
        boolean attachReady = !running && state.stage == PipelineState.STAGE_DONE
                && !state.downloadOnly
                && state.resultName != null && !state.resultName.isEmpty()
                && videoUri != null;
        btnAttachVideo.setVisibility(attachReady ? View.VISIBLE : View.GONE);
        // v7: same state also enables Edit / Share for the finished SRT.
        btnEditPipe.setVisibility(attachReady ? View.VISIBLE : View.GONE);
        btnSharePipe.setVisibility(attachReady ? View.VISIBLE : View.GONE);

        if (running) {
            progressPipe.setVisibility(View.VISIBLE);
            if (state.progressPct >= 0) {
                progressPipe.setIndeterminate(false);
                progressPipe.setMax(100);
                progressPipe.setProgress(state.progressPct);
            } else {
                progressPipe.setIndeterminate(true);
            }
            String stageLabel = pipeStageText(state.stage);
            String detail = state.progressText.isEmpty()
                    ? stageLabel : stageLabel + " — " + state.progressText;
            tvPipeProgress.setText(detail);
            tvPipeProgress.setVisibility(View.VISIBLE);
            if (state.etaSeconds > 0) {
                tvPipeEta.setText(getString(R.string.eta_format, formatEta(state.etaSeconds)));
                tvPipeEta.setVisibility(View.VISIBLE);
            } else {
                tvPipeEta.setVisibility(View.GONE);
            }
            tvPipeStatus.setVisibility(View.GONE);
        } else {
            progressPipe.setVisibility(View.GONE);
            tvPipeProgress.setVisibility(View.GONE);
            tvPipeEta.setVisibility(View.GONE);
            if (state.stage == PipelineState.STAGE_DONE) {
                if (state.downloadOnly) {
                    tvPipeStatus.setText(R.string.pipe_model_downloaded);
                } else {
                    tvPipeStatus.setText(getString(R.string.save_success, state.resultName));
                }
                tvPipeStatus.setVisibility(View.VISIBLE);
            } else if (state.stage == PipelineState.STAGE_ERROR) {
                tvPipeStatus.setText(state.errorText);
                tvPipeStatus.setVisibility(View.VISIBLE);
            } else if (state.stage == PipelineState.STAGE_CANCELLED) {
                tvPipeStatus.setText(R.string.status_cancelled);
                tvPipeStatus.setVisibility(View.VISIBLE);
            }
        }

        // While downloading, reflect progress inside the model row.
        if (running && state.stage == PipelineState.STAGE_DOWNLOADING
                && !state.modelFileName.isEmpty()) {
            TextView tv = whisperRowStatus.get(state.modelFileName);
            if (tv != null) {
                tv.setText(state.progressText.isEmpty()
                        ? getString(R.string.stage_downloading) : state.progressText);
                tv.setTextColor(getColor(R.color.text_secondary));
            }
        }

        // Refresh model rows when a job finishes (downloaded state changed).
        if (!running && lastPipelineStage != state.stage
                && (state.stage == PipelineState.STAGE_DONE
                || state.stage == PipelineState.STAGE_ERROR
                || state.stage == PipelineState.STAGE_CANCELLED)) {
            buildWhisperModelRows();
            if (pipeTranslateMode == PipelineService.TRANSLATE_GGUF) {
                buildPipeGgufDownloadedRows();
            }
        }
        lastPipelineStage = state.stage;
    }

    private String pipeStageText(int stage) {
        switch (stage) {
            case PipelineState.STAGE_DOWNLOADING:
                return getString(R.string.stage_downloading);
            case PipelineState.STAGE_EXTRACTING:
                return getString(R.string.stage_extracting);
            case PipelineState.STAGE_TRANSCRIBING:
                return getString(R.string.stage_transcribing);
            case PipelineState.STAGE_TRANSLATING:
                return getString(R.string.stage_translating);
            case PipelineState.STAGE_SAVING:
                return getString(R.string.stage_saving);
            default:
                return "";
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this,
                        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }

    private String pipeDefaultOutName() {
        String base = "subtitle";
        if (videoName != null && !videoName.isEmpty()) {
            base = videoName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
        }
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (base.isEmpty()) {
            base = "subtitle";
        }
        String suffix;
        if (pipeTranslateMode != PipelineService.TRANSLATE_NONE) {
            // v7: target-language suffix (e.g. _fa, _de, _ja).
            suffix = "_" + pipeTargetLang;
        } else if (LanguageList.isSupported(whisperLang)) {
            suffix = "_" + whisperLang;
        } else {
            suffix = "_sub";
        }
        return base + suffix + ".srt";
    }

    private void updatePipeOutNameField(boolean force) {
        if (etPipeOutName == null) {
            return;
        }
        if (!force && etPipeOutName.getText() != null
                && etPipeOutName.getText().length() > 0) {
            return;
        }
        etPipeOutName.setText(pipeDefaultOutName());
    }

    private String formatEta(long seconds) {
        if (seconds < 60) {
            return getString(R.string.dur_seconds, (int) seconds);
        }
        if (seconds < 3600) {
            return getString(R.string.dur_minutes, (int) (seconds / 60));
        }
        return getString(R.string.dur_hours_minutes,
                (int) (seconds / 3600), (int) ((seconds % 3600) / 60));
    }

    // v1.1 thermal dialog. Three variants, all with a "Don't show again"
    // checkbox. The dialog NEVER switches the model by itself: only the
    // "switch to a lighter model" button sets THERMAL_SWITCH, and only
    // when a lighter model is actually downloaded. Dismissing the dialog
    // (back press / tap outside) resumes the work as-is.
    private void showThermalDialog() {
        PipelineState state = PipelineState.INSTANCE;
        if (!state.thermalHot || thermalDialogShowing) {
            return;
        }
        // Defense in depth: the service already checks this flag before
        // setting thermalHot, but never show the dialog when the user
        // said "Don't show again".
        if (AppPrefs.thermalDialogHidden(this)) {
            return;
        }
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        layout.setPadding(pad, dp(8), pad, 0);
        TextView tvMsg = new TextView(this);
        tvMsg.setTextColor(getColor(R.color.text_primary));
        tvMsg.setTextSize(15);
        if (state.thermalMlKit) {
            tvMsg.setText(R.string.thermal_msg_mlkit);
        } else if (state.thermalLowerPath != null
                && !state.thermalLowerPath.isEmpty()) {
            tvMsg.setText(R.string.thermal_msg_switch);
        } else {
            tvMsg.setText(R.string.thermal_msg_single);
        }
        layout.addView(tvMsg);
        CheckBox cbDontShow = new CheckBox(this);
        cbDontShow.setText(R.string.thermal_dont_show);
        cbDontShow.setTextColor(getColor(R.color.text_secondary));
        cbDontShow.setTextSize(13);
        cbDontShow.setMinHeight(dp(48));
        LinearLayout.LayoutParams cbParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cbParams.topMargin = dp(16);
        cbDontShow.setLayoutParams(cbParams);
        layout.addView(cbDontShow);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.thermal_title)
                .setView(layout);
        if (state.thermalMlKit) {
            builder.setPositiveButton(R.string.thermal_continue, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                state.thermalDecision = PipelineState.THERMAL_KEEP;
                state.touch();
            });
        } else if (state.thermalLowerPath != null
                && !state.thermalLowerPath.isEmpty()) {
            builder.setPositiveButton(R.string.thermal_lower, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                state.thermalDecision = PipelineState.THERMAL_SWITCH;
                state.touch();
            });
            builder.setNegativeButton(R.string.thermal_keep, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                state.thermalDecision = PipelineState.THERMAL_KEEP;
                state.touch();
            });
        } else {
            builder.setPositiveButton(R.string.thermal_download_lower, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                state.thermalDecision = PipelineState.THERMAL_WAIT_DOWNLOAD;
                state.touch();
                openModelsGgufTab();
            });
            builder.setNegativeButton(R.string.thermal_keep, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                state.thermalDecision = PipelineState.THERMAL_KEEP;
                state.touch();
            });
        }
        thermalDialog = builder.create();
        thermalDialog.setOnDismissListener(d -> {
            thermalDialogShowing = false;
            saveDontShowChoice(cbDontShow);
            if (state.thermalHot
                    && state.thermalDecision == PipelineState.THERMAL_UNDECIDED) {
                state.thermalDecision = PipelineState.THERMAL_KEEP;
                state.touch();
            }
        });
        thermalDialogShowing = true;
        thermalDialog.show();
    }

    private void dismissThermalDialog() {
        if (thermalDialog != null) {
            thermalDialog.dismiss();
        }
        thermalDialogShowing = false;
    }

    private void saveDontShowChoice(CheckBox cb) {
        if (cb != null && cb.isChecked()) {
            AppPrefs.setThermalDialogHidden(this, true);
        }
    }

    private void openModelsGgufTab() {
        Intent intent = new Intent(this, ModelsActivity.class);
        intent.putExtra(ModelsActivity.EXTRA_TAB, ModelsActivity.TAB_GGUF);
        startActivity(intent);
    }

    /** The user came back from the Models screen after tapping
     * "download a lighter model": is one downloaded now? */
    private void onResumeThermalCheck() {
        PipelineState state = PipelineState.INSTANCE;
        if (!state.running || !state.thermalHot
                || state.thermalDecision != PipelineState.THERMAL_WAIT_DOWNLOAD) {
            return;
        }
        File current = currentPipeGgufFile();
        if (current == null) {
            state.thermalDecision = PipelineState.THERMAL_KEEP;
            state.thermalHot = false;
            state.touch();
            return;
        }
        GgufModelCatalog.Model lower = DeviceScan.lowerModelThan(
                this, current.getName(), current.length());
        if (lower != null) {
            state.thermalLowerPath = new File(
                    new File(getFilesDir(), "models"), lower.fileName)
                    .getAbsolutePath();
            state.thermalDecision = PipelineState.THERMAL_UNDECIDED;
            state.touch();
            showThermalDialog();
        } else {
            state.thermalDecision = PipelineState.THERMAL_KEEP;
            state.thermalHot = false;
            state.touch();
            toast(R.string.thermal_wait_download);
        }
    }

    private File currentPipeGgufFile() {
        if (pipeTranslateMode == PipelineService.TRANSLATE_GGUF) {
            return AppPrefs.getPipeGgufDownloadedFile(this);
        }
        if (pipeTranslateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return AppPrefs.getPipeGgufCustomFile(this);
        }
        return null;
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final Runnable pipelinePoller = new Runnable() {
        @Override
        public void run() {
            PipelineState state = PipelineState.INSTANCE;
            if (state.version != lastSeenStateVersion) {
                lastSeenStateVersion = state.version;
                updatePipelineUi();
            }
            // v1.1: on-screen job progress / review launch.
            OnScreenState os = OnScreenState.INSTANCE;
            if (os.version != lastSeenOsVersion) {
                lastSeenOsVersion = os.version;
                updateOsUi();
            }
            pollHandler.postDelayed(this, 500);
        }
    };
}
