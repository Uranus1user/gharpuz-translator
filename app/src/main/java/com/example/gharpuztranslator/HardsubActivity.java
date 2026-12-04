package com.example.gharpuztranslator;

import android.Manifest;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.button.MaterialButton;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hardsub translate &amp; cover screen (v1.1): pick a video whose subtitles
 * are burned into the picture, read them with a quick sample, run the
 * full OCR + translation, review / edit the subtitle, then burn cover
 * patches with the translation over the original texts.
 * The work itself runs in HardsubService; this screen polls HardsubState.
 */
public class HardsubActivity extends AppCompatActivity {

    /** Intent extra: open the app and show the hardsub stop-confirm dialog. */
    public static final String EXTRA_CONFIRM_STOP = "hs_confirm_stop";

    private static final int REQ_PICK_VIDEO = 3101;
    private static final int REQ_PICK_FOLDER = 3102;
    private static final int REQ_NOTIFICATIONS = 3103;

    // Views
    private MaterialButton btnHsPickVideo;
    private TextView tvHsVideoName;
    private Spinner spHsSrcLang;
    private Spinner spHsTgtLang;
    private MaterialButton btnHsEngineMlkit;
    private MaterialButton btnHsEngineGguf;
    private LinearLayout layoutHsGguf;
    private Spinner spHsGgufModel;
    private TextView tvHsNoGguf;
    private MaterialButton btnHsOpenModels;
    private TextView tvHsGgufInfo;
    private SeekBar seekHsOpacity;
    private TextView tvHsOpacityValue;
    private MaterialButton btnHsBoxBlack;
    private MaterialButton btnHsBoxWhite;
    private MaterialButton btnHsTextWhite;
    private MaterialButton btnHsTextYellow;
    private MaterialButton btnHsTextCyan;
    private MaterialButton btnHsTextBlack;
    private Spinner spHsFont;
    private MaterialButton btnHsPosAuto;
    private MaterialButton btnHsPosBottom;
    private MaterialButton btnHsPosTop;
    private TextView tvHsFolderName;
    private MaterialButton btnHsPickFolder;
    private MaterialButton btnHsSample;
    private MaterialButton btnHsFull;
    private MaterialButton btnHsEditor;
    private MaterialButton btnHsBurn;
    private MaterialButton btnHsStop;
    private TextView tvHsStage;
    private ProgressBar progressHs;
    private TextView tvHsProgress;
    private TextView tvHsEta;
    private LinearLayout layoutHsSample;
    private TextView tvHsSampleCount;
    private TextView tvHsSamplePreview;
    private TextView tvHsStatus;
    private LinearLayout layoutHsResult;
    private TextView tvHsResult;
    private MaterialButton btnHsOpenResult;
    private MaterialButton btnHsShareResult;
    private TextView tvHsError;

    // State (persisted in AppPrefs where it is an option)
    private Uri videoUri;
    private String videoName = "";
    private String srcLang = "en";
    private String tgtLang = "fa";
    private int translateMode = PipelineService.TRANSLATE_MLKIT;
    private int opacity = 90;
    private String boxColor = AppPrefs.HS_BOX_BLACK;
    private String textColor = AppPrefs.HS_TEXT_WHITE;
    private String font = AttachService.FONT_VAZIRMATN;
    private int position = AppPrefs.HS_POS_AUTO;
    private Uri outFolderUri;
    private String outFolderName = "";
    /** True while the dropdowns are being filled programmatically. */
    private boolean updatingSpinners = false;
    /** Languages whose ML Kit model is downloaded (English is built-in). */
    private final Set<String> downloadedLangs = new HashSet<>();
    /** Downloaded catalog GGUF models, in spinner order. */
    private final List<GgufModelCatalog.Model> ggufModels = new ArrayList<>();
    private String selectedGgufDownloaded = "";
    private File customGgufFile;

    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private long lastSeenStateVersion = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_hardsub);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.groupCollapsible(this, R.string.hs_opacity_title, R.id.tvHsFolderTitle,
                R.string.ui_cover_style, "hs_style", false);
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnHsPickVideo = findViewById(R.id.btnHsPickVideo);
        tvHsVideoName = findViewById(R.id.tvHsVideoName);
        spHsSrcLang = findViewById(R.id.spHsSrcLang);
        spHsTgtLang = findViewById(R.id.spHsTgtLang);
        btnHsEngineMlkit = findViewById(R.id.btnHsEngineMlkit);
        btnHsEngineGguf = findViewById(R.id.btnHsEngineGguf);
        layoutHsGguf = findViewById(R.id.layoutHsGguf);
        spHsGgufModel = findViewById(R.id.spHsGgufModel);
        tvHsNoGguf = findViewById(R.id.tvHsNoGguf);
        btnHsOpenModels = findViewById(R.id.btnHsOpenModels);
        tvHsGgufInfo = findViewById(R.id.tvHsGgufInfo);
        seekHsOpacity = findViewById(R.id.seekHsOpacity);
        tvHsOpacityValue = findViewById(R.id.tvHsOpacityValue);
        btnHsBoxBlack = findViewById(R.id.btnHsBoxBlack);
        btnHsBoxWhite = findViewById(R.id.btnHsBoxWhite);
        btnHsTextWhite = findViewById(R.id.btnHsTextWhite);
        btnHsTextYellow = findViewById(R.id.btnHsTextYellow);
        btnHsTextCyan = findViewById(R.id.btnHsTextCyan);
        btnHsTextBlack = findViewById(R.id.btnHsTextBlack);
        spHsFont = findViewById(R.id.spHsFont);
        btnHsPosAuto = findViewById(R.id.btnHsPosAuto);
        btnHsPosBottom = findViewById(R.id.btnHsPosBottom);
        btnHsPosTop = findViewById(R.id.btnHsPosTop);
        tvHsFolderName = findViewById(R.id.tvHsFolderName);
        btnHsPickFolder = findViewById(R.id.btnHsPickFolder);
        btnHsSample = findViewById(R.id.btnHsSample);
        btnHsFull = findViewById(R.id.btnHsFull);
        btnHsEditor = findViewById(R.id.btnHsEditor);
        btnHsBurn = findViewById(R.id.btnHsBurn);
        btnHsStop = findViewById(R.id.btnHsStop);
        tvHsStage = findViewById(R.id.tvHsStage);
        progressHs = findViewById(R.id.progressHs);
        tvHsProgress = findViewById(R.id.tvHsProgress);
        tvHsEta = findViewById(R.id.tvHsEta);
        layoutHsSample = findViewById(R.id.layoutHsSample);
        tvHsSampleCount = findViewById(R.id.tvHsSampleCount);
        tvHsSamplePreview = findViewById(R.id.tvHsSamplePreview);
        tvHsStatus = findViewById(R.id.tvHsStatus);
        layoutHsResult = findViewById(R.id.layoutHsResult);
        tvHsResult = findViewById(R.id.tvHsResult);
        btnHsOpenResult = findViewById(R.id.btnHsOpenResult);
        btnHsShareResult = findViewById(R.id.btnHsShareResult);
        tvHsError = findViewById(R.id.tvHsError);

        restoreOptions();

        btnHsPickVideo.setOnClickListener(v -> pickVideo());
        btnHsPickFolder.setOnClickListener(v -> pickFolder());
        btnHsOpenModels.setOnClickListener(v -> openModelsGguf());

        btnHsEngineMlkit.setCheckable(true);
        btnHsEngineGguf.setCheckable(true);
        btnHsEngineMlkit.setOnClickListener(v -> setTranslateMode(PipelineService.TRANSLATE_MLKIT));
        btnHsEngineGguf.setOnClickListener(v -> setGgufEngine());

        btnHsBoxBlack.setCheckable(true);
        btnHsBoxWhite.setCheckable(true);
        btnHsBoxBlack.setOnClickListener(v -> setBoxColor(AppPrefs.HS_BOX_BLACK));
        btnHsBoxWhite.setOnClickListener(v -> setBoxColor(AppPrefs.HS_BOX_WHITE));

        btnHsTextWhite.setCheckable(true);
        btnHsTextYellow.setCheckable(true);
        btnHsTextCyan.setCheckable(true);
        btnHsTextBlack.setCheckable(true);
        btnHsTextWhite.setOnClickListener(v -> setTextColor(AppPrefs.HS_TEXT_WHITE));
        btnHsTextYellow.setOnClickListener(v -> setTextColor(AppPrefs.HS_TEXT_YELLOW));
        btnHsTextCyan.setOnClickListener(v -> setTextColor(AppPrefs.HS_TEXT_CYAN));
        btnHsTextBlack.setOnClickListener(v -> setTextColor(AppPrefs.HS_TEXT_BLACK));

        btnHsPosAuto.setCheckable(true);
        btnHsPosBottom.setCheckable(true);
        btnHsPosTop.setCheckable(true);
        btnHsPosAuto.setOnClickListener(v -> setPosition(AppPrefs.HS_POS_AUTO));
        btnHsPosBottom.setOnClickListener(v -> setPosition(AppPrefs.HS_POS_BOTTOM));
        btnHsPosTop.setOnClickListener(v -> setPosition(AppPrefs.HS_POS_TOP));

        seekHsOpacity.setMax(100);
        seekHsOpacity.setProgress(opacity);
        seekHsOpacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                opacity = progress;
                tvHsOpacityValue.setText(getString(R.string.percent_format, opacity));
                if (fromUser) {
                    AppPrefs.prefs(HardsubActivity.this).edit()
                            .putInt(AppPrefs.KEY_HS_OPACITY, opacity).apply();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        setupLangSpinners();
        setupFontSpinner();
        setupGgufSpinner();

        btnHsSample.setOnClickListener(v -> startSample());
        btnHsFull.setOnClickListener(v -> startFull());
        btnHsEditor.setOnClickListener(v -> openEditor());
        btnHsBurn.setOnClickListener(v -> startBurn());
        btnHsStop.setOnClickListener(v -> showStopConfirmDialog());
        btnHsOpenResult.setOnClickListener(v -> openResult());
        btnHsShareResult.setOnClickListener(v -> shareResult());

        updateVideoUi();
        updateFolderUi();
        buildGgufUi();
        applyOptionsUi();
        updateUi();
        checkModels();
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            getIntent().removeExtra(EXTRA_CONFIRM_STOP);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (HardsubState.INSTANCE.running) {
                    showStopConfirmDialog();
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastSeenStateVersion = -1;
        pollHandler.removeCallbacks(hardsubPoller);
        pollHandler.post(hardsubPoller);
        // Models may have been downloaded while away.
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        selectedGgufDownloaded = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, "");
        buildGgufUi();
        applyOptionsUi();
        checkModels();
        updateUi();
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(hardsubPoller);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            intent.removeExtra(EXTRA_CONFIRM_STOP);
            if (HardsubState.INSTANCE.running) {
                showStopConfirmDialog();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_PICK_VIDEO) {
            onVideoPicked(data.getData());
        } else if (requestCode == REQ_PICK_FOLDER) {
            onFolderPicked(data.getData());
        }
    }

    // ------------------------------------------------------------------ input

    private void restoreOptions() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        srcLang = prefs.getString(AppPrefs.KEY_HS_SRC_LANG, "en");
        if (!LanguageList.isSupported(srcLang)) {
            srcLang = "en";
        }
        tgtLang = prefs.getString(AppPrefs.KEY_HS_TGT_LANG, "fa");
        if (!LanguageList.isSupported(tgtLang)) {
            tgtLang = "fa";
        }
        translateMode = prefs.getInt(AppPrefs.KEY_HS_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        if (translateMode != PipelineService.TRANSLATE_MLKIT
                && translateMode != PipelineService.TRANSLATE_GGUF
                && translateMode != PipelineService.TRANSLATE_GGUF_CUSTOM) {
            translateMode = PipelineService.TRANSLATE_MLKIT;
        }
        opacity = AppPrefs.hsOpacity(this);
        boxColor = prefs.getString(AppPrefs.KEY_HS_BOX_COLOR, AppPrefs.HS_BOX_BLACK);
        if (!AppPrefs.HS_BOX_WHITE.equals(boxColor)) {
            boxColor = AppPrefs.HS_BOX_BLACK;
        }
        textColor = prefs.getString(AppPrefs.KEY_HS_TEXT_COLOR, AppPrefs.HS_TEXT_WHITE);
        if (!AppPrefs.HS_TEXT_YELLOW.equals(textColor)
                && !AppPrefs.HS_TEXT_CYAN.equals(textColor)
                && !AppPrefs.HS_TEXT_BLACK.equals(textColor)) {
            textColor = AppPrefs.HS_TEXT_WHITE;
        }
        font = prefs.getString(AppPrefs.KEY_HS_FONT, AttachService.FONT_VAZIRMATN);
        if (!AttachService.isKnownFont(font)) {
            font = AttachService.FONT_VAZIRMATN;
        }
        position = prefs.getInt(AppPrefs.KEY_HS_POSITION, AppPrefs.HS_POS_AUTO);
        if (position != AppPrefs.HS_POS_BOTTOM && position != AppPrefs.HS_POS_TOP) {
            position = AppPrefs.HS_POS_AUTO;
        }
        selectedGgufDownloaded = prefs.getString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, "");
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        String savedUri = prefs.getString(AppPrefs.KEY_HS_VIDEO_URI, null);
        if (savedUri != null && !savedUri.isEmpty()) {
            videoUri = Uri.parse(savedUri);
            videoName = prefs.getString(AppPrefs.KEY_HS_VIDEO_NAME, "");
            if (videoName == null) {
                videoName = "";
            }
        }
        String folder = prefs.getString(AppPrefs.KEY_ATTACH_OUT_FOLDER, null);
        if (folder != null && !folder.isEmpty()) {
            outFolderUri = Uri.parse(folder);
            outFolderName = folderNameFromUri(outFolderUri);
        }
    }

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
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_HS_VIDEO_URI, uri.toString())
                .putString(AppPrefs.KEY_HS_VIDEO_NAME, videoName)
                .apply();
        // A new video makes any old sample / review / result stale:
        // clear it so old boxes can never be burned onto the wrong video.
        if (!HardsubState.INSTANCE.running) {
            HardsubState.INSTANCE.reset();
        }
        updateVideoUi();
        updateUi();
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(intent, REQ_PICK_FOLDER);
    }

    private void onFolderPicked(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {
            // Without a persistable grant the folder still works this run.
        }
        outFolderUri = uri;
        outFolderName = folderNameFromUri(uri);
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_ATTACH_OUT_FOLDER, uri.toString()).apply();
        updateFolderUi();
    }

    private String folderNameFromUri(Uri uri) {
        if (uri == null) {
            return "";
        }
        try {
            DocumentFile doc = DocumentFile.fromTreeUri(this, uri);
            if (doc != null && doc.getName() != null) {
                return doc.getName();
            }
        } catch (Exception ignored) {
            // A stale folder Uri must not crash the screen on reopen.
        }
        String name = queryDisplayName(uri);
        if (!name.isEmpty()) {
            return name;
        }
        String last = uri.getLastPathSegment();
        return last == null ? "" : last;
    }

    // ------------------------------------------------------------------ options

    private void setupLangSpinners() {
        updatingSpinners = true;
        spHsSrcLang.setAdapter(LanguageList.adapter(this));
        spHsSrcLang.setSelection(langSelection(srcLang));
        spHsTgtLang.setAdapter(LanguageList.adapter(this));
        spHsTgtLang.setSelection(langSelection(tgtLang));
        updatingSpinners = false;
        spHsSrcLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinners) {
                    return;
                }
                String code = LanguageList.codeAt(pos);
                if (code != null && !code.equals(srcLang)) {
                    srcLang = code;
                    AppPrefs.prefs(HardsubActivity.this).edit()
                            .putString(AppPrefs.KEY_HS_SRC_LANG, srcLang).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        spHsTgtLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinners) {
                    return;
                }
                String code = LanguageList.codeAt(pos);
                if (code != null && !code.equals(tgtLang)) {
                    tgtLang = code;
                    AppPrefs.prefs(HardsubActivity.this).edit()
                            .putString(AppPrefs.KEY_HS_TGT_LANG, tgtLang).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private int langSelection(String code) {
        int index = LanguageList.indexOf(code);
        return index >= 0 ? index : 0;
    }

    /** Hardsub font dropdown (Vazirmatn / Samim / Shabnam / Sahel / System). */
    private void setupFontSpinner() {
        updatingSpinners = true;
        String[] labels = {
                getString(R.string.attach_font_vazir),
                getString(R.string.attach_font_samim),
                getString(R.string.attach_font_shabnam),
                getString(R.string.attach_font_sahel),
                getString(R.string.attach_font_system)};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spHsFont.setAdapter(adapter);
        spHsFont.setSelection(fontPosition(font));
        updatingSpinners = false;
        spHsFont.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinners) {
                    return;
                }
                setFont(fontForPosition(pos));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private static int fontPosition(String fontKey) {
        if (AttachService.FONT_SAMIM.equals(fontKey)) {
            return 1;
        }
        if (AttachService.FONT_SHABNAM.equals(fontKey)) {
            return 2;
        }
        if (AttachService.FONT_SAHEL.equals(fontKey)) {
            return 3;
        }
        if (AttachService.FONT_SYSTEM.equals(fontKey)) {
            return 4;
        }
        return 0;
    }

    private static String fontForPosition(int pos) {
        switch (pos) {
            case 1:
                return AttachService.FONT_SAMIM;
            case 2:
                return AttachService.FONT_SHABNAM;
            case 3:
                return AttachService.FONT_SAHEL;
            case 4:
                return AttachService.FONT_SYSTEM;
            default:
                return AttachService.FONT_VAZIRMATN;
        }
    }

    private void setupGgufSpinner() {
        spHsGgufModel.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinners) {
                    return;
                }
                onGgufSpinnerSelected(pos);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /**
     * GGUF model dropdown: downloaded catalog models (full size only,
     * same check as PipelineActivity) plus the user's own file as a
     * "custom" entry when one was picked before.
     */
    private void buildGgufUi() {
        ggufModels.clear();
        File dir = new File(getFilesDir(), "models");
        for (GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File file = new File(dir, model.fileName);
            if (file.exists() && file.length() == model.sizeBytes) {
                ggufModels.add(model);
            }
        }
        boolean hasCustom = customGgufFile != null;
        // Keep the mode in sync with what actually exists, so the
        // spinner selection and the start-time validation agree.
        if (translateMode == PipelineService.TRANSLATE_GGUF
                && ggufModels.isEmpty() && hasCustom) {
            translateMode = PipelineService.TRANSLATE_GGUF_CUSTOM;
            AppPrefs.prefs(this).edit()
                    .putInt(AppPrefs.KEY_HS_TRANSLATE_MODE, translateMode).apply();
        } else if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM
                && !hasCustom && !ggufModels.isEmpty()) {
            translateMode = PipelineService.TRANSLATE_GGUF;
            AppPrefs.prefs(this).edit()
                    .putInt(AppPrefs.KEY_HS_TRANSLATE_MODE, translateMode).apply();
        }
        boolean noneAvailable = ggufModels.isEmpty() && !hasCustom;
        spHsGgufModel.setVisibility(noneAvailable ? View.GONE : View.VISIBLE);
        tvHsNoGguf.setVisibility(noneAvailable ? View.VISIBLE : View.GONE);
        btnHsOpenModels.setVisibility(noneAvailable ? View.VISIBLE : View.GONE);
        if (!noneAvailable) {
            List<String> labels = new ArrayList<>();
            for (GgufModelCatalog.Model model : ggufModels) {
                labels.add(getString(R.string.model_name_size,
                        model.displayName, AppPrefs.formatSize(model.sizeBytes)));
            }
            if (hasCustom) {
                labels.add(getString(R.string.pipe_tr_opt_custom));
            }
            updatingSpinners = true;
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                    R.layout.item_spinner, labels);
            adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
            spHsGgufModel.setAdapter(adapter);
            spHsGgufModel.setSelection(ggufSelection());
            updatingSpinners = false;
        }
        updateGgufInfo();
    }

    private int ggufSelection() {
        if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM
                && customGgufFile != null) {
            return ggufModels.size();
        }
        for (int i = 0; i < ggufModels.size(); i++) {
            if (ggufModels.get(i).fileName.equals(selectedGgufDownloaded)) {
                return i;
            }
        }
        return 0;
    }

    private void onGgufSpinnerSelected(int pos) {
        // The spinner is hidden while the ML Kit engine is on, so a
        // callback in that state can only be a programmatic refill —
        // never let it switch the engine by itself.
        if (translateMode == PipelineService.TRANSLATE_MLKIT) {
            return;
        }
        if (pos >= ggufModels.size()) {
            // The custom entry (only present when a custom file exists).
            if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
                return;
            }
            translateMode = PipelineService.TRANSLATE_GGUF_CUSTOM;
        } else {
            GgufModelCatalog.Model model = ggufModels.get(pos);
            if (translateMode == PipelineService.TRANSLATE_GGUF
                    && model.fileName.equals(selectedGgufDownloaded)) {
                return;
            }
            selectedGgufDownloaded = model.fileName;
            AppPrefs.prefs(this).edit()
                    .putString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, model.fileName).apply();
            translateMode = PipelineService.TRANSLATE_GGUF;
        }
        AppPrefs.prefs(this).edit()
                .putInt(AppPrefs.KEY_HS_TRANSLATE_MODE, translateMode).apply();
        updateGgufInfo();
        applyOptionsUi();
    }

    private void updateGgufInfo() {
        File file = null;
        if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            file = customGgufFile;
        } else if (translateMode == PipelineService.TRANSLATE_GGUF) {
            file = AppPrefs.getPipeGgufDownloadedFile(this);
        }
        if (file != null) {
            tvHsGgufInfo.setText(getString(R.string.gguf_model_info,
                    file.getName(), AppPrefs.formatSize(file.length())));
        } else {
            tvHsGgufInfo.setText(R.string.gguf_no_model);
        }
    }

    private void setTranslateMode(int mode) {
        translateMode = mode;
        AppPrefs.prefs(this).edit()
                .putInt(AppPrefs.KEY_HS_TRANSLATE_MODE, translateMode).apply();
        applyOptionsUi();
    }

    /** GGUF engine button: downloaded model when one exists, else the custom file. */
    private void setGgufEngine() {
        if (translateMode == PipelineService.TRANSLATE_MLKIT) {
            if (!ggufModels.isEmpty()) {
                translateMode = PipelineService.TRANSLATE_GGUF;
                if (AppPrefs.getPipeGgufDownloadedFile(this) == null) {
                    selectedGgufDownloaded = ggufModels.get(0).fileName;
                    AppPrefs.prefs(this).edit()
                            .putString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED,
                                    selectedGgufDownloaded).apply();
                }
            } else if (customGgufFile != null) {
                translateMode = PipelineService.TRANSLATE_GGUF_CUSTOM;
            } else {
                translateMode = PipelineService.TRANSLATE_GGUF;
            }
            AppPrefs.prefs(this).edit()
                    .putInt(AppPrefs.KEY_HS_TRANSLATE_MODE, translateMode).apply();
            buildGgufUi();
        }
        applyOptionsUi();
    }

    private void setBoxColor(String color) {
        boxColor = color;
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_HS_BOX_COLOR, boxColor).apply();
        applyOptionsUi();
    }

    private void setTextColor(String color) {
        textColor = color;
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_HS_TEXT_COLOR, textColor).apply();
        applyOptionsUi();
    }

    private void setFont(String fontKey) {
        font = fontKey;
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_HS_FONT, font).apply();
        applyOptionsUi();
    }

    private void setPosition(int pos) {
        position = pos;
        AppPrefs.prefs(this).edit()
                .putInt(AppPrefs.KEY_HS_POSITION, position).apply();
        applyOptionsUi();
    }

    /** One visible selected-state pattern for every option on this screen. */
    private void applyOptionsUi() {
        boolean gguf = translateMode != PipelineService.TRANSLATE_MLKIT;
        SelectedState.applyButton(btnHsEngineMlkit, this, !gguf);
        SelectedState.applyButton(btnHsEngineGguf, this, gguf);
        layoutHsGguf.setVisibility(gguf ? View.VISIBLE : View.GONE);
        SelectedState.applyButton(btnHsBoxBlack, this, AppPrefs.HS_BOX_BLACK.equals(boxColor));
        SelectedState.applyButton(btnHsBoxWhite, this, AppPrefs.HS_BOX_WHITE.equals(boxColor));
        SelectedState.applyButton(btnHsTextWhite, this, AppPrefs.HS_TEXT_WHITE.equals(textColor));
        SelectedState.applyButton(btnHsTextYellow, this, AppPrefs.HS_TEXT_YELLOW.equals(textColor));
        SelectedState.applyButton(btnHsTextCyan, this, AppPrefs.HS_TEXT_CYAN.equals(textColor));
        SelectedState.applyButton(btnHsTextBlack, this, AppPrefs.HS_TEXT_BLACK.equals(textColor));
        SelectedState.applyButton(btnHsPosAuto, this, position == AppPrefs.HS_POS_AUTO);
        SelectedState.applyButton(btnHsPosBottom, this, position == AppPrefs.HS_POS_BOTTOM);
        SelectedState.applyButton(btnHsPosTop, this, position == AppPrefs.HS_POS_TOP);
        updatingSpinners = true;
        spHsSrcLang.setSelection(langSelection(srcLang));
        spHsTgtLang.setSelection(langSelection(tgtLang));
        spHsFont.setSelection(fontPosition(font));
        updatingSpinners = false;
        if (seekHsOpacity.getProgress() != opacity) {
            seekHsOpacity.setProgress(opacity);
        }
        tvHsOpacityValue.setText(getString(R.string.percent_format, opacity));
    }

    private void updateVideoUi() {
        if (videoUri == null) {
            tvHsVideoName.setText(R.string.no_video_selected);
        } else {
            tvHsVideoName.setText(getString(R.string.video_info,
                    videoName.isEmpty() ? "video" : videoName));
        }
    }

    private void updateFolderUi() {
        if (outFolderUri == null) {
            tvHsFolderName.setText(R.string.attach_no_folder);
        } else {
            tvHsFolderName.setText(getString(R.string.attach_folder_info,
                    outFolderName.isEmpty() ? "…" : outFolderName));
        }
    }

    // ------------------------------------------------------------------ models

    /** Which ML Kit models are downloaded (English is built-in). */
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

    private boolean isLangReady(String code) {
        return "en".equals(code) || downloadedLangs.contains(code);
    }

    /** An ML Kit model is missing: offer to open ModelsActivity on it. */
    private void promptOpenModels() {
        String missing = null;
        if (!isLangReady(srcLang)) {
            missing = srcLang;
        } else if (!isLangReady(tgtLang)) {
            missing = tgtLang;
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

    private void openModelsGguf() {
        Intent intent = new Intent(this, ModelsActivity.class);
        intent.putExtra(ModelsActivity.EXTRA_TAB, ModelsActivity.TAB_GGUF);
        startActivity(intent);
    }

    // ------------------------------------------------------------------ run

    private Intent buildServiceIntent(String action, File ggufFile, String ggufModelId) {
        Intent intent = new Intent(this, HardsubService.class);
        intent.setAction(action);
        intent.putExtra(HardsubService.EXTRA_VIDEO_URI,
                videoUri == null ? null : videoUri.toString());
        intent.putExtra(HardsubService.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(HardsubService.EXTRA_SRC_LANG, srcLang);
        intent.putExtra(HardsubService.EXTRA_TGT_LANG, tgtLang);
        intent.putExtra(HardsubService.EXTRA_TRANSLATE_MODE, translateMode);
        intent.putExtra(HardsubService.EXTRA_GGUF_PATH,
                ggufFile != null ? ggufFile.getAbsolutePath() : null);
        intent.putExtra(HardsubService.EXTRA_GGUF_MODEL_ID, ggufModelId);
        intent.putExtra(HardsubService.EXTRA_OPACITY, opacity);
        intent.putExtra(HardsubService.EXTRA_BOX_COLOR, boxColor);
        intent.putExtra(HardsubService.EXTRA_TEXT_COLOR, textColor);
        intent.putExtra(HardsubService.EXTRA_FONT, font);
        intent.putExtra(HardsubService.EXTRA_POSITION, position);
        return intent;
    }

    /** Quiet GGUF resolution for sample / burn (no validation dialogs). */
    private File quietGgufFile() {
        if (translateMode == PipelineService.TRANSLATE_GGUF) {
            return AppPrefs.getPipeGgufDownloadedFile(this);
        }
        if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return AppPrefs.getPipeGgufCustomFile(this);
        }
        return null;
    }

    private String quietGgufModelId(File ggufFile) {
        if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            return PipelineService.GGUF_MODEL_CUSTOM;
        }
        return ggufFile != null ? ggufFile.getName() : null;
    }

    private void startSample() {
        if (HardsubState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        requestNotificationPermission();
        File ggufFile = quietGgufFile();
        ContextCompat.startForegroundService(this, buildServiceIntent(
                HardsubService.ACTION_SAMPLE, ggufFile, quietGgufModelId(ggufFile)));
        updateUi();
    }

    private void startFull() {
        if (HardsubState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        File ggufFile = null;
        String ggufModelId = null;
        // Same source/target language needs no translation engine at all
        // (the service keeps the read texts as they are).
        if (!srcLang.equals(tgtLang)) {
            if (translateMode == PipelineService.TRANSLATE_MLKIT) {
                if (!isLangReady(srcLang) || !isLangReady(tgtLang)) {
                    promptOpenModels();
                    return;
                }
            } else if (translateMode == PipelineService.TRANSLATE_GGUF) {
                ggufFile = AppPrefs.getPipeGgufDownloadedFile(this);
                if (ggufFile == null) {
                    toast(R.string.err_pipe_gguf_no_downloaded);
                    openModelsGguf();
                    return;
                }
                ggufModelId = ggufFile.getName();
            } else if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
                ggufFile = AppPrefs.getPipeGgufCustomFile(this);
                if (ggufFile == null) {
                    toast(R.string.err_pipe_gguf_no_custom);
                    openModelsGguf();
                    return;
                }
                ggufModelId = PipelineService.GGUF_MODEL_CUSTOM;
            }
        }
        requestNotificationPermission();
        ContextCompat.startForegroundService(this, buildServiceIntent(
                HardsubService.ACTION_FULL, ggufFile, ggufModelId));
        updateUi();
    }

    private void startBurn() {
        if (HardsubState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        HardsubState state = HardsubState.INSTANCE;
        // REVIEW_READY or DONE (re-burn with tweaked cover settings).
        if ((state.stage != HardsubState.STAGE_REVIEW_READY
                && state.stage != HardsubState.STAGE_DONE)
                || state.reviewSrtPath == null || state.reviewSrtPath.isEmpty()
                || !new File(state.reviewSrtPath).exists()) {
            toast(R.string.hs_err_no_review);
            return;
        }
        if (outFolderUri == null) {
            toast(R.string.err_attach_out_folder);
            return;
        }
        requestNotificationPermission();
        File ggufFile = quietGgufFile();
        ContextCompat.startForegroundService(this, buildServiceIntent(
                HardsubService.ACTION_BURN, ggufFile, quietGgufModelId(ggufFile)));
        updateUi();
    }

    private void showStopConfirmDialog() {
        if (!HardsubState.INSTANCE.running) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_stop_title)
                .setMessage(R.string.dialog_stop_msg)
                .setPositiveButton(R.string.dialog_stop_yes, (dialog, which) -> doStop())
                .setNegativeButton(R.string.dialog_stop_no, null)
                .show();
    }

    private void doStop() {
        if (!HardsubState.INSTANCE.running) {
            return;
        }
        Intent intent = new Intent(this, HardsubService.class);
        intent.setAction(HardsubService.ACTION_STOP);
        startService(intent);
    }

    private void openEditor() {
        HardsubState state = HardsubState.INSTANCE;
        if (state.reviewSrtPath == null || state.reviewSrtPath.isEmpty()
                || !new File(state.reviewSrtPath).exists()) {
            toast(R.string.hs_err_no_review);
            return;
        }
        Intent intent = new Intent(this, SubtitleEditorActivity.class);
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_PATH, state.reviewSrtPath);
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_NAME,
                new File(state.reviewSrtPath).getName());
        startActivity(intent);
    }

    private void openResult() {
        HardsubState state = HardsubState.INSTANCE;
        if (state.resultUri == null || state.resultUri.isEmpty()) {
            toast(R.string.hs_err_open_failed);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(Uri.parse(state.resultUri), "video/mp4");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (Exception e) {
            toast(R.string.hs_err_open_failed);
        }
    }

    private void shareResult() {
        HardsubState state = HardsubState.INSTANCE;
        if (state.resultUri == null || state.resultUri.isEmpty()) {
            toast(R.string.err_share_failed);
            return;
        }
        Uri uri = Uri.parse(state.resultUri);
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("video/mp4");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.setClipData(ClipData.newRawUri("", uri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent,
                    getString(R.string.hs_share_video_title)));
        } catch (Exception e) {
            toast(R.string.err_share_failed);
        }
    }

    // ------------------------------------------------------------------ ui sync

    private void setInputsEnabled(boolean enabled) {
        btnHsPickVideo.setEnabled(enabled);
        spHsSrcLang.setEnabled(enabled);
        spHsTgtLang.setEnabled(enabled);
        btnHsEngineMlkit.setEnabled(enabled);
        btnHsEngineGguf.setEnabled(enabled);
        spHsGgufModel.setEnabled(enabled);
        btnHsOpenModels.setEnabled(enabled);
        seekHsOpacity.setEnabled(enabled);
        btnHsBoxBlack.setEnabled(enabled);
        btnHsBoxWhite.setEnabled(enabled);
        btnHsTextWhite.setEnabled(enabled);
        btnHsTextYellow.setEnabled(enabled);
        btnHsTextCyan.setEnabled(enabled);
        btnHsTextBlack.setEnabled(enabled);
        spHsFont.setEnabled(enabled);
        btnHsPosAuto.setEnabled(enabled);
        btnHsPosBottom.setEnabled(enabled);
        btnHsPosTop.setEnabled(enabled);
        btnHsPickFolder.setEnabled(enabled);
        btnHsSample.setEnabled(enabled);
        btnHsFull.setEnabled(enabled);
        btnHsEditor.setEnabled(enabled);
        btnHsBurn.setEnabled(enabled);
    }

    private void updateUi() {
        HardsubState state = HardsubState.INSTANCE;
        boolean running = state.running;
        setInputsEnabled(!running);
        btnHsStop.setVisibility(running ? View.VISIBLE : View.GONE);
        // Editor + Burn stay available after DONE too, so cover
        // settings (opacity, position, colours) can be tweaked and the
        // video re-burned without re-running the whole OCR pass.
        boolean reviewReady = !running
                && (state.stage == HardsubState.STAGE_REVIEW_READY
                        || state.stage == HardsubState.STAGE_DONE)
                && state.reviewSrtPath != null && !state.reviewSrtPath.isEmpty();
        btnHsEditor.setVisibility(reviewReady ? View.VISIBLE : View.GONE);
        btnHsBurn.setVisibility(reviewReady ? View.VISIBLE : View.GONE);

        if (running) {
            tvHsStage.setText(stageText(state.stage));
            tvHsStage.setVisibility(View.VISIBLE);
            progressHs.setVisibility(View.VISIBLE);
            if (state.progressPct >= 0) {
                progressHs.setIndeterminate(false);
                progressHs.setMax(100);
                progressHs.setProgress(state.progressPct);
            } else {
                progressHs.setIndeterminate(true);
            }
            if (!state.progressText.isEmpty()) {
                tvHsProgress.setText(state.progressText);
                tvHsProgress.setVisibility(View.VISIBLE);
            } else {
                tvHsProgress.setVisibility(View.GONE);
            }
            if (state.etaSeconds > 0) {
                tvHsEta.setText(getString(R.string.eta_format, formatEta(state.etaSeconds)));
                tvHsEta.setVisibility(View.VISIBLE);
            } else {
                tvHsEta.setVisibility(View.GONE);
            }
            layoutHsSample.setVisibility(View.GONE);
            tvHsStatus.setVisibility(View.GONE);
            layoutHsResult.setVisibility(View.GONE);
            tvHsError.setVisibility(View.GONE);
            return;
        }

        progressHs.setVisibility(View.GONE);
        tvHsProgress.setVisibility(View.GONE);
        tvHsEta.setVisibility(View.GONE);
        if (state.stage == HardsubState.STAGE_IDLE) {
            tvHsStage.setVisibility(View.GONE);
            layoutHsSample.setVisibility(View.GONE);
            tvHsStatus.setVisibility(View.GONE);
            layoutHsResult.setVisibility(View.GONE);
            tvHsError.setVisibility(View.GONE);
            return;
        }
        tvHsStage.setText(stageText(state.stage));
        tvHsStage.setVisibility(View.VISIBLE);
        layoutHsSample.setVisibility(
                state.stage == HardsubState.STAGE_SAMPLE_DONE ? View.VISIBLE : View.GONE);
        layoutHsResult.setVisibility(
                state.stage == HardsubState.STAGE_DONE ? View.VISIBLE : View.GONE);
        if (state.stage == HardsubState.STAGE_SAMPLE_DONE) {
            tvHsSampleCount.setText(getString(R.string.hs_sample_count, state.sampleCueCount));
            tvHsSamplePreview.setText(state.samplePreview);
            tvHsStatus.setText(R.string.hs_sample_done_hint);
            tvHsStatus.setVisibility(View.VISIBLE);
            tvHsError.setVisibility(View.GONE);
        } else if (state.stage == HardsubState.STAGE_REVIEW_READY) {
            String srtName = state.reviewSrtPath == null || state.reviewSrtPath.isEmpty()
                    ? "" : new File(state.reviewSrtPath).getName();
            tvHsStatus.setText(getString(R.string.hs_review_ready, srtName));
            tvHsStatus.setVisibility(View.VISIBLE);
            tvHsError.setVisibility(View.GONE);
        } else if (state.stage == HardsubState.STAGE_DONE) {
            tvHsStatus.setText(R.string.hs_done_text);
            tvHsStatus.setVisibility(View.VISIBLE);
            String size = state.resultSize >= 0
                    ? AppPrefs.formatSize(state.resultSize) : "?";
            tvHsResult.setText(getString(R.string.hs_result_format, state.resultName, size));
            tvHsError.setVisibility(View.GONE);
        } else if (state.stage == HardsubState.STAGE_ERROR) {
            tvHsStatus.setVisibility(View.GONE);
            tvHsError.setText(state.errorText);
            tvHsError.setVisibility(View.VISIBLE);
        } else if (state.stage == HardsubState.STAGE_CANCELLED) {
            tvHsStatus.setText(R.string.status_cancelled);
            tvHsStatus.setVisibility(View.VISIBLE);
            tvHsError.setVisibility(View.GONE);
        } else {
            tvHsStatus.setVisibility(View.GONE);
            tvHsError.setVisibility(View.GONE);
        }
    }

    private String stageText(int stage) {
        switch (stage) {
            case HardsubState.STAGE_PROBING:
                return getString(R.string.hs_stage_probing);
            case HardsubState.STAGE_OCR:
                return getString(R.string.hs_stage_ocr);
            case HardsubState.STAGE_TRANSLATING:
                return getString(R.string.hs_stage_translating);
            case HardsubState.STAGE_SAMPLE_DONE:
                return getString(R.string.hs_stage_sample_done);
            case HardsubState.STAGE_REVIEW_READY:
                return getString(R.string.hs_stage_review_ready);
            case HardsubState.STAGE_BURNING:
                return getString(R.string.hs_stage_burning);
            case HardsubState.STAGE_DONE:
                return getString(R.string.hs_stage_done);
            case HardsubState.STAGE_ERROR:
                return getString(R.string.hs_stage_error);
            case HardsubState.STAGE_CANCELLED:
                return getString(R.string.hs_stage_cancelled);
            default:
                return getString(R.string.hs_stage_idle);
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

    private final Runnable hardsubPoller = new Runnable() {
        @Override
        public void run() {
            HardsubState state = HardsubState.INSTANCE;
            if (state.version != lastSeenStateVersion) {
                lastSeenStateVersion = state.version;
                updateUi();
            }
            pollHandler.postDelayed(this, 500);
        }
    };
}
