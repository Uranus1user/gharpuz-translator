package com.example.gharpuztranslator;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import java.io.File;
import java.util.Locale;

/**
 * Add a subtitle to a video (v6, FFmpeg): soft sub (switchable track,
 * video untouched) or hard sub (burned into the picture).
 *
 * Opened from PipelineActivity after a subtitle is ready (video + SRT
 * path are passed) or from TranslateActivity after a translation is
 * saved (SRT document Uri is passed; the user picks the video here).
 * Output goes to a user-picked SAF folder, remembered for next time.
 */
public class AttachActivity extends AppCompatActivity {

    /** Intent extra: open the app and show the attach stop-confirm dialog. */
    public static final String EXTRA_CONFIRM_STOP = "confirm_stop_attach";
    public static final String EXTRA_VIDEO_URI = "attach_video_uri";
    public static final String EXTRA_VIDEO_NAME = "attach_video_name";
    public static final String EXTRA_SRT_PATH = "attach_srt_path";
    public static final String EXTRA_SRT_URI = "attach_srt_uri";
    public static final String EXTRA_SRT_NAME = "attach_srt_name";
    /** v1.1: reviewed on-screen-text patch file prepared by the caller. */
    public static final String EXTRA_PATCH_PATH = "attach_patch_path";

    private static final int REQ_PICK_VIDEO = 2001;
    private static final int REQ_PICK_FOLDER = 2002;
    private static final int REQ_PICK_SRT = 2003;
    private static final int REQ_OS_REVIEW = 2004;

    // Views
    private TextView tvAttachVideoName;
    private TextView tvAttachSrtName;
    private MaterialCardView cardModeSoft;
    private MaterialCardView cardModeHard;
    private ImageView ivCheckSoft;
    private ImageView ivCheckHard;
    private View sectionHardOpts;
    private View sectionSoftOpts;
    private MaterialButton btnSubSize18;
    private MaterialButton btnSubSize24;
    private MaterialButton btnSubSize32;
    private MaterialButton btnSubColorWhite;
    private MaterialButton btnSubColorYellow;
    private MaterialButton btnSubColorCyan;
    private MaterialButton btnSubOutline1;
    private MaterialButton btnSubOutline2;
    private MaterialButton btnSubPosBottom;
    private MaterialButton btnSubPosTop;
    private Spinner spSubFont;
    private Spinner spSoftLang;
    private EditText etSoftTitle;
    private SwitchCompat switchSoftDefault;
    private SwitchCompat switchSoftForced;
    private MaterialButton btnContainerMp4;
    private MaterialButton btnContainerMkv;
    private TextView tvAttachFolderName;
    private EditText etAttachOutName;
    private MaterialButton btnAttachStart;
    private ProgressBar progressAttach;
    private TextView tvAttachProgress;
    private TextView tvAttachEta;
    private MaterialButton btnAttachCancel;
    private TextView tvAttachStatus;
    private TextView tvAttachResult;
    // v1.1 on-screen texts card
    private SwitchCompat swOnScreen;
    private RadioGroup rgOsScanArea;
    private TextView tvOsStatus;
    private MaterialButton btnOsStop;

    // State (persisted in AppPrefs where it is an option)
    private Uri videoUri;
    private String videoName = "";
    private String srtPath;
    private Uri srtUri;
    private String srtName = "";
    private String mode = AttachService.MODE_SOFT;
    private String container = "mp4";
    private int subSize = 24;
    private String subColor = "white";
    private int subOutline = 1;
    private String subPosition = "bottom";
    private String subFont = AttachService.FONT_VAZIRMATN;
    private String softLang = "fa";
    private boolean softDefault = true;
    private boolean softForced = false;
    private Uri outFolderUri;
    private String outFolderName = "";
    private String autoOutName = "";
    /** True while the dropdowns are being filled programmatically. */
    private boolean updatingSpinners = false;

    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private long lastSeenStateVersion = -1;
    // v1.1 on-screen texts: reviewed patch file (from the caller extra
    // or from this screen's own on-screen job + review).
    private String osPatchPath;
    private boolean osReviewLaunched = false;
    private boolean osJobStartedHere = false;
    private boolean osAttachPending = false;
    private long lastSeenOsVersion = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_attach);
        // v1.0: fold long explanations behind an ⓘ on their section title.
        UiKit.collapseCard(this, R.string.attach_soft_opts_title, "att_soft", false);
        UiKit.foldHints(this);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tvAttachVideoName = findViewById(R.id.tvAttachVideoName);
        tvAttachSrtName = findViewById(R.id.tvAttachSrtName);
        cardModeSoft = findViewById(R.id.cardModeSoft);
        cardModeHard = findViewById(R.id.cardModeHard);
        ivCheckSoft = findViewById(R.id.ivCheckSoft);
        ivCheckHard = findViewById(R.id.ivCheckHard);
        sectionHardOpts = findViewById(R.id.sectionHardOpts);
        sectionSoftOpts = findViewById(R.id.sectionSoftOpts);
        btnSubSize18 = findViewById(R.id.btnSubSize18);
        btnSubSize24 = findViewById(R.id.btnSubSize24);
        btnSubSize32 = findViewById(R.id.btnSubSize32);
        btnSubColorWhite = findViewById(R.id.btnSubColorWhite);
        btnSubColorYellow = findViewById(R.id.btnSubColorYellow);
        btnSubColorCyan = findViewById(R.id.btnSubColorCyan);
        btnSubOutline1 = findViewById(R.id.btnSubOutline1);
        btnSubOutline2 = findViewById(R.id.btnSubOutline2);
        btnSubPosBottom = findViewById(R.id.btnSubPosBottom);
        btnSubPosTop = findViewById(R.id.btnSubPosTop);
        spSubFont = findViewById(R.id.spSubFont);
        spSoftLang = findViewById(R.id.spSoftLang);
        etSoftTitle = findViewById(R.id.etSoftTitle);
        switchSoftDefault = findViewById(R.id.switchSoftDefault);
        switchSoftForced = findViewById(R.id.switchSoftForced);
        btnContainerMp4 = findViewById(R.id.btnContainerMp4);
        btnContainerMkv = findViewById(R.id.btnContainerMkv);
        tvAttachFolderName = findViewById(R.id.tvAttachFolderName);
        etAttachOutName = findViewById(R.id.etAttachOutName);
        btnAttachStart = findViewById(R.id.btnAttachStart);
        progressAttach = findViewById(R.id.progressAttach);
        tvAttachProgress = findViewById(R.id.tvAttachProgress);
        tvAttachEta = findViewById(R.id.tvAttachEta);
        btnAttachCancel = findViewById(R.id.btnAttachCancel);
        tvAttachStatus = findViewById(R.id.tvAttachStatus);
        tvAttachResult = findViewById(R.id.tvAttachResult);

        // v1.1 on-screen texts card.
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

        restoreOptions();
        readExtras();

        findViewById(R.id.btnAttachPickVideo).setOnClickListener(v -> pickVideo());
        findViewById(R.id.btnAttachPickSrt).setOnClickListener(v -> pickSrt());
        cardModeSoft.setOnClickListener(v -> setMode(AttachService.MODE_SOFT));
        cardModeHard.setOnClickListener(v -> setMode(AttachService.MODE_HARD));

        btnSubSize18.setCheckable(true);
        btnSubSize24.setCheckable(true);
        btnSubSize32.setCheckable(true);
        btnSubSize18.setOnClickListener(v -> setSubSize(18));
        btnSubSize24.setOnClickListener(v -> setSubSize(24));
        btnSubSize32.setOnClickListener(v -> setSubSize(32));

        btnSubColorWhite.setCheckable(true);
        btnSubColorYellow.setCheckable(true);
        btnSubColorCyan.setCheckable(true);
        btnSubColorWhite.setOnClickListener(v -> setSubColor("white"));
        btnSubColorYellow.setOnClickListener(v -> setSubColor("yellow"));
        btnSubColorCyan.setOnClickListener(v -> setSubColor("cyan"));

        btnSubOutline1.setCheckable(true);
        btnSubOutline2.setCheckable(true);
        btnSubOutline1.setOnClickListener(v -> setSubOutline(1));
        btnSubOutline2.setOnClickListener(v -> setSubOutline(2));

        btnSubPosBottom.setCheckable(true);
        btnSubPosTop.setCheckable(true);
        btnSubPosBottom.setOnClickListener(v -> setSubPosition("bottom"));
        btnSubPosTop.setOnClickListener(v -> setSubPosition("top"));

        // v7: font + soft-subtitle language as dropdowns.
        updateFontSpinner();
        updateSoftLangSpinner();

        switchSoftDefault.setChecked(softDefault);
        switchSoftDefault.setOnCheckedChangeListener((buttonView, isChecked) -> {
            softDefault = isChecked;
            saveOptions();
        });
        switchSoftForced.setChecked(softForced);
        switchSoftForced.setOnCheckedChangeListener((buttonView, isChecked) -> {
            softForced = isChecked;
            saveOptions();
        });

        btnContainerMp4.setCheckable(true);
        btnContainerMkv.setCheckable(true);
        btnContainerMp4.setOnClickListener(v -> setContainer("mp4"));
        btnContainerMkv.setOnClickListener(v -> setContainer("mkv"));

        findViewById(R.id.btnAttachPickFolder).setOnClickListener(v -> pickFolder());
        btnAttachStart.setOnClickListener(v -> startAttach());
        btnAttachCancel.setOnClickListener(v -> showStopConfirmDialog());

        updateVideoUi();
        updateSrtUi();
        updateFolderUi();
        updateOutNameField(true);
        updateAllOptionsUi();
        updateAttachUi();
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            getIntent().removeExtra(EXTRA_CONFIRM_STOP);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (AttachState.INSTANCE.running) {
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
        pollHandler.removeCallbacks(attachPoller);
        pollHandler.post(attachPoller);
        updateAllOptionsUi();
        updateAttachUi();
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(attachPoller);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_CONFIRM_STOP, false)) {
            intent.removeExtra(EXTRA_CONFIRM_STOP);
            if (AttachState.INSTANCE.running) {
                showStopConfirmDialog();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // v1.1: on-screen review result (no data Uri involved).
        if (requestCode == REQ_OS_REVIEW) {
            osPatchPath = resultCode == RESULT_OK
                    ? OnScreenState.INSTANCE.patchPath : "";
            updateOsUi();
            if (osAttachPending) {
                osAttachPending = false;
                startAttachNow();
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_PICK_VIDEO) {
            onVideoPicked(data.getData());
        } else if (requestCode == REQ_PICK_SRT) {
            onSrtPicked(data.getData());
        } else if (requestCode == REQ_PICK_FOLDER) {
            onFolderPicked(data.getData());
        }
    }

    // ------------------------------------------------------------------ input

    private void readExtras() {
        Intent intent = getIntent();
        if (intent == null) {
            return;
        }
        String videoUriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
        if (videoUriStr != null && !videoUriStr.isEmpty()) {
            videoUri = Uri.parse(videoUriStr);
            videoName = intent.getStringExtra(EXTRA_VIDEO_NAME);
            if (videoName == null) {
                videoName = "";
            }
        }
        srtPath = intent.getStringExtra(EXTRA_SRT_PATH);
        String srtUriStr = intent.getStringExtra(EXTRA_SRT_URI);
        if (srtUriStr != null && !srtUriStr.isEmpty()) {
            srtUri = Uri.parse(srtUriStr);
        }
        srtName = intent.getStringExtra(EXTRA_SRT_NAME);
        if (srtName == null) {
            srtName = "";
        }
        if (srtName.isEmpty() && srtPath != null) {
            srtName = new File(srtPath).getName();
        }
        // v1.1: patches already reviewed by the caller (Pipeline screen).
        String patchPath = intent.getStringExtra(EXTRA_PATCH_PATH);
        if (patchPath != null && !patchPath.isEmpty()
                && new File(patchPath).exists()) {
            osPatchPath = patchPath;
        }
    }

    private void restoreOptions() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        mode = prefs.getString(AppPrefs.KEY_ATTACH_MODE, AttachService.MODE_SOFT);
        if (!AttachService.MODE_HARD.equals(mode)) {
            mode = AttachService.MODE_SOFT;
        }
        container = prefs.getString(AppPrefs.KEY_ATTACH_CONTAINER, "mp4");
        if (!"mkv".equals(container)) {
            container = "mp4";
        }
        subSize = prefs.getInt(AppPrefs.KEY_ATTACH_FONT_SIZE, 24);
        if (subSize != 18 && subSize != 32) {
            subSize = 24;
        }
        subColor = prefs.getString(AppPrefs.KEY_ATTACH_FONT_COLOR, "white");
        if (!"yellow".equals(subColor) && !"cyan".equals(subColor)) {
            subColor = "white";
        }
        subOutline = prefs.getInt(AppPrefs.KEY_ATTACH_OUTLINE, 1);
        if (subOutline != 2) {
            subOutline = 1;
        }
        subPosition = prefs.getString(AppPrefs.KEY_ATTACH_POSITION, "bottom");
        if (!"top".equals(subPosition)) {
            subPosition = "bottom";
        }
        subFont = prefs.getString(AppPrefs.KEY_ATTACH_FONT, AttachService.FONT_VAZIRMATN);
        if (!AttachService.isKnownFont(subFont)) {
            subFont = AttachService.FONT_VAZIRMATN;
        }
        softLang = prefs.getString(AppPrefs.KEY_ATTACH_SOFT_LANG, "fa");
        if (!LanguageList.isSupported(softLang)) {
            softLang = "fa";
        }
        String title = prefs.getString(AppPrefs.KEY_ATTACH_SOFT_TITLE, "");
        softDefault = prefs.getBoolean(AppPrefs.KEY_ATTACH_SOFT_DEFAULT, true);
        softForced = prefs.getBoolean(AppPrefs.KEY_ATTACH_SOFT_FORCED, false);
        String folder = prefs.getString(AppPrefs.KEY_ATTACH_OUT_FOLDER, null);
        if (folder != null && !folder.isEmpty()) {
            outFolderUri = Uri.parse(folder);
            outFolderName = folderNameFromUri(outFolderUri);
        }
        if (etSoftTitle != null && title != null) {
            etSoftTitle.setText(title);
        }
    }

    private void saveOptions() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        String title = etSoftTitle == null || etSoftTitle.getText() == null
                ? "" : etSoftTitle.getText().toString();
        prefs.edit()
                .putString(AppPrefs.KEY_ATTACH_MODE, mode)
                .putString(AppPrefs.KEY_ATTACH_CONTAINER, container)
                .putInt(AppPrefs.KEY_ATTACH_FONT_SIZE, subSize)
                .putString(AppPrefs.KEY_ATTACH_FONT_COLOR, subColor)
                .putInt(AppPrefs.KEY_ATTACH_OUTLINE, subOutline)
                .putString(AppPrefs.KEY_ATTACH_POSITION, subPosition)
                .putString(AppPrefs.KEY_ATTACH_FONT, subFont)
                .putString(AppPrefs.KEY_ATTACH_SOFT_LANG, softLang)
                .putString(AppPrefs.KEY_ATTACH_SOFT_TITLE, title)
                .putBoolean(AppPrefs.KEY_ATTACH_SOFT_DEFAULT, softDefault)
                .putBoolean(AppPrefs.KEY_ATTACH_SOFT_FORCED, softForced)
                .apply();
    }

    private void pickVideo() {
        startActivityForResult(VideoPickers.videoPickerIntent(), REQ_PICK_VIDEO);
    }

    /** v7: pick the subtitle file here (Settings entry has no preset SRT). */
    private void pickSrt() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_SRT);
    }

    private void onSrtPicked(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Temporary grant is enough while the process lives.
        }
        srtUri = uri;
        srtPath = null;
        srtName = queryDisplayName(uri);
        if (srtName.isEmpty()) {
            srtName = "subtitle.srt";
        }
        updateSrtUi();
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
        // v1.1: patches belong to the previous video; drop them.
        osPatchPath = null;
        osReviewLaunched = false;
        osJobStartedHere = false;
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
        updateVideoUi();
        updateOutNameField(true);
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

    private void setMode(String newMode) {
        mode = newMode;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSubSize(int size) {
        subSize = size;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSubColor(String color) {
        subColor = color;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSubOutline(int outline) {
        subOutline = outline;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSubPosition(String position) {
        subPosition = position;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSubFont(String font) {
        subFont = font;
        saveOptions();
        updateAllOptionsUi();
    }

    private void setSoftLang(String lang) {
        softLang = lang;
        saveOptions();
        updateAllOptionsUi();
    }

    /** v7: hard-sub font dropdown (Vazirmatn / Samim / Shabnam / Sahel / System). */
    private void updateFontSpinner() {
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
        spSubFont.setAdapter(adapter);
        spSubFont.setSelection(fontPosition(subFont));
        updatingSpinners = false;
        if (spSubFont.getOnItemSelectedListener() == null) {
            spSubFont.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    setSubFont(fontForPosition(position));
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private static int fontPosition(String font) {
        if (AttachService.FONT_SAMIM.equals(font)) {
            return 1;
        }
        if (AttachService.FONT_SHABNAM.equals(font)) {
            return 2;
        }
        if (AttachService.FONT_SAHEL.equals(font)) {
            return 3;
        }
        if (AttachService.FONT_SYSTEM.equals(font)) {
            return 4;
        }
        return 0;
    }

    private static String fontForPosition(int position) {
        switch (position) {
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

    /** v7: soft-subtitle language dropdown (all 59 ML Kit languages). */
    private void updateSoftLangSpinner() {
        updatingSpinners = true;
        spSoftLang.setAdapter(LanguageList.adapter(this));
        spSoftLang.setSelection(LanguageList.indexOf(softLang));
        updatingSpinners = false;
        if (spSoftLang.getOnItemSelectedListener() == null) {
            spSoftLang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (updatingSpinners) {
                        return;
                    }
                    String code = LanguageList.codeAt(position);
                    if (code != null && !code.equals(softLang)) {
                        setSoftLang(code);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }
    }

    private void setContainer(String newContainer) {
        container = newContainer;
        saveOptions();
        updateAllOptionsUi();
        updateOutNameField(true);
    }

    /** One visible selected-state pattern for every option on this screen. */
    private void updateAllOptionsUi() {
        boolean hard = AttachService.MODE_HARD.equals(mode);
        SelectedState.applyCard(cardModeSoft, this, !hard);
        SelectedState.applyCard(cardModeHard, this, hard);
        ivCheckSoft.setColorFilter(ThemeHelper.accentColor(this), PorterDuff.Mode.SRC_IN);
        ivCheckHard.setColorFilter(ThemeHelper.accentColor(this), PorterDuff.Mode.SRC_IN);
        SelectedState.setCheckVisible(ivCheckSoft, !hard);
        SelectedState.setCheckVisible(ivCheckHard, hard);
        sectionHardOpts.setVisibility(hard ? View.VISIBLE : View.GONE);
        sectionSoftOpts.setVisibility(hard ? View.GONE : View.VISIBLE);

        SelectedState.applyButton(btnSubSize18, this, subSize == 18);
        SelectedState.applyButton(btnSubSize24, this, subSize == 24);
        SelectedState.applyButton(btnSubSize32, this, subSize == 32);
        SelectedState.applyButton(btnSubColorWhite, this, "white".equals(subColor));
        SelectedState.applyButton(btnSubColorYellow, this, "yellow".equals(subColor));
        SelectedState.applyButton(btnSubColorCyan, this, "cyan".equals(subColor));
        SelectedState.applyButton(btnSubOutline1, this, subOutline == 1);
        SelectedState.applyButton(btnSubOutline2, this, subOutline == 2);
        SelectedState.applyButton(btnSubPosBottom, this, "bottom".equals(subPosition));
        SelectedState.applyButton(btnSubPosTop, this, "top".equals(subPosition));
        // v7: font + soft language live in dropdowns now; keep their
        // selections in sync with the persisted options.
        updatingSpinners = true;
        spSubFont.setSelection(fontPosition(subFont));
        spSoftLang.setSelection(LanguageList.indexOf(softLang));
        updatingSpinners = false;
        SelectedState.applyButton(btnContainerMp4, this, "mp4".equals(container));
        SelectedState.applyButton(btnContainerMkv, this, "mkv".equals(container));
    }

    private void updateVideoUi() {
        if (videoUri == null) {
            tvAttachVideoName.setText(R.string.no_video_selected);
        } else {
            tvAttachVideoName.setText(getString(R.string.video_info,
                    videoName.isEmpty() ? "video" : videoName));
        }
    }

    private void updateSrtUi() {
        if (srtName != null && !srtName.isEmpty()) {
            tvAttachSrtName.setText(getString(R.string.attach_srt_info, srtName));
        } else if (srtPath != null && !srtPath.isEmpty()) {
            tvAttachSrtName.setText(getString(R.string.attach_srt_info,
                    new File(srtPath).getName()));
        } else if (srtUri != null) {
            tvAttachSrtName.setText(getString(R.string.attach_srt_info,
                    queryDisplayName(srtUri)));
        } else {
            tvAttachSrtName.setText(R.string.attach_no_srt);
        }
    }

    private void updateFolderUi() {
        if (outFolderUri == null) {
            tvAttachFolderName.setText(R.string.attach_no_folder);
        } else {
            tvAttachFolderName.setText(getString(R.string.attach_folder_info,
                    outFolderName.isEmpty() ? "…" : outFolderName));
        }
    }

    // ------------------------------------------------------------------ run

    private void startAttach() {
        if (AttachState.INSTANCE.running) {
            toast(R.string.err_pipeline_busy);
            return;
        }
        if (videoUri == null) {
            toast(R.string.err_no_video);
            return;
        }
        if (srtPath == null && srtUri == null) {
            toast(R.string.err_attach_no_srt);
            return;
        }
        if (outFolderUri == null) {
            toast(R.string.err_attach_no_folder);
            return;
        }
        // v1.1 feature 4: read + translate on-screen texts first, let
        // the user review them, then attach with the patches included.
        if (AppPrefs.osEnabled(this) && osPatchPath == null) {
            osAttachPending = true;
            startOnScreenJob();
            return;
        }
        startAttachNow();
    }

    private void startAttachNow() {
        saveOptions();
        String outName = sanitizedOutName();
        Intent intent = new Intent(this, AttachService.class);
        intent.setAction(AttachService.ACTION_START_ATTACH);
        intent.putExtra(AttachService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(AttachService.EXTRA_VIDEO_NAME, videoName);
        if (srtPath != null) {
            intent.putExtra(AttachService.EXTRA_SRT_PATH, srtPath);
        }
        if (srtUri != null) {
            intent.putExtra(AttachService.EXTRA_SRT_URI, srtUri.toString());
        }
        intent.putExtra(AttachService.EXTRA_SRT_NAME, srtName);
        intent.putExtra(AttachService.EXTRA_MODE, mode);
        intent.putExtra(AttachService.EXTRA_CONTAINER, container);
        intent.putExtra(AttachService.EXTRA_OUT_FOLDER_URI, outFolderUri.toString());
        intent.putExtra(AttachService.EXTRA_OUT_NAME, outName);
        intent.putExtra(AttachService.EXTRA_SUB_SIZE, subSize);
        intent.putExtra(AttachService.EXTRA_SUB_COLOR, subColor);
        intent.putExtra(AttachService.EXTRA_SUB_OUTLINE, subOutline);
        intent.putExtra(AttachService.EXTRA_SUB_POSITION, subPosition);
        intent.putExtra(AttachService.EXTRA_SUB_FONT, subFont);
        intent.putExtra(AttachService.EXTRA_SOFT_LANG, softLang);
        intent.putExtra(AttachService.EXTRA_SOFT_TITLE,
                etSoftTitle == null || etSoftTitle.getText() == null
                        ? "" : etSoftTitle.getText().toString());
        intent.putExtra(AttachService.EXTRA_SOFT_DEFAULT, softDefault);
        intent.putExtra(AttachService.EXTRA_SOFT_FORCED, softForced);
        intent.putExtra(AttachService.EXTRA_NOTIFS, AppPrefs.pipeNotifsEnabled(this));
        // v1.1: reviewed on-screen patches + cover options.
        if (osPatchPath != null && !osPatchPath.isEmpty()) {
            SharedPreferences prefs = AppPrefs.prefs(this);
            intent.putExtra(AttachService.EXTRA_PATCH_PATH, osPatchPath);
            intent.putExtra(AttachService.EXTRA_COVER_OPACITY,
                    AppPrefs.hsOpacity(this));
            intent.putExtra(AttachService.EXTRA_COVER_BOX_COLOR,
                    prefs.getString(AppPrefs.KEY_HS_BOX_COLOR, AppPrefs.HS_BOX_BLACK));
            intent.putExtra(AttachService.EXTRA_COVER_TEXT_COLOR,
                    prefs.getString(AppPrefs.KEY_HS_TEXT_COLOR, AppPrefs.HS_TEXT_WHITE));
            intent.putExtra(AttachService.EXTRA_COVER_FONT,
                    prefs.getString(AppPrefs.KEY_HS_FONT, AttachService.FONT_VAZIRMATN));
            intent.putExtra(AttachService.EXTRA_COVER_POSITION,
                    prefs.getInt(AppPrefs.KEY_HS_POSITION, AppPrefs.HS_POS_AUTO));
        }
        ContextCompat.startForegroundService(this, intent);
        updateAttachUi();
    }

    // ------------------------------------------------- v1.1 on-screen texts

    private void startOnScreenJob() {
        if (OnScreenState.INSTANCE.running || videoUri == null) {
            osAttachPending = false;
            return;
        }
        SharedPreferences prefs = AppPrefs.prefs(this);
        int mode = prefs.getInt(AppPrefs.KEY_PIPE_TRANSLATE,
                PipelineService.TRANSLATE_NONE);
        if (mode == PipelineService.TRANSLATE_NONE) {
            mode = PipelineService.TRANSLATE_MLKIT;
        }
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
            mode = PipelineService.TRANSLATE_MLKIT;
        }
        String tgtLang = LanguageList.isSupported(softLang)
                ? softLang : AppPrefs.getTargetLang(this);
        osReviewLaunched = false;
        osJobStartedHere = true;
        Intent intent = new Intent(this, OnScreenService.class);
        intent.setAction(OnScreenService.ACTION_START);
        intent.putExtra(OnScreenService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(OnScreenService.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(OnScreenService.EXTRA_SRC_LANG, AppPrefs.getSourceLang(this));
        intent.putExtra(OnScreenService.EXTRA_TGT_LANG, tgtLang);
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
                tvOsStatus.setText(R.string.v11_os_none_found);
                tvOsStatus.setVisibility(View.VISIBLE);
                osPatchPath = "";
                if (osAttachPending) {
                    osAttachPending = false;
                    startAttachNow();
                }
            } else {
                tvOsStatus.setText(os.progressText);
                tvOsStatus.setVisibility(View.VISIBLE);
                Intent review = new Intent(this, OnScreenReviewActivity.class);
                review.putExtra(OnScreenReviewActivity.EXTRA_PATCH_PATH, os.patchPath);
                startActivityForResult(review, REQ_OS_REVIEW);
            }
        } else if (os.stage == OnScreenState.STAGE_ERROR && osJobStartedHere) {
            tvOsStatus.setText(os.errorText);
            tvOsStatus.setVisibility(View.VISIBLE);
            if (osAttachPending) {
                // The optional patch step failed; attach without patches.
                osAttachPending = false;
                osPatchPath = "";
                startAttachNow();
            }
        } else if (os.stage == OnScreenState.STAGE_CANCELLED && osJobStartedHere) {
            tvOsStatus.setText(R.string.v11_os_cancelled);
            tvOsStatus.setVisibility(View.VISIBLE);
            osAttachPending = false;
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

    private void showStopConfirmDialog() {
        if (!AttachState.INSTANCE.running) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_stop_title)
                .setMessage(R.string.dialog_stop_msg)
                .setPositiveButton(R.string.dialog_stop_yes, (dialog, which) -> doStopAttach())
                .setNegativeButton(R.string.dialog_stop_no, null)
                .show();
    }

    private void doStopAttach() {
        if (!AttachState.INSTANCE.running) {
            return;
        }
        Intent intent = new Intent(this, AttachService.class);
        intent.setAction(AttachService.ACTION_STOP);
        startService(intent);
    }

    private void updateAttachUi() {
        AttachState state = AttachState.INSTANCE;
        boolean running = state.running;

        btnAttachStart.setEnabled(!running);
        btnAttachCancel.setVisibility(running ? View.VISIBLE : View.GONE);

        if (running) {
            progressAttach.setVisibility(View.VISIBLE);
            if (state.progressPct >= 0) {
                progressAttach.setIndeterminate(false);
                progressAttach.setMax(100);
                progressAttach.setProgress(state.progressPct);
            } else {
                progressAttach.setIndeterminate(true);
            }
            String detail = state.progressText.isEmpty()
                    ? getString(R.string.stage_attach_running)
                    : getString(R.string.stage_attach_running) + " — " + state.progressText;
            tvAttachProgress.setText(detail);
            tvAttachProgress.setVisibility(View.VISIBLE);
            if (state.etaSeconds > 0) {
                tvAttachEta.setText(getString(R.string.eta_format, formatEta(state.etaSeconds)));
                tvAttachEta.setVisibility(View.VISIBLE);
            } else {
                tvAttachEta.setVisibility(View.GONE);
            }
            tvAttachStatus.setVisibility(View.GONE);
            tvAttachResult.setVisibility(View.GONE);
        } else {
            progressAttach.setVisibility(View.GONE);
            tvAttachProgress.setVisibility(View.GONE);
            tvAttachEta.setVisibility(View.GONE);
            if (state.stage == AttachState.STAGE_DONE) {
                tvAttachStatus.setText(R.string.attach_done);
                tvAttachStatus.setVisibility(View.VISIBLE);
                String size = state.resultSize >= 0
                        ? AppPrefs.formatSize(state.resultSize) : "?";
                String duration = state.durationSec > 0
                        ? formatEta((long) state.durationSec) : "?";
                tvAttachResult.setText(getString(R.string.attach_result_format,
                        state.resultName, size, duration));
                tvAttachResult.setVisibility(View.VISIBLE);
            } else if (state.stage == AttachState.STAGE_ERROR) {
                tvAttachStatus.setText(state.errorText);
                tvAttachStatus.setVisibility(View.VISIBLE);
                tvAttachResult.setVisibility(View.GONE);
            } else if (state.stage == AttachState.STAGE_CANCELLED) {
                tvAttachStatus.setText(R.string.status_cancelled);
                tvAttachStatus.setVisibility(View.VISIBLE);
                tvAttachResult.setVisibility(View.GONE);
            }
        }
    }

    // ------------------------------------------------------------------ names

    private String defaultOutName() {
        String base = "video";
        if (videoName != null && !videoName.isEmpty()) {
            base = videoName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
        }
        return base + "_subtitled." + container;
    }

    private void updateOutNameField(boolean force) {
        if (etAttachOutName == null) {
            return;
        }
        if (!force && etAttachOutName.getText() != null
                && etAttachOutName.getText().length() > 0) {
            return;
        }
        autoOutName = defaultOutName();
        etAttachOutName.setText(autoOutName);
    }

    /** Sanitizes the output name; forces the chosen container extension. */
    private String sanitizedOutName() {
        String raw = etAttachOutName == null || etAttachOutName.getText() == null
                ? "" : etAttachOutName.getText().toString();
        String clean = raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (clean.isEmpty()) {
            clean = defaultOutName();
        }
        String ext = "." + container;
        if (clean.toLowerCase(Locale.US).endsWith(".mp4")
                || clean.toLowerCase(Locale.US).endsWith(".mkv")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        return clean + ext;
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

    private final Runnable attachPoller = new Runnable() {
        @Override
        public void run() {
            AttachState state = AttachState.INSTANCE;
            if (state.version != lastSeenStateVersion) {
                lastSeenStateVersion = state.version;
                updateAttachUi();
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
