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
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * All-in-one section (v1.1 Feature 3): everything is set up front —
 * video, source type (hardsub / embedded track / speech), languages,
 * translation engine, output kind, the Feature-4 on-screen-text
 * option and the review toggle — then one Start button runs
 * AllInOneService end to end. While the service waits for a review,
 * this screen opens the timeline editor (subtitle review) or the
 * on-screen review screen and records the user's decision in
 * AllInOneState. Mirrors PipelineActivity (polling, stop confirm,
 * whisper/GGUF selectors, ML Kit missing-model dialog) and
 * AttachActivity (output-folder picking).
 */
public class AllInOneActivity extends AppCompatActivity {

    private static final int REQ_PICK_VIDEO = 4101;
    private static final int REQ_PICK_FOLDER = 4102;
    private static final int REQ_PICK_CUSTOM_GGUF = 4103;
    private static final int REQ_OS_REVIEW = 4104;
    private static final int REQ_NOTIFICATIONS = 4105;

    /** Intent extra: open the app and show the all-in-one stop-confirm dialog. */
    public static final String EXTRA_CONFIRM_STOP = "aio_confirm_stop";

    // Views
    private MaterialButton btnPickVideo;
    private TextView tvVideoName;
    private TextView txtStreams;
    private LinearLayout containerTypeRows;
    private TextView tvSoftsubHint;
    private TextView tvStreamLabel;
    private Spinner spStream;
    private TextView tvStreamHint;
    private Spinner spSrcLang;
    private Spinner spTgtLang;
    private MaterialCardView cardWhisper;
    private LinearLayout containerWhisperModels;
    private LinearLayout containerEngineRows;
    private LinearLayout layoutGgufDownloaded;
    private LinearLayout containerGgufDownloaded;
    private TextView tvNoDownloadedGguf;
    private MaterialButton btnOpenModels;
    private LinearLayout layoutGgufCustom;
    private MaterialButton btnPickCustomGguf;
    private TextView tvCustomGgufInfo;
    private ProgressBar progressGgufCopy;
    private TextView tvGgufCopyStatus;
    private LinearLayout containerOutputRows;
    private TextView tvHardsubOutputHint;
    private LinearLayout layoutContainer;
    private Spinner spContainer;
    private SwitchCompat switchOs;
    private LinearLayout containerScanRows;
    private TextView tvOsHint;
    private TextView tvOsSrtHint;
    private TextView tvOsHardsubNote;
    private CheckBox cbReview;
    private TextView tvFolderName;
    private MaterialButton btnPickFolder;
    private MaterialButton btnStart;
    private MaterialCardView cardRun;
    private TextView tvStageProbe;
    private TextView tvStageGetText;
    private TextView tvStageTranslate;
    private TextView tvStageReview;
    private TextView tvStageBuild;
    private ProgressBar progressAio;
    private TextView tvAioProgress;
    private TextView tvAioEta;
    private LinearLayout layoutReview;
    private TextView tvReviewHint;
    private MaterialButton btnReviewContinue;
    private MaterialButton btnReviewReopen;
    private MaterialButton btnReviewCancelJob;
    private MaterialButton btnAioStop;
    private MaterialCardView cardResult;
    private TextView tvResultName;
    private TextView tvResultSize;
    private MaterialButton btnOpenResult;
    private MaterialButton btnShareResult;
    private TextView tvAioStatus;

    // State
    private Uri videoUri;
    private String videoName = "";
    private HardsubOcr.VideoInfo probeInfo;
    private int aioType = AppPrefs.AIO_TYPE_HARDSUB;
    private int streamIndex = -1;
    private String srcLang = "auto";
    private String tgtLang = "fa";
    private int translateMode = PipelineService.TRANSLATE_MLKIT;
    private int output = AppPrefs.AIO_OUT_SOFT;
    private String container = "mp4";
    private boolean reviewEnabled = true;
    private boolean osEnabled = false;
    private int scanArea = AppPrefs.OS_SCAN_FULL_FRAME;
    private String selectedWhisperModel = "";
    private String selectedGgufDownloaded = "";
    private File customGgufFile;
    private boolean ggufCopying = false;
    private Uri outFolderUri;
    private String outFolderName = "";
    /** Languages whose ML Kit model is downloaded (English is built-in). */
    private final Set<String> downloadedLangs = new HashSet<>();
    /** True while the dropdowns are being filled programmatically. */
    private boolean updatingSpinners = false;
    private boolean timelineLaunched = false;
    private boolean osLaunched = false;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private long lastSeenStateVersion = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_allinone);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.collapseCard(this, R.string.os_title, "aio_os", false);
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnPickVideo = findViewById(R.id.btnPickVideo);
        tvVideoName = findViewById(R.id.tvVideoName);
        txtStreams = findViewById(R.id.txtStreams);
        containerTypeRows = findViewById(R.id.containerTypeRows);
        tvSoftsubHint = findViewById(R.id.tvSoftsubHint);
        tvStreamLabel = findViewById(R.id.tvStreamLabel);
        spStream = findViewById(R.id.spStream);
        tvStreamHint = findViewById(R.id.tvStreamHint);
        spSrcLang = findViewById(R.id.spSrcLang);
        spTgtLang = findViewById(R.id.spTgtLang);
        cardWhisper = findViewById(R.id.cardWhisper);
        containerWhisperModels = findViewById(R.id.containerWhisperModels);
        containerEngineRows = findViewById(R.id.containerEngineRows);
        layoutGgufDownloaded = findViewById(R.id.layoutGgufDownloaded);
        containerGgufDownloaded = findViewById(R.id.containerGgufDownloaded);
        tvNoDownloadedGguf = findViewById(R.id.tvNoDownloadedGguf);
        btnOpenModels = findViewById(R.id.btnOpenModels);
        layoutGgufCustom = findViewById(R.id.layoutGgufCustom);
        btnPickCustomGguf = findViewById(R.id.btnPickCustomGguf);
        tvCustomGgufInfo = findViewById(R.id.tvCustomGgufInfo);
        progressGgufCopy = findViewById(R.id.progressGgufCopy);
        tvGgufCopyStatus = findViewById(R.id.tvGgufCopyStatus);
        containerOutputRows = findViewById(R.id.containerOutputRows);
        tvHardsubOutputHint = findViewById(R.id.tvHardsubOutputHint);
        layoutContainer = findViewById(R.id.layoutContainer);
        spContainer = findViewById(R.id.spContainer);
        switchOs = findViewById(R.id.switchOs);
        containerScanRows = findViewById(R.id.containerScanRows);
        tvOsHint = findViewById(R.id.tvOsHint);
        tvOsSrtHint = findViewById(R.id.tvOsSrtHint);
        tvOsHardsubNote = findViewById(R.id.tvOsHardsubNote);
        cbReview = findViewById(R.id.cbReview);
        tvFolderName = findViewById(R.id.tvFolderName);
        btnPickFolder = findViewById(R.id.btnPickFolder);
        btnStart = findViewById(R.id.btnStart);
        cardRun = findViewById(R.id.cardRun);
        tvStageProbe = findViewById(R.id.tvStageProbe);
        tvStageGetText = findViewById(R.id.tvStageGetText);
        tvStageTranslate = findViewById(R.id.tvStageTranslate);
        tvStageReview = findViewById(R.id.tvStageReview);
        tvStageBuild = findViewById(R.id.tvStageBuild);
        progressAio = findViewById(R.id.progressAio);
        tvAioProgress = findViewById(R.id.tvAioProgress);
        tvAioEta = findViewById(R.id.tvAioEta);
        layoutReview = findViewById(R.id.layoutReview);
        tvReviewHint = findViewById(R.id.tvReviewHint);
        btnReviewContinue = findViewById(R.id.btnReviewContinue);
        btnReviewReopen = findViewById(R.id.btnReviewReopen);
        btnReviewCancelJob = findViewById(R.id.btnReviewCancelJob);
        btnAioStop = findViewById(R.id.btnAioStop);
        cardResult = findViewById(R.id.cardResult);
        tvResultName = findViewById(R.id.tvResultName);
        tvResultSize = findViewById(R.id.tvResultSize);
        btnOpenResult = findViewById(R.id.btnOpenResult);
        btnShareResult = findViewById(R.id.btnShareResult);
        tvAioStatus = findViewById(R.id.tvAioStatus);

        restoreOptions();

        btnPickVideo.setOnClickListener(v -> pickVideo());
        btnOpenModels.setOnClickListener(v -> openModels());
        btnPickCustomGguf.setOnClickListener(v -> pickCustomGguf());
        btnPickFolder.setOnClickListener(v -> pickFolder());
        btnStart.setOnClickListener(v -> startAllInOne());
        btnAioStop.setOnClickListener(v -> showStopConfirmDialog());
        btnReviewContinue.setOnClickListener(v -> {
            AllInOneState.INSTANCE.reviewDecision = 1;
            AllInOneState.INSTANCE.touch();
        });
        btnReviewReopen.setOnClickListener(v -> launchOsReview());
        btnReviewCancelJob.setOnClickListener(v -> showStopConfirmDialog());
        btnOpenResult.setOnClickListener(v -> openResult());
        btnShareResult.setOnClickListener(v -> shareResult());

        switchOs.setChecked(osEnabled);
        switchOs.setOnCheckedChangeListener((buttonView, isChecked) -> {
            osEnabled = isChecked;
            AppPrefs.prefs(this).edit()
                    .putBoolean(AppPrefs.KEY_OS_ENABLED, isChecked).apply();
            updateOsUi();
        });
        cbReview.setChecked(reviewEnabled);
        cbReview.setOnCheckedChangeListener((buttonView, isChecked) -> {
            reviewEnabled = isChecked;
            AppPrefs.prefs(this).edit()
                    .putBoolean(AppPrefs.KEY_AIO_REVIEW, isChecked).apply();
        });

        updateSrcLangUi();
        updateTgtLangUi();
        updateContainerUi();
        buildTypeRows();
        buildWhisperModelRows();
        updateEngineUi();
        buildOutputRows();
        buildScanRows();
        updateTypeUi();
        updateFolderUi();
        updateRunUi();
        checkModels();

        if (videoUri != null) {
            tvVideoName.setText(getString(R.string.video_info, videoName));
            probeVideo(videoUri);
        }
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            getIntent().removeExtra(EXTRA_CONFIRM_STOP);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (AllInOneState.INSTANCE.running) {
                    showStopConfirmDialog();
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastSeenStateVersion = -1;
        pollHandler.removeCallbacks(aioPoller);
        pollHandler.post(aioPoller);
        buildWhisperModelRows();
        updateEngineUi();
        checkModels();
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(aioPoller);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            intent.removeExtra(EXTRA_CONFIRM_STOP);
            if (AllInOneState.INSTANCE.running) {
                showStopConfirmDialog();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OS_REVIEW) {
            onOsReviewResult(resultCode);
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_PICK_VIDEO) {
            onVideoPicked(data.getData());
        } else if (requestCode == REQ_PICK_FOLDER) {
            onFolderPicked(data.getData());
        } else if (requestCode == REQ_PICK_CUSTOM_GGUF) {
            onCustomGgufPicked(data.getData());
        }
    }

    private void restoreOptions() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        aioType = prefs.getInt(AppPrefs.KEY_AIO_TYPE, AppPrefs.AIO_TYPE_HARDSUB);
        if (aioType < AppPrefs.AIO_TYPE_HARDSUB || aioType > AppPrefs.AIO_TYPE_SPEECH) {
            aioType = AppPrefs.AIO_TYPE_HARDSUB;
        }
        streamIndex = prefs.getInt(AppPrefs.KEY_AIO_STREAM_INDEX, -1);
        srcLang = prefs.getString(AppPrefs.KEY_AIO_SRC_LANG, "auto");
        if (srcLang == null || (!"auto".equals(srcLang)
                && !LanguageList.isSupported(srcLang))) {
            srcLang = "auto";
        }
        tgtLang = prefs.getString(AppPrefs.KEY_AIO_TGT_LANG, "fa");
        if (!LanguageList.isSupported(tgtLang)) {
            tgtLang = "fa";
        }
        translateMode = prefs.getInt(AppPrefs.KEY_AIO_TRANSLATE_MODE,
                PipelineService.TRANSLATE_MLKIT);
        if (translateMode < PipelineService.TRANSLATE_NONE
                || translateMode > PipelineService.TRANSLATE_GGUF_CUSTOM) {
            translateMode = PipelineService.TRANSLATE_MLKIT;
        }
        output = prefs.getInt(AppPrefs.KEY_AIO_OUTPUT, AppPrefs.AIO_OUT_SOFT);
        if (output < AppPrefs.AIO_OUT_SOFT || output > AppPrefs.AIO_OUT_SRT_ONLY) {
            output = AppPrefs.AIO_OUT_SOFT;
        }
        container = prefs.getString(AppPrefs.KEY_AIO_CONTAINER, "mp4");
        if (!"mkv".equals(container)) {
            container = "mp4";
        }
        reviewEnabled = prefs.getBoolean(AppPrefs.KEY_AIO_REVIEW, true);
        osEnabled = AppPrefs.osEnabled(this);
        scanArea = AppPrefs.osScanArea(this);
        selectedWhisperModel = prefs.getString(AppPrefs.KEY_WHISPER_MODEL, "");
        selectedGgufDownloaded = prefs.getString(
                AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, "");
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        String savedUri = prefs.getString(AppPrefs.KEY_AIO_VIDEO_URI, null);
        if (savedUri != null) {
            videoUri = Uri.parse(savedUri);
            videoName = prefs.getString(AppPrefs.KEY_AIO_VIDEO_NAME, "");
        }
        String folder = prefs.getString(AppPrefs.KEY_ATTACH_OUT_FOLDER, null);
        if (folder != null && !folder.isEmpty()) {
            outFolderUri = Uri.parse(folder);
            outFolderName = folderNameFromUri(outFolderUri);
        }
    }

    // ------------------------------------------------------------------ video

    private void pickVideo() {
        // v1.2: all containers; probeVideo validates the pick.
        startActivityForResult(VideoPickers.videoPickerIntent(), REQ_PICK_VIDEO);
    }

    private void onVideoPicked(Uri uri) {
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
                .putString(AppPrefs.KEY_AIO_VIDEO_URI, uri.toString())
                .putString(AppPrefs.KEY_AIO_VIDEO_NAME, videoName)
                .apply();
        tvVideoName.setText(getString(R.string.video_info, videoName));
        probeVideo(uri);
    }

    /** Probes the video in the background and refreshes the type card. */
    private void probeVideo(final Uri uri) {
        txtStreams.setVisibility(View.VISIBLE);
        txtStreams.setText(R.string.aio_probing);
        new Thread(() -> {
            HardsubOcr.VideoInfo info = HardsubOcr.probe(this, uri);
            runOnUiThread(() -> applyProbe(uri, info));
        }, "aio-probe").start();
    }

    private void applyProbe(Uri uri, HardsubOcr.VideoInfo info) {
        if (videoUri == null || !uri.equals(videoUri)) {
            return; // a newer pick replaced this probe
        }
        if (info == null || !info.hasVideo) {
            probeInfo = null;
            txtStreams.setText(R.string.aio_probe_failed);
            buildTypeRows();
            updateStreamUi();
            return;
        }
        probeInfo = info;
        if (info.subStreams.isEmpty()) {
            txtStreams.setText(R.string.aio_streams_none);
        } else {
            StringBuilder sb = new StringBuilder(getString(R.string.aio_streams_title));
            for (HardsubOcr.SubStream s : info.subStreams) {
                sb.append("\n").append(getString(R.string.aio_stream_line, s.label()));
            }
            txtStreams.setText(sb.toString());
        }
        if (info.hasTextSubStream()) {
            // Preselect the softsub path with the first text stream.
            for (HardsubOcr.SubStream s : info.subStreams) {
                if (!s.bitmap) {
                    streamIndex = s.index;
                    AppPrefs.prefs(this).edit()
                            .putInt(AppPrefs.KEY_AIO_STREAM_INDEX, streamIndex).apply();
                    break;
                }
            }
            setType(AppPrefs.AIO_TYPE_SOFTSUB);
        } else if (aioType == AppPrefs.AIO_TYPE_SOFTSUB) {
            setType(AppPrefs.AIO_TYPE_HARDSUB);
        } else {
            buildTypeRows();
            updateStreamUi();
        }
    }

    // ------------------------------------------------------------------ type

    private void setType(int type) {
        aioType = type;
        AppPrefs.prefs(this).edit().putInt(AppPrefs.KEY_AIO_TYPE, type).apply();
        buildTypeRows();
        updateTypeUi();
    }

    private void buildTypeRows() {
        containerTypeRows.removeAllViews();
        boolean softsubEnabled = probeInfo == null || probeInfo.hasTextSubStream();
        addOptionRow(containerTypeRows, R.string.aio_type_hardsub,
                R.string.aio_hint_type_hardsub,
                aioType == AppPrefs.AIO_TYPE_HARDSUB, true,
                () -> setType(AppPrefs.AIO_TYPE_HARDSUB));
        addOptionRow(containerTypeRows, R.string.aio_type_softsub,
                R.string.aio_hint_type_softsub,
                aioType == AppPrefs.AIO_TYPE_SOFTSUB, softsubEnabled,
                () -> setType(AppPrefs.AIO_TYPE_SOFTSUB));
        addOptionRow(containerTypeRows, R.string.aio_type_speech,
                R.string.aio_hint_type_speech,
                aioType == AppPrefs.AIO_TYPE_SPEECH, true,
                () -> setType(AppPrefs.AIO_TYPE_SPEECH));
        tvSoftsubHint.setVisibility(probeInfo != null && !probeInfo.hasTextSubStream()
                ? View.VISIBLE : View.GONE);
    }

    private void updateTypeUi() {
        cardWhisper.setVisibility(aioType == AppPrefs.AIO_TYPE_SPEECH
                ? View.VISIBLE : View.GONE);
        updateStreamUi();
        buildOutputRows();
        updateOsUi();
    }

    private List<HardsubOcr.SubStream> textStreams() {
        List<HardsubOcr.SubStream> out = new ArrayList<>();
        if (probeInfo != null) {
            for (HardsubOcr.SubStream s : probeInfo.subStreams) {
                if (!s.bitmap) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private void updateStreamUi() {
        List<HardsubOcr.SubStream> streams = textStreams();
        boolean show = aioType == AppPrefs.AIO_TYPE_SOFTSUB && !streams.isEmpty();
        tvStreamLabel.setVisibility(show ? View.VISIBLE : View.GONE);
        spStream.setVisibility(show ? View.VISIBLE : View.GONE);
        tvStreamHint.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            return;
        }
        List<String> labels = new ArrayList<>();
        int selection = 0;
        for (int i = 0; i < streams.size(); i++) {
            labels.add(streams.get(i).label());
            if (streams.get(i).index == streamIndex) {
                selection = i;
            }
        }
        updatingSpinners = true;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spStream.setAdapter(adapter);
        spStream.setSelection(selection);
        updatingSpinners = false;
        if (spStream.getOnItemSelectedListener() == null) {
            spStream.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    List<HardsubOcr.SubStream> current = textStreams();
                    if (position >= 0 && position < current.size()) {
                        streamIndex = current.get(position).index;
                        AppPrefs.prefs(AllInOneActivity.this).edit()
                                .putInt(AppPrefs.KEY_AIO_STREAM_INDEX, streamIndex).apply();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    // -------------------------------------------------------------- languages

    private void updateSrcLangUi() {
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.aio_lang_auto));
        for (String name : LanguageList.displayNames()) {
            labels.add(name);
        }
        updatingSpinners = true;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spSrcLang.setAdapter(adapter);
        int pos = "auto".equals(srcLang) ? 0 : LanguageList.indexOf(srcLang) + 1;
        spSrcLang.setSelection(Math.max(0, pos));
        updatingSpinners = false;
        if (spSrcLang.getOnItemSelectedListener() == null) {
            spSrcLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = position == 0 ? "auto" : LanguageList.codeAt(position - 1);
                    if (code != null && !code.equals(srcLang)) {
                        srcLang = code;
                        AppPrefs.prefs(AllInOneActivity.this).edit()
                                .putString(AppPrefs.KEY_AIO_SRC_LANG, code).apply();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private void updateTgtLangUi() {
        updatingSpinners = true;
        spTgtLang.setAdapter(LanguageList.adapter(this));
        spTgtLang.setSelection(LanguageList.indexOf(tgtLang));
        updatingSpinners = false;
        if (spTgtLang.getOnItemSelectedListener() == null) {
            spTgtLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(tgtLang)) {
                        tgtLang = code;
                        AppPrefs.prefs(AllInOneActivity.this).edit()
                                .putString(AppPrefs.KEY_AIO_TGT_LANG, code).apply();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    // ---------------------------------------------------------------- whisper

    /** Whisper model rows, mirroring PipelineActivity.buildWhisperModelRows. */
    private void buildWhisperModelRows() {
        containerWhisperModels.removeAllViews();
        boolean busy = AllInOneState.INSTANCE.running;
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
            row.setBackground(SelectedState.rowBackground(this, selected));
            if (downloaded) {
                row.setOnClickListener(v -> {
                    if (AllInOneState.INSTANCE.running) {
                        return;
                    }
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

    // ----------------------------------------------------------------- engine

    private void setTranslateMode(int mode) {
        translateMode = mode;
        AppPrefs.prefs(this).edit()
                .putInt(AppPrefs.KEY_AIO_TRANSLATE_MODE, mode).apply();
        updateEngineUi();
    }

    private void updateEngineUi() {
        buildEngineRows();
        boolean downloadedMode = translateMode == PipelineService.TRANSLATE_GGUF;
        boolean customMode = translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM;
        layoutGgufDownloaded.setVisibility(downloadedMode ? View.VISIBLE : View.GONE);
        layoutGgufCustom.setVisibility(customMode ? View.VISIBLE : View.GONE);
        if (downloadedMode) {
            buildGgufDownloadedRows();
        }
        if (customMode) {
            updateCustomGgufInfo();
        }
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
            containerEngineRows.addView(tvStyle);

            TextView tvStyleHint = new TextView(this);
            tvStyleHint.setText(R.string.hint_gguf_style);
            tvStyleHint.setTextColor(getColor(R.color.text_hint));
            tvStyleHint.setTextSize(11);
            LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            hintParams.topMargin = dp(4);
            tvStyleHint.setLayoutParams(hintParams);
            containerEngineRows.addView(tvStyleHint);
        }
    }

    private void buildEngineRows() {
        containerEngineRows.removeAllViews();
        addOptionRow(containerEngineRows, R.string.pipe_tr_opt_none,
                R.string.desc_pipe_tr_none,
                translateMode == PipelineService.TRANSLATE_NONE, true,
                () -> setTranslateMode(PipelineService.TRANSLATE_NONE));
        addOptionRow(containerEngineRows, R.string.pipe_tr_opt_google,
                R.string.desc_pipe_tr_google,
                translateMode == PipelineService.TRANSLATE_MLKIT, true,
                () -> setTranslateMode(PipelineService.TRANSLATE_MLKIT));
        addOptionRow(containerEngineRows, R.string.pipe_tr_opt_downloaded,
                R.string.desc_pipe_tr_downloaded,
                translateMode == PipelineService.TRANSLATE_GGUF, true,
                () -> setTranslateMode(PipelineService.TRANSLATE_GGUF));
        addOptionRow(containerEngineRows, R.string.pipe_tr_opt_custom,
                R.string.desc_pipe_tr_custom,
                translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM, true,
                () -> setTranslateMode(PipelineService.TRANSLATE_GGUF_CUSTOM));
    }

    /** Downloaded catalog GGUF rows, mirroring PipelineActivity. */
    private void buildGgufDownloadedRows() {
        containerGgufDownloaded.removeAllViews();
        File dir = new File(getFilesDir(), "models");
        int downloadedCount = 0;
        for (final GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File file = new File(dir, model.fileName);
            if (!file.exists() || file.length() != model.sizeBytes) {
                continue;
            }
            downloadedCount++;
            boolean selected = model.fileName.equals(selectedGgufDownloaded);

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
                if (AllInOneState.INSTANCE.running) {
                    return;
                }
                selectedGgufDownloaded = model.fileName;
                AppPrefs.prefs(this).edit()
                        .putString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, model.fileName).apply();
                buildGgufDownloadedRows();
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

            containerGgufDownloaded.addView(row);
        }

        boolean noneDownloaded = downloadedCount == 0;
        tvNoDownloadedGguf.setVisibility(noneDownloaded ? View.VISIBLE : View.GONE);
        btnOpenModels.setVisibility(noneDownloaded ? View.VISIBLE : View.GONE);
    }

    private void updateCustomGgufInfo() {
        if (customGgufFile != null) {
            tvCustomGgufInfo.setText(getString(R.string.gguf_model_info,
                    customGgufFile.getName(),
                    AppPrefs.formatSize(customGgufFile.length())));
        } else {
            tvCustomGgufInfo.setText(R.string.gguf_no_model);
        }
        btnPickCustomGguf.setEnabled(!ggufCopying);
        if (!ggufCopying) {
            progressGgufCopy.setVisibility(View.GONE);
            tvGgufCopyStatus.setVisibility(View.GONE);
        }
    }

    private void pickCustomGguf() {
        if (ggufCopying) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_CUSTOM_GGUF);
    }

    /** Copy the user's own .gguf into filesDir/models (PipelineActivity pattern). */
    private void onCustomGgufPicked(Uri uri) {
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
        if (GgufModelCatalog.isCatalogFile(cleanName)) {
            cleanName = "custom_" + cleanName;
        }
        File dest = new File(dir, cleanName);

        if (dest.exists() && size > 0 && dest.length() == size) {
            setCustomGgufFile(dest);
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
        tvGgufCopyStatus.setText(getString(R.string.gguf_copying, 0));
        tvGgufCopyStatus.setVisibility(View.VISIBLE);
        btnPickCustomGguf.setEnabled(false);
        final long expectedSize = size;
        ioExecutor.execute(() -> copyCustomGguf(uri, dest, expectedSize));
    }

    private void copyCustomGguf(Uri uri, File dest, long expectedSize) {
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
                            tvGgufCopyStatus.setText(getString(R.string.gguf_copying, p));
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
                updateCustomGgufInfo();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        if (expectedSize > 0 && dest.length() != expectedSize) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            runOnUiThread(() -> {
                ggufCopying = false;
                updateCustomGgufInfo();
                toast(R.string.err_gguf_copy_failed);
            });
            return;
        }

        runOnUiThread(() -> {
            ggufCopying = false;
            setCustomGgufFile(dest);
            toast(R.string.gguf_copy_done);
        });
    }

    private void setCustomGgufFile(File file) {
        customGgufFile = file;
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_PIPE_GGUF_CUSTOM_NAME, file.getName())
                .putLong(AppPrefs.KEY_PIPE_GGUF_CUSTOM_SIZE, file.length())
                .apply();
        updateCustomGgufInfo();
    }

    // ----------------------------------------------------------------- output

    private void setOutput(int newOutput) {
        output = newOutput;
        AppPrefs.prefs(this).edit().putInt(AppPrefs.KEY_AIO_OUTPUT, newOutput).apply();
        buildOutputRows();
        updateOsUi();
    }

    private void buildOutputRows() {
        containerOutputRows.removeAllViews();
        boolean hardsub = aioType == AppPrefs.AIO_TYPE_HARDSUB;
        addOptionRow(containerOutputRows, R.string.aio_out_soft,
                R.string.aio_hint_out_soft,
                output == AppPrefs.AIO_OUT_SOFT, !hardsub,
                () -> setOutput(AppPrefs.AIO_OUT_SOFT));
        addOptionRow(containerOutputRows, R.string.aio_out_burn,
                R.string.aio_hint_out_burn,
                output == AppPrefs.AIO_OUT_BURN, !hardsub,
                () -> setOutput(AppPrefs.AIO_OUT_BURN));
        addOptionRow(containerOutputRows, R.string.aio_out_srt_only,
                R.string.aio_hint_out_srt_only,
                output == AppPrefs.AIO_OUT_SRT_ONLY, !hardsub,
                () -> setOutput(AppPrefs.AIO_OUT_SRT_ONLY));
        tvHardsubOutputHint.setVisibility(hardsub ? View.VISIBLE : View.GONE);
        // v1.2: the container choice applies to burn outputs too
        // (mpeg4 in MP4 or MKV), not only to soft attach.
        layoutContainer.setVisibility(
                hardsub || output != AppPrefs.AIO_OUT_SRT_ONLY
                        ? View.VISIBLE : View.GONE);
    }

    private void updateContainerUi() {
        String[] labels = {getString(R.string.aio_container_mp4),
                getString(R.string.aio_container_mkv)};
        updatingSpinners = true;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spContainer.setAdapter(adapter);
        spContainer.setSelection("mkv".equals(container) ? 1 : 0);
        updatingSpinners = false;
        if (spContainer.getOnItemSelectedListener() == null) {
            spContainer.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    container = position == 1 ? "mkv" : "mp4";
                    AppPrefs.prefs(AllInOneActivity.this).edit()
                            .putString(AppPrefs.KEY_AIO_CONTAINER, container).apply();
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    // ------------------------------------------------------------ on-screen

    private void setScanArea(int area) {
        scanArea = area;
        AppPrefs.prefs(this).edit().putInt(AppPrefs.KEY_OS_SCAN_AREA, area).apply();
        buildScanRows();
    }

    private void buildScanRows() {
        containerScanRows.removeAllViews();
        addOptionRow(containerScanRows, R.string.os_scan_subtitle_zone,
                R.string.os_hint_scan_subtitle_zone,
                scanArea == AppPrefs.OS_SCAN_SUBTITLE_ZONE, true,
                () -> setScanArea(AppPrefs.OS_SCAN_SUBTITLE_ZONE));
        addOptionRow(containerScanRows, R.string.os_scan_full_frame,
                R.string.os_hint_scan_full_frame,
                scanArea == AppPrefs.OS_SCAN_FULL_FRAME, true,
                () -> setScanArea(AppPrefs.OS_SCAN_FULL_FRAME));
    }

    private void updateOsUi() {
        boolean hardsub = aioType == AppPrefs.AIO_TYPE_HARDSUB;
        switchOs.setVisibility(hardsub ? View.GONE : View.VISIBLE);
        containerScanRows.setVisibility(!hardsub && osEnabled
                ? View.VISIBLE : View.GONE);
        tvOsHint.setVisibility(hardsub ? View.GONE : View.VISIBLE);
        tvOsSrtHint.setVisibility(!hardsub && osEnabled
                && output == AppPrefs.AIO_OUT_SRT_ONLY ? View.VISIBLE : View.GONE);
        tvOsHardsubNote.setVisibility(hardsub ? View.VISIBLE : View.GONE);
    }

    // ----------------------------------------------------------------- folder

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

    private void updateFolderUi() {
        if (outFolderUri == null) {
            tvFolderName.setText(R.string.attach_no_folder);
        } else {
            tvFolderName.setText(getString(R.string.attach_folder_info,
                    outFolderName.isEmpty() ? "…" : outFolderName));
        }
    }

    // -------------------------------------------------------------------- run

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
    private void promptOpenModels(String missing) {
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

    private void startAllInOne() {
        if (AllInOneState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        boolean srtOnly = output == AppPrefs.AIO_OUT_SRT_ONLY
                && aioType != AppPrefs.AIO_TYPE_HARDSUB;
        if (!srtOnly && outFolderUri == null) {
            toast(R.string.err_attach_out_folder);
            return;
        }
        if (aioType == AppPrefs.AIO_TYPE_SOFTSUB) {
            boolean streamOk = false;
            if (probeInfo != null) {
                for (HardsubOcr.SubStream s : probeInfo.subStreams) {
                    if (s.index == streamIndex && !s.bitmap) {
                        streamOk = true;
                        break;
                    }
                }
            }
            if (!streamOk) {
                toast(R.string.aio_err_pick_stream);
                return;
            }
        }
        WhisperModelCatalog.Model whisperModel = null;
        if (aioType == AppPrefs.AIO_TYPE_SPEECH) {
            whisperModel = WhisperModelCatalog.byFileName(selectedWhisperModel);
            if (whisperModel == null) {
                toast(R.string.err_no_whisper_model);
                return;
            }
        }
        if (translateMode != PipelineService.TRANSLATE_NONE
                && !"auto".equals(srcLang) && srcLang.equals(tgtLang)) {
            toast(R.string.err_same_lang);
            return;
        }
        if (translateMode == PipelineService.TRANSLATE_MLKIT) {
            String missing = null;
            if (!"auto".equals(srcLang) && !isLangReady(srcLang)) {
                missing = srcLang;
            } else if (!isLangReady(tgtLang)) {
                missing = tgtLang;
            }
            if (missing != null) {
                promptOpenModels(missing);
                return;
            }
        }
        File ggufFile = null;
        String ggufModelId = null;
        if (translateMode == PipelineService.TRANSLATE_GGUF) {
            ggufFile = AppPrefs.getPipeGgufDownloadedFile(this);
            if (ggufFile == null) {
                toast(R.string.err_pipe_gguf_no_downloaded);
                return;
            }
            ggufModelId = ggufFile.getName();
        } else if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
            ggufFile = AppPrefs.getPipeGgufCustomFile(this);
            if (ggufFile == null) {
                toast(R.string.err_pipe_gguf_no_custom);
                return;
            }
            ggufModelId = PipelineService.GGUF_MODEL_CUSTOM;
        }
        requestNotificationPermission();

        Intent intent = new Intent(this, AllInOneService.class);
        intent.setAction(AllInOneService.ACTION_START);
        intent.putExtra(AllInOneService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(AllInOneService.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(AllInOneService.EXTRA_TYPE, aioType);
        intent.putExtra(AllInOneService.EXTRA_STREAM_INDEX, streamIndex);
        intent.putExtra(AllInOneService.EXTRA_SRC_LANG, srcLang);
        intent.putExtra(AllInOneService.EXTRA_TGT_LANG, tgtLang);
        intent.putExtra(AllInOneService.EXTRA_TRANSLATE_MODE, translateMode);
        intent.putExtra(AllInOneService.EXTRA_GGUF_PATH,
                ggufFile != null ? ggufFile.getAbsolutePath() : null);
        intent.putExtra(AllInOneService.EXTRA_GGUF_MODEL_ID, ggufModelId);
        intent.putExtra(AllInOneService.EXTRA_WHISPER_MODEL_ID,
                whisperModel != null ? whisperModel.fileName : selectedWhisperModel);
        intent.putExtra(AllInOneService.EXTRA_OUTPUT, output);
        intent.putExtra(AllInOneService.EXTRA_CONTAINER, container);
        intent.putExtra(AllInOneService.EXTRA_REVIEW, reviewEnabled);
        intent.putExtra(AllInOneService.EXTRA_ONSCREEN, osEnabled);
        intent.putExtra(AllInOneService.EXTRA_SCAN_AREA, scanArea);
        ContextCompat.startForegroundService(this, intent);
        timelineLaunched = false;
        osLaunched = false;
        updateRunUi();
    }

    private void showStopConfirmDialog() {
        if (!AllInOneState.INSTANCE.running) {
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
        if (!AllInOneState.INSTANCE.running) {
            return;
        }
        Intent intent = new Intent(this, AllInOneService.class);
        intent.setAction(AllInOneService.ACTION_STOP);
        startService(intent);
    }

    // ----------------------------------------------------------------- review

    private void handleReview(AllInOneState state) {
        if (!state.running) {
            layoutReview.setVisibility(View.GONE);
            timelineLaunched = false;
            osLaunched = false;
            return;
        }
        if (state.reviewKind == AllInOneState.REVIEW_TIMELINE) {
            layoutReview.setVisibility(View.VISIBLE);
            tvReviewHint.setText(R.string.aio_review_hint_timeline);
            btnReviewReopen.setVisibility(View.GONE);
            if (!timelineLaunched) {
                timelineLaunched = true;
                launchTimeline(state);
            }
        } else if (state.reviewKind == AllInOneState.REVIEW_ONSCREEN) {
            layoutReview.setVisibility(View.VISIBLE);
            tvReviewHint.setText(R.string.aio_review_hint_onscreen);
            btnReviewReopen.setVisibility(View.VISIBLE);
            if (!osLaunched) {
                osLaunched = true;
                launchOsReview();
            }
        } else {
            layoutReview.setVisibility(View.GONE);
            timelineLaunched = false;
            osLaunched = false;
        }
    }

    private void launchTimeline(AllInOneState state) {
        Intent intent = new Intent(this, TimelineEditorActivity.class);
        intent.putExtra(TimelineEditorActivity.EXTRA_VIDEO_URI, state.videoUri);
        intent.putExtra(TimelineEditorActivity.EXTRA_VIDEO_NAME, state.videoName);
        intent.putExtra(TimelineEditorActivity.EXTRA_SRT_PATH, state.srtPath);
        try {
            startActivity(intent);
        } catch (Exception e) {
            toast(R.string.aio_err_open_failed);
        }
    }

    private void launchOsReview() {
        AllInOneState state = AllInOneState.INSTANCE;
        Intent intent = new Intent(this, OnScreenReviewActivity.class);
        intent.putExtra(OnScreenReviewActivity.EXTRA_PATCH_PATH, state.patchPath);
        try {
            startActivityForResult(intent, REQ_OS_REVIEW);
        } catch (Exception e) {
            toast(R.string.aio_err_open_failed);
        }
    }

    private void onOsReviewResult(int resultCode) {
        AllInOneState state = AllInOneState.INSTANCE;
        if (state.reviewKind != AllInOneState.REVIEW_ONSCREEN) {
            return;
        }
        if (resultCode != RESULT_OK) {
            // The user backed out of the review screen: continue the
            // job without patches (save an empty patch list).
            try {
                PatchCueStore.save(new File(state.patchPath), new ArrayList<>());
            } catch (Exception ignored) {
                // The service reloads the file; an unreadable file
                // loads as an empty list anyway.
            }
        }
        state.reviewDecision = 1;
        state.touch();
    }

    // ------------------------------------------------------------------ result

    private String mimeForName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.US);
        if (lower.endsWith(".mkv")) {
            return "video/x-matroska";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (lower.endsWith(".srt")) {
            return "text/plain";
        }
        return "*/*";
    }

    private Uri resultShareUri(AllInOneState state) {
        if (state.resultUri != null && !state.resultUri.isEmpty()) {
            return Uri.parse(state.resultUri);
        }
        if (state.srtPath != null && !state.srtPath.isEmpty()) {
            File file = new File(state.srtPath);
            if (file.exists()) {
                return FileProvider.getUriForFile(this,
                        "com.example.gharpuztranslator.fileprovider", file);
            }
        }
        return null;
    }

    private void openResult() {
        AllInOneState state = AllInOneState.INSTANCE;
        Uri uri = resultShareUri(state);
        if (uri == null) {
            toast(R.string.aio_err_open_failed);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, mimeForName(state.resultName));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (Exception e) {
            toast(R.string.aio_err_open_failed);
        }
    }

    private void shareResult() {
        AllInOneState state = AllInOneState.INSTANCE;
        Uri uri = resultShareUri(state);
        if (uri == null) {
            toast(R.string.err_share_failed);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mimeForName(state.resultName));
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent,
                    getString(R.string.share_chooser_title)));
        } catch (Exception e) {
            toast(R.string.err_share_failed);
        }
    }

    // -------------------------------------------------------------------- UI

    private void updateRunUi() {
        AllInOneState state = AllInOneState.INSTANCE;
        boolean running = state.running;

        btnPickVideo.setEnabled(!running);
        spSrcLang.setEnabled(!running);
        spTgtLang.setEnabled(!running);
        spStream.setEnabled(!running);
        spContainer.setEnabled(!running);
        switchOs.setEnabled(!running);
        cbReview.setEnabled(!running);
        btnPickFolder.setEnabled(!running);
        btnStart.setEnabled(!running && !ggufCopying);
        btnPickCustomGguf.setEnabled(!running && !ggufCopying);
        btnOpenModels.setEnabled(!running);

        boolean showRun = running || state.overall != AllInOneState.OS_IDLE;
        cardRun.setVisibility(showRun ? View.VISIBLE : View.GONE);
        if (showRun) {
            updateStageRow(tvStageProbe, AllInOneState.STAGE_PROBE, R.string.aio_stage_probe);
            updateStageRow(tvStageGetText, AllInOneState.STAGE_GET_TEXT, R.string.aio_stage_get_text);
            updateStageRow(tvStageTranslate, AllInOneState.STAGE_TRANSLATE, R.string.aio_stage_translate);
            updateStageRow(tvStageReview, AllInOneState.STAGE_REVIEW, R.string.aio_stage_review);
            updateStageRow(tvStageBuild, AllInOneState.STAGE_BUILD, R.string.aio_stage_build);
        }

        btnAioStop.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            progressAio.setVisibility(View.VISIBLE);
            if (state.progressPct >= 0) {
                progressAio.setIndeterminate(false);
                progressAio.setMax(100);
                progressAio.setProgress(state.progressPct);
            } else {
                progressAio.setIndeterminate(true);
            }
            String stageLabel = stageText(state.currentStage);
            String detail = state.progressText == null || state.progressText.isEmpty()
                    ? stageLabel : stageLabel + " — " + state.progressText;
            tvAioProgress.setText(detail);
            tvAioProgress.setVisibility(View.VISIBLE);
            if (state.etaSeconds > 0) {
                tvAioEta.setText(getString(R.string.eta_format, formatEta(state.etaSeconds)));
                tvAioEta.setVisibility(View.VISIBLE);
            } else {
                tvAioEta.setVisibility(View.GONE);
            }
        } else {
            progressAio.setVisibility(View.GONE);
            tvAioProgress.setVisibility(View.GONE);
            tvAioEta.setVisibility(View.GONE);
        }

        handleReview(state);

        if (!running && state.overall == AllInOneState.OS_DONE) {
            cardResult.setVisibility(View.VISIBLE);
            tvResultName.setText(state.resultName);
            String size = state.resultSize >= 0
                    ? AppPrefs.formatSize(state.resultSize) : "?";
            tvResultSize.setText(getString(R.string.aio_result_size_format, size));
            tvAioStatus.setVisibility(View.GONE);
        } else if (!running && state.overall == AllInOneState.OS_ERROR) {
            cardResult.setVisibility(View.GONE);
            tvAioStatus.setText(state.errorText);
            tvAioStatus.setVisibility(View.VISIBLE);
        } else if (!running && state.overall == AllInOneState.OS_CANCELLED) {
            cardResult.setVisibility(View.GONE);
            tvAioStatus.setText(R.string.status_cancelled);
            tvAioStatus.setVisibility(View.VISIBLE);
        } else {
            cardResult.setVisibility(View.GONE);
            tvAioStatus.setVisibility(View.GONE);
        }
    }

    private void updateStageRow(TextView tv, int stage, int labelRes) {
        AllInOneState state = AllInOneState.INSTANCE;
        int status = state.stageStatus[stage];
        String glyph;
        int color;
        switch (status) {
            case AllInOneState.SS_ACTIVE:
                glyph = "… ";
                color = R.color.accent;
                break;
            case AllInOneState.SS_DONE:
                glyph = "✓ ";
                color = R.color.success;
                break;
            case AllInOneState.SS_SKIPPED:
                glyph = "– ";
                color = R.color.text_hint;
                break;
            case AllInOneState.SS_ERROR:
                glyph = "✕ ";
                color = R.color.error;
                break;
            default:
                glyph = "○ ";
                color = R.color.text_hint;
                break;
        }
        tv.setText(glyph + getString(labelRes));
        tv.setTextColor(getColor(color));
    }

    private String stageText(int stage) {
        switch (stage) {
            case AllInOneState.STAGE_PROBE:
                return getString(R.string.aio_stage_probe);
            case AllInOneState.STAGE_GET_TEXT:
                return getString(R.string.aio_stage_get_text);
            case AllInOneState.STAGE_TRANSLATE:
                return getString(R.string.aio_stage_translate);
            case AllInOneState.STAGE_REVIEW:
                return getString(R.string.aio_stage_review);
            case AllInOneState.STAGE_BUILD:
                return getString(R.string.aio_stage_build);
            default:
                return "";
        }
    }

    /** One option row (title + hint + check), PipelineActivity pattern. */
    private void addOptionRow(LinearLayout container, int titleRes, int descRes,
                              boolean selected, boolean enabled, Runnable onClick) {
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
        row.setAlpha(enabled ? 1f : 0.4f);
        if (enabled) {
            row.setOnClickListener(v -> {
                if (AllInOneState.INSTANCE.running) {
                    return;
                }
                onClick.run();
            });
        }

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

        container.addView(row);
    }

    private void openModels() {
        startActivity(new Intent(this, ModelsActivity.class));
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final Runnable aioPoller = new Runnable() {
        @Override
        public void run() {
            AllInOneState state = AllInOneState.INSTANCE;
            if (state.version != lastSeenStateVersion) {
                lastSeenStateVersion = state.version;
                updateRunUi();
            }
            pollHandler.postDelayed(this, 500);
        }
    };
}
