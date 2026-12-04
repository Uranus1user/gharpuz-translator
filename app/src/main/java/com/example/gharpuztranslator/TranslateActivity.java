package com.example.gharpuztranslator;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.ByteArrayOutputStream;
import java.io.File;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.ffmpegkit.llama.Llama;
import dev.ffmpegkit.llama.LlamaConfig;
import dev.ffmpegkit.llama.LlamaModel;
import dev.ffmpegkit.llama.LlamaResult;
import kotlin.Result;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;

/**
 * SRT subtitle translation screen (v5): file pick, direction, engine
 * (Google ML Kit / offline GGUF), progress, preview, save.
 * Model downloads live in ModelsActivity; Settings live in
 * SettingsActivity; the video pipeline lives in PipelineActivity.
 */
public class TranslateActivity extends AppCompatActivity {

    private static final int REQ_PICK_FILE = 1001;
    private static final int REQ_SAVE_FILE = 1002;
    private static final int REQ_PICK_MODEL = 1003;

    // Views
    private MaterialButton btnPickFile;
    private TextView tvFileName;
    private TextView tvCueCount;
    private Spinner spSourceLang;
    private Spinner spTargetLang;
    private ImageButton btnSwap;
    private MaterialButton btnEngineMlkit;
    private MaterialButton btnEngineGguf;
    private MaterialCardView cardModels;
    private TextView tvModelSrcName;
    private TextView tvModelSrcStatus;
    private TextView tvModelTgtName;
    private TextView tvModelFaStatus;
    private MaterialCardView cardGguf;
    private MaterialButton btnPickModel;
    private TextView tvGgufModelInfo;
    private ProgressBar progressGgufCopy;
    private TextView tvGgufStatus;
    private TextView tvGgufStyle;
    private MaterialButton btnLoadModel;
    private MaterialButton btnUnloadModel;
    private SwitchCompat switchGgufFallback;
    private MaterialButton btnTranslate;
    private ProgressBar progressTranslate;
    private TextView tvProgress;
    private TextView tvEta;
    private MaterialButton btnCancel;
    private TextView tvStatus;
    private TextView tvPreview;
    private MaterialButton btnSave;
    private MaterialButton btnAttachVideo;
    private MaterialButton btnEditSubtitle;
    private MaterialButton btnShareSubtitle;
    private EditText etSaveName;
    /** The document Uri of the last successfully saved translation (v6). */
    private Uri savedSrtUri;
    private String savedSrtName = "";

    // State
    private final List<SrtCue> cues = new ArrayList<>();
    private String fileName = "";
    /** v7: ML Kit language codes (default en -> fa). */
    private String sourceLang = "en";
    private String targetLang = "fa";
    /** True while the language dropdowns are being filled programmatically. */
    private boolean updatingSpinners = false;
    /** Languages whose ML Kit model is downloaded (English is built-in). */
    private final Set<String> downloadedLangs = new HashSet<>();
    private boolean srcModelReady = true;
    private boolean tgtModelReady = false;
    private boolean translating = false;
    private boolean cancelRequested = false;
    private Translator translator;

    // GGUF state
    private boolean engineIsGguf = false;
    private File ggufModelFile;
    private LlamaModel llamaModel;
    /** Temperature the loaded model was started with (-1 = none loaded). */
    private float loadedGgufTemp = -1f;
    private boolean ggufCopying = false;
    private boolean ggufLoading = false;
    private long ggufStartTimeMs = 0;
    private Translator fallbackTranslator;
    private int ggufFallbackCount = 0;
    // v1.1 thermal (phone-hot) during GGUF translation: the cue loop
    // pauses at a cue boundary and waits for the user's decision.
    private boolean thermalAskedThisRun = false;
    private long lastThermalCheckMs = 0;
    private boolean thermalPaused = false;
    private int thermalPendingCue = 0;
    private boolean thermalGoingToModels = false;
    private AlertDialog thermalDialog;
    private boolean thermalDialogShowing = false;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_translate);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnPickFile = findViewById(R.id.btnPickFile);
        tvFileName = findViewById(R.id.tvFileName);
        tvCueCount = findViewById(R.id.tvCueCount);
        spSourceLang = findViewById(R.id.spSourceLang);
        spTargetLang = findViewById(R.id.spTargetLang);
        btnSwap = findViewById(R.id.btnSwap);
        btnEngineMlkit = findViewById(R.id.btnEngineMlkit);
        btnEngineGguf = findViewById(R.id.btnEngineGguf);
        cardModels = findViewById(R.id.cardModels);
        tvModelSrcName = findViewById(R.id.tvModelSrcName);
        tvModelSrcStatus = findViewById(R.id.tvModelSrcStatus);
        tvModelTgtName = findViewById(R.id.tvModelTgtName);
        tvModelFaStatus = findViewById(R.id.tvModelFaStatus);
        cardGguf = findViewById(R.id.cardGguf);
        btnPickModel = findViewById(R.id.btnPickModel);
        tvGgufModelInfo = findViewById(R.id.tvGgufModelInfo);
        progressGgufCopy = findViewById(R.id.progressGgufCopy);
        tvGgufStatus = findViewById(R.id.tvGgufStatus);
        tvGgufStyle = findViewById(R.id.tvGgufStyle);
        btnLoadModel = findViewById(R.id.btnLoadModel);
        btnUnloadModel = findViewById(R.id.btnUnloadModel);
        switchGgufFallback = findViewById(R.id.switchGgufFallback);
        btnTranslate = findViewById(R.id.btnTranslate);
        progressTranslate = findViewById(R.id.progressTranslate);
        tvProgress = findViewById(R.id.tvProgress);
        tvEta = findViewById(R.id.tvEta);
        btnCancel = findViewById(R.id.btnCancel);
        tvStatus = findViewById(R.id.tvStatus);
        tvPreview = findViewById(R.id.tvPreview);
        btnSave = findViewById(R.id.btnSave);
        etSaveName = findViewById(R.id.etSaveName);

        btnPickFile.setOnClickListener(v -> pickFile());
        btnSwap.setOnClickListener(v -> swapLanguages());
        btnEngineMlkit.setOnClickListener(v -> setEngine(false));
        btnEngineGguf.setOnClickListener(v -> setEngine(true));
        findViewById(R.id.btnOpenModels).setOnClickListener(v -> openModels());
        findViewById(R.id.btnOpenModelsGguf).setOnClickListener(v -> openModels());
        btnPickModel.setOnClickListener(v -> pickGgufModel());
        btnLoadModel.setOnClickListener(v -> loadGgufModel(null));
        btnUnloadModel.setOnClickListener(v -> unloadGgufModel());
        switchGgufFallback.setChecked(AppPrefs.ggufFallbackEnabled(this));
        switchGgufFallback.setOnCheckedChangeListener((buttonView, isChecked) ->
                AppPrefs.prefs(this).edit()
                        .putBoolean(AppPrefs.KEY_GGUF_FALLBACK, isChecked).apply());
        btnTranslate.setOnClickListener(v -> startTranslation());
        btnCancel.setOnClickListener(v -> cancelRequested = true);
        btnSave.setOnClickListener(v -> saveFile());
        btnAttachVideo = findViewById(R.id.btnAttachVideo);
        btnAttachVideo.setOnClickListener(v -> openAttach());
        btnEditSubtitle = findViewById(R.id.btnEditSubtitle);
        btnEditSubtitle.setOnClickListener(v -> openEditor());
        btnShareSubtitle = findViewById(R.id.btnShareSubtitle);
        btnShareSubtitle.setOnClickListener(v -> shareSavedSrt());

        btnEngineMlkit.setCheckable(true);
        btnEngineGguf.setCheckable(true);

        restoreEngine();
        restoreLanguages();
        restoreGgufModelFile();
        updateLanguageUi();
        updateModelUi();
        updateEngineUi();
        updateGgufUi();
        checkModels();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A model may have been deleted from ModelsActivity while we were away.
        if (ggufModelFile != null && !ggufModelFile.exists()) {
            if (llamaModel != null) {
                try {
                    Llama.INSTANCE.releaseModel(llamaModel);
                } catch (Throwable ignored) {
                    // Best effort.
                }
                llamaModel = null;
                loadedGgufTemp = -1f;
            }
            ggufModelFile = null;
            AppPrefs.prefs(this).edit()
                    .remove(AppPrefs.KEY_GGUF_NAME)
                    .remove(AppPrefs.KEY_GGUF_SIZE).apply();
            updateGgufUi();
        }
        checkModels();
        onResumeThermalCheck();
    }

    @Override
    protected void onDestroy() {
        if (translator != null) {
            translator.close();
            translator = null;
        }
        if (fallbackTranslator != null) {
            fallbackTranslator.close();
            fallbackTranslator = null;
        }
        if (llamaModel != null) {
            try {
                Llama.INSTANCE.releaseModel(llamaModel);
            } catch (Throwable ignored) {
                // Nothing sensible to do while destroying.
            }
            llamaModel = null;
        }
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_PICK_FILE) {
            readPickedFile(uri);
        } else if (requestCode == REQ_SAVE_FILE) {
            writeTranslatedFile(uri);
        } else if (requestCode == REQ_PICK_MODEL) {
            onGgufModelPicked(uri);
        }
    }

    /** v6: open the subtitle-attach screen for the just-saved SRT. */
    private void openAttach() {
        if (savedSrtUri == null) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        Intent intent = new Intent(this, AttachActivity.class);
        intent.putExtra(AttachActivity.EXTRA_SRT_URI, savedSrtUri.toString());
        intent.putExtra(AttachActivity.EXTRA_SRT_NAME, savedSrtName);
        startActivity(intent);
    }

    /** v7: open the just-saved SRT in the subtitle editor. */
    private void openEditor() {
        if (savedSrtUri == null) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        Intent intent = new Intent(this, SubtitleEditorActivity.class);
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_URI, savedSrtUri.toString());
        intent.putExtra(SubtitleEditorActivity.EXTRA_SRT_NAME, savedSrtName);
        startActivity(intent);
    }

    /** v7: share the just-saved SRT with any app. */
    private void shareSavedSrt() {
        if (savedSrtUri == null) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, savedSrtUri);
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
        String missing = null;
        if (!srcModelReady && !"en".equals(sourceLang)) {
            missing = sourceLang;
        } else if (!tgtModelReady && !"en".equals(targetLang)) {
            missing = targetLang;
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

    // ------------------------------------------------------------------ file

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_FILE);
    }

    private void pickGgufModel() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_MODEL);
    }

    private void saveFile() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE,
                SubtitleFileName.sanitize(
                        etSaveName.getText() == null ? "" : etSaveName.getText().toString(),
                        suggestedOutputName()));
        startActivityForResult(intent, REQ_SAVE_FILE);
    }

    private String suggestedOutputName() {
        String suffix = "_" + targetLang + ".srt";
        String name = (fileName == null || fileName.isEmpty()) ? "subtitle" : fileName;
        if (name.toLowerCase().endsWith(".srt")) {
            name = name.substring(0, name.length() - 4);
        }
        return name + suffix;
    }

    private void readPickedFile(Uri uri) {
        final String displayName = queryDisplayName(uri);
        ioExecutor.execute(() -> {
            String content;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    runOnUiThread(() -> toast(R.string.err_read_file));
                    return;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    baos.write(buffer, 0, read);
                }
                content = decodeBytes(baos.toByteArray());
            } catch (IOException e) {
                runOnUiThread(() -> toast(R.string.err_read_file));
                return;
            }
            if (content == null || content.trim().isEmpty()) {
                runOnUiThread(() -> toast(R.string.err_empty_file));
                return;
            }
            List<SrtCue> parsed = SrtParser.parse(content);
            runOnUiThread(() -> onFileLoaded(displayName, parsed));
        });
    }

    private void onFileLoaded(String displayName, List<SrtCue> parsed) {
        if (parsed.isEmpty()) {
            toast(R.string.err_not_srt);
            return;
        }
        cues.clear();
        cues.addAll(parsed);
        fileName = displayName == null ? "" : displayName;
        tvFileName.setText(getString(R.string.file_info, fileName));
        tvCueCount.setText(getString(R.string.cue_count, cues.size()));
        tvCueCount.setVisibility(View.VISIBLE);
        etSaveName.setText(suggestedOutputName());
        resetTranslationState();
    }

    private void writeTranslatedFile(Uri uri) {
        final String output = SrtParser.serialize(cues);
        final String displayName = queryDisplayName(uri);
        ioExecutor.execute(() -> {
            boolean ok = false;
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out != null) {
                    out.write(output.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    ok = true;
                }
            } catch (IOException e) {
                ok = false;
            }
            final boolean success = ok;
            final Uri savedUri = uri;
            runOnUiThread(() -> {
                if (success) {
                    String name = (displayName == null || displayName.isEmpty())
                            ? suggestedOutputName() : displayName;
                    savedSrtUri = savedUri;
                    savedSrtName = name;
                    btnAttachVideo.setVisibility(View.VISIBLE);
                    btnEditSubtitle.setVisibility(View.VISIBLE);
                    btnShareSubtitle.setVisibility(View.VISIBLE);
                    // v7: keep an internal copy so History can open this
                    // translation in the editor later.
                    saveInternalCopy(name, output);
                    toast(getString(R.string.save_success, name));
                } else {
                    toast(R.string.err_save_failed);
                }
            });
        });
    }

    /** v7: best-effort internal copy under filesDir/subtitles/. */
    private void saveInternalCopy(final String name, final String output) {
        ioExecutor.execute(() -> {
            try {
                File dir = new File(getFilesDir(), "subtitles");
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                String safe = AppPrefs.sanitizeFileName(name);
                if (safe.isEmpty()) {
                    safe = "subtitle.srt";
                }
                try (FileOutputStream out = new FileOutputStream(new File(dir, safe))) {
                    out.write(output.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                final String savedName = safe;
                runOnUiThread(() -> HistoryStore.updateLatestOutName(
                        TranslateActivity.this, HistoryStore.KIND_TRANSLATE,
                        fileName, savedName));
            } catch (Exception ignored) {
                // The saved document is the real result; the copy is optional.
            }
        });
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

    /** v7: swap source and target languages. */
    private void swapLanguages() {
        if (translating) {
            return;
        }
        String tmp = sourceLang;
        sourceLang = targetLang;
        targetLang = tmp;
        AppPrefs.setSourceLang(this, sourceLang);
        AppPrefs.setTargetLang(this, targetLang);
        if (fallbackTranslator != null) {
            fallbackTranslator.close();
            fallbackTranslator = null;
        }
        if (translator != null) {
            translator.close();
            translator = null;
        }
        updateLanguageUi();
        if (!fileName.isEmpty()) {
            etSaveName.setText(suggestedOutputName());
        }
        resetTranslationState();
    }

    /** v7: wire the two language dropdowns. */
    private void updateLanguageUi() {
        updatingSpinners = true;
        ArrayAdapter<String> adapter = LanguageList.adapter(this);
        spSourceLang.setAdapter(adapter);
        spTargetLang.setAdapter(adapter);
        spSourceLang.setSelection(LanguageList.indexOf(sourceLang));
        spTargetLang.setSelection(LanguageList.indexOf(targetLang));
        updatingSpinners = false;
        if (spSourceLang.getOnItemSelectedListener() == null) {
            spSourceLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(sourceLang)) {
                        sourceLang = code;
                        AppPrefs.setSourceLang(TranslateActivity.this, sourceLang);
                        resetTranslationState();
                        checkModels();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
            spTargetLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(targetLang)) {
                        targetLang = code;
                        AppPrefs.setTargetLang(TranslateActivity.this, targetLang);
                        if (!fileName.isEmpty()) {
                            etSaveName.setText(suggestedOutputName());
                        }
                        resetTranslationState();
                        checkModels();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private void resetTranslationState() {
        ggufFallbackCount = 0;
        for (SrtCue cue : cues) {
            cue.translatedLines.clear();
        }
        btnSave.setEnabled(false);
        if (btnAttachVideo != null) {
            btnAttachVideo.setVisibility(View.GONE);
        }
        if (btnEditSubtitle != null) {
            btnEditSubtitle.setVisibility(View.GONE);
        }
        if (btnShareSubtitle != null) {
            btnShareSubtitle.setVisibility(View.GONE);
        }
        tvStatus.setVisibility(View.GONE);
        tvPreview.setVisibility(View.GONE);
        progressTranslate.setVisibility(View.GONE);
        tvProgress.setVisibility(View.GONE);
        tvEta.setVisibility(View.GONE);
        btnCancel.setVisibility(View.GONE);
    }

    private void restoreEngine() {
        SharedPreferences prefs = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE);
        engineIsGguf = AppPrefs.ENGINE_GGUF.equals(prefs.getString(AppPrefs.KEY_ENGINE, AppPrefs.ENGINE_MLKIT));
    }

    /** v7: languages come from Settings defaults (migrates old en/fa prefs). */
    private void restoreLanguages() {
        sourceLang = AppPrefs.getSourceLang(this);
        targetLang = AppPrefs.getTargetLang(this);
    }

    private void setEngine(boolean gguf) {
        if (translating || ggufCopying || ggufLoading) {
            updateEngineUi();
            return;
        }
        engineIsGguf = gguf;
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putString(AppPrefs.KEY_ENGINE, gguf ? AppPrefs.ENGINE_GGUF : AppPrefs.ENGINE_MLKIT)
                .apply();
        updateEngineUi();
    }

    private void updateEngineUi() {
        // v6: visible selected state for the engine + the matching card.
        SelectedState.applyButton(btnEngineMlkit, this, !engineIsGguf);
        SelectedState.applyButton(btnEngineGguf, this, engineIsGguf);
        SelectedState.applyCard(cardModels, this, !engineIsGguf);
        SelectedState.applyCard(cardGguf, this, engineIsGguf);
        cardModels.setVisibility(engineIsGguf ? View.GONE : View.VISIBLE);
        cardGguf.setVisibility(engineIsGguf ? View.VISIBLE : View.GONE);
    }

    /** v7: check which of the source/target models are already downloaded
     * (English is built into ML Kit, so it is always ready). */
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

    private boolean isLangReady(String code) {
        return "en".equals(code) || downloadedLangs.contains(code);
    }

    private void updateModelUi() {
        srcModelReady = isLangReady(sourceLang);
        tgtModelReady = isLangReady(targetLang);
        tvModelSrcName.setText(LanguageList.displayName(sourceLang));
        tvModelTgtName.setText(LanguageList.displayName(targetLang));
        if (srcModelReady) {
            tvModelSrcStatus.setText("en".equals(sourceLang)
                    ? R.string.model_builtin : R.string.model_downloaded);
            tvModelSrcStatus.setTextColor(getColor(R.color.success));
        } else {
            tvModelSrcStatus.setText(R.string.model_not_downloaded);
            tvModelSrcStatus.setTextColor(getColor(R.color.error));
        }
        if (tgtModelReady) {
            tvModelFaStatus.setText("en".equals(targetLang)
                    ? R.string.model_builtin : R.string.model_downloaded);
            tvModelFaStatus.setTextColor(getColor(R.color.success));
        } else {
            tvModelFaStatus.setText(R.string.model_not_downloaded);
            tvModelFaStatus.setTextColor(getColor(R.color.error));
        }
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
        // A different model file means the loaded model (if any) is stale.
        if (llamaModel != null && (ggufModelFile == null
                || !file.getAbsolutePath().equals(ggufModelFile.getAbsolutePath()))) {
            try {
                Llama.INSTANCE.releaseModel(llamaModel);
            } catch (Throwable ignored) {
                // Best effort; a fresh load will follow.
            }
            llamaModel = null;
        }
        ggufModelFile = file;
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit()
                .putString(AppPrefs.KEY_GGUF_NAME, file.getName())
                .putLong(AppPrefs.KEY_GGUF_SIZE, file.length())
                .apply();
        updateGgufUi();
    }

    private void restoreGgufModelFile() {
        SharedPreferences prefs = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE);
        String name = prefs.getString(AppPrefs.KEY_GGUF_NAME, null);
        long size = prefs.getLong(AppPrefs.KEY_GGUF_SIZE, -1);
        if (name == null) {
            return;
        }
        File file = new File(new File(getFilesDir(), "models"), name);
        if (file.exists() && (size < 0 || file.length() == size)) {
            ggufModelFile = file;
        }
    }

    private void updateGgufUi() {
        if (ggufModelFile != null) {
            tvGgufModelInfo.setText(getString(R.string.gguf_model_info,
                    ggufModelFile.getName(), AppPrefs.formatSize(ggufModelFile.length())));
        } else {
            tvGgufModelInfo.setText(R.string.gguf_no_model);
        }
        if (!ggufCopying) {
            if (ggufLoading) {
                tvGgufStatus.setText(R.string.gguf_status_loading);
                tvGgufStatus.setTextColor(getColor(R.color.text_secondary));
            } else if (llamaModel != null) {
                tvGgufStatus.setText(R.string.gguf_status_loaded);
                tvGgufStatus.setTextColor(getColor(R.color.success));
            } else {
                tvGgufStatus.setText(R.string.gguf_status_not_loaded);
                tvGgufStatus.setTextColor(getColor(R.color.text_secondary));
            }
        }
        btnPickModel.setEnabled(!ggufCopying && !ggufLoading && !translating);
        btnLoadModel.setEnabled(ggufModelFile != null && llamaModel == null
                && !ggufCopying && !ggufLoading && !translating);
        btnUnloadModel.setEnabled(llamaModel != null && !ggufLoading && !translating);
        switchGgufFallback.setEnabled(!translating);
        // v7.1: current GGUF translation style (changed in Settings).
        if (tvGgufStyle != null) {
            tvGgufStyle.setText(getString(R.string.gguf_style_format,
                    getString(GgufPromptBuilder.styleNameRes(AppPrefs.getGgufStyle(this)))));
        }
    }

    private void loadGgufModel(final Runnable onLoaded) {
        // v7.1: temperature is fixed at load time and depends on the
        // selected style (STRICT is greedy, 0.0). If a model is already
        // loaded with a different temperature, reload it — unless a
        // translation is running, in which case the new temperature
        // applies to the next run.
        final float temperature = ggufModelFile == null ? 0.7f
                : GgufPromptBuilder.temperatureFor(
                        AppPrefs.getGgufStyle(this), ggufModelFile.getName());
        if (llamaModel != null) {
            if (loadedGgufTemp == temperature) {
                if (onLoaded != null) {
                    onLoaded.run();
                }
                return;
            }
            if (translating) {
                if (onLoaded != null) {
                    onLoaded.run();
                }
                return;
            }
            unloadGgufModel();
        }
        if (ggufModelFile == null || ggufLoading) {
            return;
        }
        ggufLoading = true;
        updateGgufUi();
        final int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
        // LlamaConfig(contextSize, threads, gpuLayers, temperature, topP, topK, seed)
        LlamaConfig config = new LlamaConfig(
                AppPrefs.GGUF_CONTEXT_SIZE, threads, 0, temperature, 0.9f, 40, -1);
        SuspendCallback<LlamaModel> cb = new SuspendCallback<LlamaModel>() {
            @Override
            public void onSuccess(LlamaModel model) {
                runOnUiThread(() -> {
                    llamaModel = model;
                    loadedGgufTemp = temperature;
                    ggufLoading = false;
                    updateGgufUi();
                    if (onLoaded != null) {
                        onLoaded.run();
                    } else {
                        toast(R.string.gguf_loaded_msg);
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                runOnUiThread(() -> {
                    ggufLoading = false;
                    updateGgufUi();
                    onGgufLoadFailed();
                });
            }
        };

        Object result;
        try {
            result = Llama.INSTANCE.loadModel(
                    ggufModelFile.getAbsolutePath(), config, continuation(cb));
        } catch (Throwable t) {
            cb.onError(t);
            return;
        }
        if (result != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
            deliverSync(result, cb);
        }
    }

    private void onGgufLoadFailed() {
        if (translating) {
            // Lazy load during translation failed: abort gracefully.
            translating = false;
            setTranslatingUi(false);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            tvEta.setVisibility(View.GONE);
            tvStatus.setText(R.string.err_gguf_load_failed);
            tvStatus.setVisibility(View.VISIBLE);
        }
        toast(R.string.err_gguf_load_failed);
    }

    private void unloadGgufModel() {
        if (llamaModel == null || ggufLoading || translating) {
            return;
        }
        try {
            Llama.INSTANCE.releaseModel(llamaModel);
        } catch (Throwable ignored) {
            // Best effort; the reference is dropped either way.
        }
        llamaModel = null;
        loadedGgufTemp = -1f;
        updateGgufUi();
    }

    private void startTranslation() {
        if (translating) {
            return;
        }
        if (cues.isEmpty()) {
            toast(R.string.err_no_file);
            return;
        }
        if (sourceLang.equals(targetLang)) {
            toast(R.string.err_same_lang);
            return;
        }
        if (engineIsGguf) {
            startGgufTranslation();
            return;
        }
        if (!srcModelReady || !tgtModelReady) {
            promptOpenModels();
            return;
        }
        if (translator != null) {
            translator.close();
            translator = null;
        }
        TranslatorOptions options = new TranslatorOptions.Builder()
                .setSourceLanguage(sourceLang)
                .setTargetLanguage(targetLang)
                .build();
        translator = Translation.getClient(options);

        translating = true;
        cancelRequested = false;
        setTranslatingUi(true);
        for (SrtCue cue : cues) {
            cue.translatedLines.clear();
        }
        progressTranslate.setMax(cues.size());
        progressTranslate.setProgress(0);
        tvProgress.setText(getString(R.string.progress_format, 0, cues.size()));
        tvStatus.setText(R.string.status_translating);
        tvStatus.setVisibility(View.VISIBLE);
        tvPreview.setVisibility(View.GONE);

        // Make sure the model is present before translating (downloads if needed).
        DownloadConditions conditions = new DownloadConditions.Builder().build();
        translator.downloadModelIfNeeded(conditions)
                .addOnSuccessListener(v -> {
                    downloadedLangs.add(sourceLang);
                    downloadedLangs.add(targetLang);
                    updateModelUi();
                    translateCueAt(0);
                })
                .addOnFailureListener(e -> {
                    translating = false;
                    setTranslatingUi(false);
                    tvStatus.setText(R.string.err_download_failed);
                    toast(R.string.err_download_failed);
                });
    }

    private void translateCueAt(int cueIndex) {
        if (cancelRequested) {
            finishTranslation(false);
            return;
        }
        if (cueIndex >= cues.size()) {
            finishTranslation(true);
            return;
        }
        translateCueMlKit(cueIndex);
    }

    /**
     * v7: sentence-aware translation — the whole cue is translated as one
     * sentence (its lines joined with a space) so a sentence split across
     * two lines keeps its meaning. If the whole-cue translation comes back
     * empty, the old per-line translation is used as a fallback. Cues with
     * any non-letter line keep the per-line path (structure is preserved
     * exactly that way).
     */
    private void translateCueMlKit(final int cueIndex) {
        if (cancelRequested) {
            finishTranslation(false);
            return;
        }
        final SrtCue cue = cues.get(cueIndex);
        final List<String> strippedLines = new ArrayList<>();
        for (String line : cue.textLines) {
            strippedLines.add(SrtParser.stripTags(line));
        }
        if (!SrtParser.hasLetter(String.join(" ", strippedLines))) {
            cue.translatedLines.addAll(strippedLines);
            onMlKitCueDone(cueIndex);
            return;
        }
        boolean anyNonLetter = false;
        for (String line : strippedLines) {
            if (!SrtParser.hasLetter(line)) {
                anyNonLetter = true;
                break;
            }
        }
        if (anyNonLetter || strippedLines.size() == 1) {
            translateMlKitLine(cueIndex, 0, strippedLines);
            return;
        }
        final String sentence = String.join(" ", strippedLines);
        translator.translate(sentence)
                .addOnSuccessListener(translated -> {
                    String out = translated == null ? "" : translated.trim();
                    if (out.isEmpty()) {
                        translateMlKitLine(cueIndex, 0, strippedLines);
                        return;
                    }
                    cue.translatedLines.add(out);
                    onMlKitCueDone(cueIndex);
                })
                .addOnFailureListener(e -> translateMlKitLine(cueIndex, 0, strippedLines));
    }

    /** v7: the old per-line translation, kept as the sentence fallback. */
    private void translateMlKitLine(final int cueIndex, final int lineIndex,
                                    final List<String> strippedLines) {
        if (cancelRequested) {
            finishTranslation(false);
            return;
        }
        final SrtCue cue = cues.get(cueIndex);
        if (lineIndex >= strippedLines.size()) {
            // onMlKitCueDone applies the style wrap exactly once.
            onMlKitCueDone(cueIndex);
            return;
        }
        final String stripped = strippedLines.get(lineIndex);
        if (!SrtParser.hasLetter(stripped)) {
            // Numbers / symbols only: keep the line as-is.
            cue.translatedLines.add(stripped);
            translateMlKitLine(cueIndex, lineIndex + 1, strippedLines);
            return;
        }
        translator.translate(stripped)
                .addOnSuccessListener(translated -> {
                    cue.translatedLines.add(translated == null ? stripped : translated.trim());
                    translateMlKitLine(cueIndex, lineIndex + 1, strippedLines);
                })
                .addOnFailureListener(e -> {
                    // Keep the original line and continue with the rest.
                    cue.translatedLines.add(stripped);
                    translateMlKitLine(cueIndex, lineIndex + 1, strippedLines);
                });
    }

    private void onMlKitCueDone(int cueIndex) {
        SrtCue cue = cues.get(cueIndex);
        SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
        progressTranslate.setProgress(cueIndex + 1);
        tvProgress.setText(getString(R.string.progress_format, cueIndex + 1, cues.size()));
        translateCueAt(cueIndex + 1);
    }

    private void startGgufTranslation() {
        if (ggufModelFile == null) {
            toast(R.string.err_gguf_no_model);
            return;
        }
        if (ggufCopying || ggufLoading) {
            return;
        }
        translating = true;
        cancelRequested = false;
        ggufFallbackCount = 0;
        thermalAskedThisRun = false;
        lastThermalCheckMs = 0;
        thermalPaused = false;
        setTranslatingUi(true);
        for (SrtCue cue : cues) {
            cue.translatedLines.clear();
        }
        progressTranslate.setMax(cues.size());
        progressTranslate.setProgress(0);
        tvProgress.setText(getString(R.string.progress_format, 0, cues.size()));
        tvEta.setVisibility(View.GONE);
        tvStatus.setText(R.string.status_translating);
        tvStatus.setVisibility(View.VISIBLE);
        tvPreview.setVisibility(View.GONE);
        // GGUF translation takes a long time; keep the screen on unless
        // the user switched it off in Settings (default on).
        if (getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).getBoolean(AppPrefs.KEY_KEEP_SCREEN, true)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        ggufStartTimeMs = System.currentTimeMillis();

        if (llamaModel != null) {
            translateCueGguf(0, false);
        } else {
            // Lazy load; translation starts from the load callback.
            loadGgufModel(() -> {
                ggufStartTimeMs = System.currentTimeMillis();
                translateCueGguf(0, false);
            });
        }
    }

    private void translateCueGguf(final int cueIndex, final boolean strongRetry) {
        translateCueGguf(cueIndex, strongRetry, false);
    }

    /**
     * v7.1: sentence-aware GGUF translation — the cue's lines are joined
     * with a space. The previous cue is still computed and passed, but
     * the prompt builder only uses it when the user picked the CONTEXT
     * style (v7 sent it in the default path and the model translated
     * the context line itself). If the sentence attempt comes back
     * empty, the old newline-joined block is tried once before the
     * ML Kit fallback.
     */
    private void translateCueGguf(final int cueIndex, final boolean strongRetry,
                                  final boolean legacyBlock) {
        if (cancelRequested) {
            finishTranslation(false);
            return;
        }
        if (cueIndex >= cues.size()) {
            finishTranslation(true);
            return;
        }
        final SrtCue cue = cues.get(cueIndex);
        final List<String> strippedLines = new ArrayList<>();
        for (String line : cue.textLines) {
            strippedLines.add(SrtParser.stripTags(line));
        }
        final String block = legacyBlock
                ? String.join("\n", strippedLines)
                : String.join(" ", strippedLines);
        if (!SrtParser.hasLetter(block)) {
            // Numbers / symbols only: keep the cue as-is.
            cue.translatedLines.addAll(strippedLines);
            onGgufCueDone(cueIndex);
            return;
        }

        // Previous cue's source text; the prompt builder uses it only
        // for the CONTEXT style (every other style ignores it).
        String prevCue = null;
        if (cueIndex > 0) {
            List<String> prevLines = new ArrayList<>();
            for (String line : cues.get(cueIndex - 1).textLines) {
                prevLines.add(SrtParser.stripTags(line));
            }
            prevCue = String.join(" ", prevLines);
        }

        // Per-model prompt (catalog models use their documented format;
        // user-picked files keep phone-proven strategy B) + the style
        // the user picked in Settings.
        final int promptFormat = GgufModelCatalog.formatForFile(ggufModelFile.getName());
        final int ggufStyle = AppPrefs.getGgufStyle(this);
        final String prompt = GgufPromptBuilder.buildPrompt(
                promptFormat, sourceLang, targetLang, block, prevCue, strongRetry, ggufStyle);

        SuspendCallback<LlamaResult> cb = new SuspendCallback<LlamaResult>() {
            @Override
            public void onSuccess(LlamaResult result) {
                runOnUiThread(() -> {
                    String cleaned = cleanGgufOutput(
                            result.getText() == null ? "" : result.getText());
                    if (isRefusal(cleaned)) {
                        if (!strongRetry) {
                            // Retry this cue once with the stronger instruction.
                            translateCueGguf(cueIndex, true, legacyBlock);
                        } else if (!legacyBlock) {
                            // Sentence form failed: try the old newline block once.
                            translateCueGguf(cueIndex, false, true);
                        } else {
                            // Still refused: Google fallback or keep original.
                            fallbackCueToMlKit(cueIndex, strippedLines);
                        }
                        return;
                    }
                    List<String> outLines = new ArrayList<>();
                    for (String l : cleaned.split("\n")) {
                        String t = l.trim();
                        if (!t.isEmpty()) {
                            outLines.add(t);
                        }
                    }
                    if (outLines.isEmpty()) {
                        cue.translatedLines.addAll(strippedLines);
                    } else {
                        cue.translatedLines.addAll(outLines);
                    }
                    onGgufCueDone(cueIndex);
                });
            }

            @Override
            public void onError(Throwable error) {
                runOnUiThread(() -> {
                    // Keep the original cue text and continue with the rest.
                    cue.translatedLines.addAll(strippedLines);
                    onGgufCueDone(cueIndex);
                });
            }
        };

        Object result;
        try {
            result = Llama.INSTANCE.complete(
                    llamaModel, prompt, "", AppPrefs.GGUF_MAX_TOKENS, continuation(cb));
        } catch (Throwable t) {
            cb.onError(t);
            return;
        }
        if (result != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
            deliverSync(result, cb);
        }
    }

    private void onGgufCueDone(int cueIndex) {
        SrtCue cue = cues.get(cueIndex);
        SrtParser.applyStyleWrap(cue.textLines, cue.translatedLines);
        int done = cueIndex + 1;
        progressTranslate.setProgress(done);
        tvProgress.setText(getString(R.string.progress_format, done, cues.size()));
        int remaining = cues.size() - done;
        if (remaining > 0 && ggufStartTimeMs > 0) {
            long elapsedSec = (System.currentTimeMillis() - ggufStartTimeMs) / 1000;
            long etaSec = elapsedSec * remaining / done;
            tvEta.setText(getString(R.string.eta_format, formatEta(etaSec)));
            tvEta.setVisibility(View.VISIBLE);
        } else {
            tvEta.setVisibility(View.GONE);
        }
        // v1.1 thermal: at a cue boundary, check the temperature (at most
        // once per 30 s). When the phone is hot, pause here and ask the
        // user — the model is never switched automatically.
        long now = System.currentTimeMillis();
        if (translating && engineIsGguf && !thermalPaused && !thermalAskedThisRun
                && cueIndex + 1 < cues.size()
                && now - lastThermalCheckMs > 30000
                && !AppPrefs.thermalDialogHidden(this)
                && DeviceScan.isHot(this)) {
            lastThermalCheckMs = now;
            thermalAskedThisRun = true;
            thermalPaused = true;
            thermalPendingCue = cueIndex + 1;
            showThermalDialog();
            return;
        }
        lastThermalCheckMs = now;
        translateCueGguf(cueIndex + 1, false);
    }

    private static boolean isRefusal(String cleaned) {
        if (cleaned == null || cleaned.isEmpty()) {
            return true;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        String[] markers = {"i can't", "i cannot", "i'm sorry", "i am sorry",
                "as an ai", "i won't",
                "نمی‌توانم", "نمیتوانم", "متأسفم", "متاسفم", "نمی‌تونم"};
        for (String m : markers) {
            if (lower.contains(m)) {
                return true;
            }
        }
        return false;
    }

    private void fallbackCueToMlKit(final int cueIndex, final List<String> strippedLines) {
        if (!switchGgufFallback.isChecked() || !srcModelReady || !tgtModelReady) {
            cues.get(cueIndex).translatedLines.addAll(strippedLines);
            onGgufCueDone(cueIndex);
            return;
        }
        if (fallbackTranslator == null) {
            TranslatorOptions options = new TranslatorOptions.Builder()
                    .setSourceLanguage(sourceLang)
                    .setTargetLanguage(targetLang)
                    .build();
            fallbackTranslator = Translation.getClient(options);
        }
        // v7: sentence-aware fallback first, per-line if it comes back empty.
        final String sentence = String.join(" ", strippedLines);
        if (SrtParser.hasLetter(sentence)) {
            fallbackTranslator.translate(sentence)
                    .addOnSuccessListener(translated -> {
                        String out = translated == null ? "" : translated.trim();
                        if (out.isEmpty()) {
                            translateFallbackLine(cueIndex, strippedLines, 0, new ArrayList<>());
                        } else {
                            cues.get(cueIndex).translatedLines.add(out);
                            ggufFallbackCount++;
                            onGgufCueDone(cueIndex);
                        }
                    })
                    .addOnFailureListener(e ->
                            translateFallbackLine(cueIndex, strippedLines, 0, new ArrayList<>()));
        } else {
            translateFallbackLine(cueIndex, strippedLines, 0, new ArrayList<>());
        }
    }

    private void translateFallbackLine(final int cueIndex, final List<String> strippedLines,
                                       final int lineIndex, final List<String> acc) {
        if (lineIndex >= strippedLines.size()) {
            cues.get(cueIndex).translatedLines.addAll(acc);
            ggufFallbackCount++;
            onGgufCueDone(cueIndex);
            return;
        }
        final String line = strippedLines.get(lineIndex);
        if (!SrtParser.hasLetter(line)) {
            acc.add(line);
            translateFallbackLine(cueIndex, strippedLines, lineIndex + 1, acc);
            return;
        }
        fallbackTranslator.translate(line)
                .addOnSuccessListener(translated -> {
                    acc.add(translated == null ? line : translated.trim());
                    translateFallbackLine(cueIndex, strippedLines, lineIndex + 1, acc);
                })
                .addOnFailureListener(e -> {
                    acc.add(line);
                    translateFallbackLine(cueIndex, strippedLines, lineIndex + 1, acc);
                });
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

    private String cleanGgufOutput(String raw) {
        return GgufPromptBuilder.cleanOutput(raw, sourceLang, targetLang);
    }

    private void finishTranslation(boolean completed) {
        translating = false;
        thermalPaused = false;
        thermalAskedThisRun = false;
        setTranslatingUi(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvEta.setVisibility(View.GONE);
        if (completed) {
            HistoryStore.add(this, HistoryStore.KIND_TRANSLATE,
                    fileName.isEmpty() ? getString(R.string.nav_translate) : fileName,
                    engineIsGguf
                            ? (ggufModelFile != null ? ggufModelFile.getName() : "GGUF")
                            : "ML Kit",
                    sourceLang, targetLang, cues.size(),
                    ggufStartTimeMs > 0
                            ? (System.currentTimeMillis() - ggufStartTimeMs) / 1000 : 0,
                    null); // v7: out name is attached after the save.
            if (ggufFallbackCount > 0) {
                tvStatus.setText(getString(R.string.status_done) + "\n"
                        + getString(R.string.fallback_count_format, ggufFallbackCount));
            } else {
                tvStatus.setText(R.string.status_done);
            }
            btnSave.setEnabled(true);
            showPreview();
        } else {
            tvStatus.setText(R.string.status_cancelled);
            btnSave.setEnabled(false);
        }
    }

    private void setTranslatingUi(boolean active) {
        btnPickFile.setEnabled(!active);
        btnSwap.setEnabled(!active);
        spSourceLang.setEnabled(!active);
        spTargetLang.setEnabled(!active);
        btnTranslate.setEnabled(!active);
        btnEngineMlkit.setEnabled(!active);
        btnEngineGguf.setEnabled(!active);
        progressTranslate.setVisibility(active ? View.VISIBLE : View.GONE);
        tvProgress.setVisibility(active ? View.VISIBLE : View.GONE);
        btnCancel.setVisibility(active ? View.VISIBLE : View.GONE);
        if (!active) {
            updateModelUi();
        }
        updateGgufUi();
    }

    private void showPreview() {
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.preview_title)).append("\n\n");
        int count = Math.min(3, cues.size());
        for (int i = 0; i < count; i++) {
            SrtCue cue = cues.get(i);
            sb.append(cue.timestampLine).append("\n");
            for (String line : cue.translatedLines) {
                sb.append(line).append("\n");
            }
            sb.append("\n");
        }
        tvPreview.setText(sb.toString().trim());
        tvPreview.setVisibility(View.VISIBLE);
    }

    private interface SuspendCallback<T> {
        void onSuccess(T value);

        void onError(Throwable error);
    }

    private static <T> Continuation<T> continuation(SuspendCallback<T> cb) {
        return new Continuation<T>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object result) {
                deliverSync(result, cb);
            }
        };
    }

    private static <T> void deliverSync(Object result, SuspendCallback<T> cb) {
        if (result instanceof Result.Failure) {
            cb.onError(((Result.Failure) result).exception);
        } else {
            @SuppressWarnings("unchecked")
            T value = (T) result;
            cb.onSuccess(value);
        }
    }

    // v1.1 thermal dialog for the GGUF translation loop. Two variants:
    // a lighter model is downloaded (switch / keep) or only one model
    // is downloaded (download a lighter one / keep). The model is NEVER
    // switched automatically — only the "switch" button does it, and
    // only when a lighter model is actually downloaded. Dismissing the
    // dialog resumes the work exactly where it paused.
    private void showThermalDialog() {
        if (thermalDialogShowing || isFinishing() || isDestroyed()) {
            return;
        }
        GgufModelCatalog.Model lower = null;
        if (ggufModelFile != null) {
            lower = DeviceScan.lowerModelThan(
                    this, ggufModelFile.getName(), ggufModelFile.length());
        }
        final GgufModelCatalog.Model lowerModel = lower;
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        layout.setPadding(pad, dp(8), pad, 0);
        TextView tvMsg = new TextView(this);
        tvMsg.setTextColor(getColor(R.color.text_primary));
        tvMsg.setTextSize(15);
        tvMsg.setText(lowerModel != null
                ? R.string.thermal_msg_switch : R.string.thermal_msg_single);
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
        if (lowerModel != null) {
            builder.setPositiveButton(R.string.thermal_lower, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                switchToLowerModel(lowerModel);
            });
            builder.setNegativeButton(R.string.thermal_keep, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                resumeThermalPaused();
            });
        } else {
            builder.setPositiveButton(R.string.thermal_download_lower, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                // Stay paused; when the user comes back from Models the
                // dialog is shown again (see onResumeThermalCheck).
                thermalGoingToModels = true;
                openModels();
            });
            builder.setNegativeButton(R.string.thermal_keep, (d, w) -> {
                saveDontShowChoice(cbDontShow);
                resumeThermalPaused();
            });
        }
        thermalDialog = builder.create();
        thermalDialog.setOnDismissListener(d -> {
            thermalDialogShowing = false;
            saveDontShowChoice(cbDontShow);
            // Back press / tap outside while paused: resume as-is, unless
            // the user went to Models (thermalPaused stays true then).
            if (thermalPaused && !thermalGoingToModels
                    && !isFinishing() && !isDestroyed()) {
                resumeThermalPaused();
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

    /** Resumes the GGUF loop exactly where it paused. */
    private void resumeThermalPaused() {
        thermalPaused = false;
        thermalGoingToModels = false;
        if (translating && !cancelRequested) {
            translateCueGguf(thermalPendingCue, false);
        } else if (cancelRequested) {
            finishTranslation(false);
        }
    }

    /** User tapped "switch to a lighter model": unload, point at the
     * lighter file, load it, then continue from the pending cue. */
    private void switchToLowerModel(GgufModelCatalog.Model lower) {
        File lowerFile = new File(new File(getFilesDir(), "models"),
                lower.fileName);
        setGgufModelFile(lowerFile);
        thermalPaused = false;
        loadGgufModel(() -> translateCueGguf(thermalPendingCue, false));
    }

    /** The user came back from the Models screen after tapping
     * "download a lighter model": is one downloaded now? */
    private void onResumeThermalCheck() {
        if (!thermalPaused || thermalDialogShowing || isFinishing()
                || isDestroyed()) {
            return;
        }
        thermalGoingToModels = false;
        if (ggufModelFile == null) {
            resumeThermalPaused();
            return;
        }
        GgufModelCatalog.Model lower = DeviceScan.lowerModelThan(
                this, ggufModelFile.getName(), ggufModelFile.length());
        if (lower != null) {
            showThermalDialog();
        } else {
            toast(R.string.thermal_wait_download);
            resumeThermalPaused();
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void toast(int resId) {
        toast(getString(resId));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
