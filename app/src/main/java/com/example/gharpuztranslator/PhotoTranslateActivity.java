package com.example.gharpuztranslator;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.gms.tasks.Tasks;
import com.google.android.material.button.MaterialButton;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Photo translation (v1.0 rewrite).
 *
 * Why it did not translate before (found by reading the v1.2 code):
 *  1. "Auto" source language (the default) stopped the whole job when
 *     ML Kit could not identify the language of the OCR text — common
 *     for short sign / menu text — with "language not detected".
 *  2. The list of downloaded ML Kit models was read once, async, when
 *     the screen opened and never refreshed, so after downloading a
 *     model in the Models screen (or if the read had not finished yet)
 *     the screen kept saying the model is missing.
 *  3. Every OCR error was swallowed and reported as "no text found",
 *     and the result list was a ListView inside a ScrollView (shows one
 *     row only).
 * Now: auto-detect falls back to a usable language and says so, model
 * state is checked on the spot and can be downloaded right here, errors
 * are shown with their reason, OCR groups lines into paragraphs and
 * translates whole paragraphs, and images are downscaled by their long
 * edge with EXIF rotation applied.
 */
public class PhotoTranslateActivity extends AppCompatActivity {

    private static final int REQ_PICK_IMAGE = 4001;
    private static final int REQ_CAMERA = 4002;
    private static final int MAX_PHOTO_EDGE = 2560;

    /** "auto": sample the photo's own background around each text block. */
    private static final String KEY_AUTO = "auto";
    private static final String[] BOX_KEYS = {KEY_AUTO, AppPrefs.HS_BOX_BLACK, AppPrefs.HS_BOX_WHITE};
    private static final String[] TEXT_KEYS = {KEY_AUTO, AppPrefs.HS_TEXT_WHITE, AppPrefs.HS_TEXT_YELLOW,
            AppPrefs.HS_TEXT_CYAN, AppPrefs.HS_TEXT_BLACK};

    private ImageView imgPhoto;
    private TextView txtNoImage;
    private MaterialButton btnPickImage;
    private MaterialButton btnCamera;
    private Spinner spSrcLang;
    private Spinner spTgtLang;
    private Spinner spEngine;
    private Spinner spResultMode;
    private Spinner spBoxColor;
    private Spinner spTextColor;
    private TextView txtDetected;
    private TextView tvNoGguf;
    private MaterialButton btnOpenModels;
    private View coverOptions;
    private SeekBar seekOpacity;
    private TextView txtOpacityVal;
    private MaterialButton btnTranslate;
    private MaterialButton btnCancel;
    private ProgressBar progressBar;
    private TextView txtStatus;
    private View resultActions;
    private MaterialButton btnSaveImage;
    private MaterialButton btnShareImage;
    private LinearLayout blocksContainer;

    private Bitmap photoBitmap;
    private Bitmap overlayBitmap;
    private List<PhotoOcr.Block> blocks = new ArrayList<>();
    private List<String> translations = new ArrayList<>();
    private boolean srcAuto = true;
    private String srcLang = "en";
    private String tgtLang = "fa";
    private String lastTargetForOverlay = "fa";
    private int translateMode = PipelineService.TRANSLATE_MLKIT;
    private final List<GgufModelCatalog.Model> ggufModels = new ArrayList<>();
    private String selectedGgufDownloaded;
    private File customGgufFile;
    private int resultMode = AppPrefs.PH_RESULT_OVERLAY;
    private int opacity = 90;
    private String boxColor = KEY_AUTO;
    private String textColor = KEY_AUTO;
    private boolean showingOriginal;
    private final android.os.Handler compareHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable compareShow = () -> showOriginalWhileHeld(true);
    private volatile boolean running = false;
    private volatile boolean cancelFlag = false;
    private boolean destroyed = false;
    private File cameraFile;
    private Typeface overlayTypeface;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    // Zoom
    private final Matrix imageMatrix = new Matrix();
    private float fitScale = 1f;
    private float currentScale = 1f;
    private float transX = 0f;
    private float transY = 0f;
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_photo_translate);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        imgPhoto = findViewById(R.id.imgPhoto);
        txtNoImage = findViewById(R.id.txtNoImage);
        btnPickImage = findViewById(R.id.btnPickImage);
        btnCamera = findViewById(R.id.btnCamera);
        spSrcLang = findViewById(R.id.spSrcLang);
        spTgtLang = findViewById(R.id.spTgtLang);
        spEngine = findViewById(R.id.spEngine);
        spResultMode = findViewById(R.id.spResultMode);
        spBoxColor = findViewById(R.id.spBoxColor);
        spTextColor = findViewById(R.id.spTextColor);
        txtDetected = findViewById(R.id.txtDetected);
        tvNoGguf = findViewById(R.id.tvNoGguf);
        btnOpenModels = findViewById(R.id.btnOpenModels);
        coverOptions = findViewById(R.id.coverOptions);
        seekOpacity = findViewById(R.id.seekOpacity);
        txtOpacityVal = findViewById(R.id.txtOpacityVal);
        btnTranslate = findViewById(R.id.btnTranslate);
        btnCancel = findViewById(R.id.btnCancel);
        progressBar = findViewById(R.id.progressBar);
        txtStatus = findViewById(R.id.txtStatus);
        resultActions = findViewById(R.id.resultActions);
        btnSaveImage = findViewById(R.id.btnSaveImage);
        btnShareImage = findViewById(R.id.btnShareImage);
        blocksContainer = findViewById(R.id.blocksContainer);

        UiKit.collapsible(findViewById(R.id.hdrDisplay), findViewById(R.id.bodyDisplay),
                "ph_display", false);
        loadPrefs();
        setupZoom();
        setupLanguageSpinners();
        setupOptionSpinners();
        wireButtons();
        updateRunningUi();
        if (savedInstanceState != null) {
            String cam = savedInstanceState.getString("camera_file");
            if (cam != null) {
                cameraFile = new File(cam);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Models may have been downloaded / deleted in the Models screen.
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
        selectedGgufDownloaded = AppPrefs.prefs(this)
                .getString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, null);
        setupEngineSpinner();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (cameraFile != null) {
            outState.putString("camera_file", cameraFile.getAbsolutePath());
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        cancelFlag = true;
        executor.shutdownNow();
        imgPhoto.setImageBitmap(null);
        recycle(overlayBitmap);
        recycle(photoBitmap);
        super.onDestroy();
    }

    private static void recycle(Bitmap b) {
        if (b != null && !b.isRecycled()) {
            b.recycle();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) {
            return;
        }
        if (requestCode == REQ_PICK_IMAGE && data != null && data.getData() != null) {
            loadPhoto(data.getData());
        } else if (requestCode == REQ_CAMERA && cameraFile != null && cameraFile.exists()) {
            loadPhoto(Uri.fromFile(cameraFile));
        }
    }

    // ------------------------------------------------------------ prefs / options

    private void loadPrefs() {
        SharedPreferences prefs = AppPrefs.prefs(this);
        srcAuto = prefs.getBoolean(AppPrefs.KEY_PH_SRC_AUTO, true);
        String src = prefs.getString(AppPrefs.KEY_PH_SRC_LANG, "en");
        srcLang = LanguageList.isSupported(src) ? src : "en";
        String tgt = prefs.getString(AppPrefs.KEY_PH_TGT_LANG, AppPrefs.getTargetLang(this));
        tgtLang = LanguageList.isSupported(tgt) ? tgt : "fa";
        translateMode = prefs.getInt(AppPrefs.KEY_PH_TRANSLATE_MODE, PipelineService.TRANSLATE_MLKIT);
        if (translateMode != PipelineService.TRANSLATE_GGUF
                && translateMode != PipelineService.TRANSLATE_GGUF_CUSTOM) {
            translateMode = PipelineService.TRANSLATE_MLKIT;
        }
        resultMode = prefs.getInt(AppPrefs.KEY_PH_RESULT_MODE, AppPrefs.PH_RESULT_OVERLAY)
                == AppPrefs.PH_RESULT_LIST ? AppPrefs.PH_RESULT_LIST : AppPrefs.PH_RESULT_OVERLAY;
        opacity = AppPrefs.phOpacity(this);
        String box = prefs.getString(AppPrefs.KEY_PH_BOX_COLOR, KEY_AUTO);
        boxColor = KEY_AUTO;
        for (String k : BOX_KEYS) {
            if (k.equals(box)) {
                boxColor = k;
            }
        }
        String tc = prefs.getString(AppPrefs.KEY_PH_TEXT_COLOR, KEY_AUTO);
        textColor = KEY_AUTO;
        for (String k : TEXT_KEYS) {
            if (k.equals(tc)) {
                textColor = k;
            }
        }
        selectedGgufDownloaded = prefs.getString(AppPrefs.KEY_PIPE_GGUF_DOWNLOADED, null);
        customGgufFile = AppPrefs.getPipeGgufCustomFile(this);
    }

    private void savePrefs() {
        AppPrefs.prefs(this).edit()
                .putBoolean(AppPrefs.KEY_PH_SRC_AUTO, srcAuto)
                .putString(AppPrefs.KEY_PH_SRC_LANG, srcLang)
                .putString(AppPrefs.KEY_PH_TGT_LANG, tgtLang)
                .putInt(AppPrefs.KEY_PH_TRANSLATE_MODE, translateMode)
                .putInt(AppPrefs.KEY_PH_RESULT_MODE, resultMode)
                .putInt(AppPrefs.KEY_PH_OPACITY, opacity)
                .putString(AppPrefs.KEY_PH_BOX_COLOR, boxColor)
                .putString(AppPrefs.KEY_PH_TEXT_COLOR, textColor)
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
        findViewById(R.id.btnSwapLang).setOnClickListener(v -> {
            String newSrc = tgtLang;
            String newTgt = srcAuto ? (tgtLang.equals("en") ? "fa" : "en") : srcLang;
            srcAuto = false;
            srcLang = newSrc;
            tgtLang = newTgt;
            savePrefs();
            setupLanguageSpinners();
        });
    }

    /** One dropdown: Google ML Kit, each downloaded GGUF model, custom file. */
    private void setupEngineSpinner() {
        ggufModels.clear();
        File dir = new File(getFilesDir(), "models");
        for (GgufModelCatalog.Model model : GgufModelCatalog.MODELS) {
            File file = new File(dir, model.fileName);
            if (file.exists() && file.length() == model.sizeBytes) {
                ggufModels.add(model);
            }
        }
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.engine_mlkit));
        int sel = 0;
        for (int i = 0; i < ggufModels.size(); i++) {
            GgufModelCatalog.Model m = ggufModels.get(i);
            labels.add(getString(R.string.ph_engine_gguf_item, m.displayName));
            if (translateMode == PipelineService.TRANSLATE_GGUF
                    && m.fileName.equals(selectedGgufDownloaded)) {
                sel = i + 1;
            }
        }
        if (customGgufFile != null) {
            labels.add(getString(R.string.pipe_tr_opt_custom));
            if (translateMode == PipelineService.TRANSLATE_GGUF_CUSTOM) {
                sel = labels.size() - 1;
            }
        }
        if (sel == 0 && translateMode != PipelineService.TRANSLATE_MLKIT) {
            translateMode = PipelineService.TRANSLATE_MLKIT; // chosen model gone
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
        boolean none = ggufModels.isEmpty() && customGgufFile == null;
        tvNoGguf.setVisibility(none ? View.VISIBLE : View.GONE);
        btnOpenModels.setVisibility(none ? View.VISIBLE : View.GONE);
    }

    private void setupOptionSpinners() {
        UiKit.spinner(spResultMode, new String[]{getString(R.string.ph_mode_overlay),
                getString(R.string.ph_mode_list)},
                resultMode == AppPrefs.PH_RESULT_LIST ? 1 : 0, pos -> {
                    resultMode = pos == 1 ? AppPrefs.PH_RESULT_LIST : AppPrefs.PH_RESULT_OVERLAY;
                    savePrefs();
                    coverOptions.setVisibility(pos == 0 ? View.VISIBLE : View.GONE);
                    showResult();
                });
        coverOptions.setVisibility(resultMode == AppPrefs.PH_RESULT_OVERLAY
                ? View.VISIBLE : View.GONE);
        int bsel = 0;
        for (int i = 0; i < BOX_KEYS.length; i++) {
            if (BOX_KEYS[i].equals(boxColor)) {
                bsel = i;
            }
        }
        UiKit.spinner(spBoxColor, new String[]{getString(R.string.ph_color_auto_bg),
                getString(R.string.hs_box_black), getString(R.string.hs_box_white)},
                bsel, pos -> {
                    boxColor = BOX_KEYS[pos];
                    savePrefs();
                    redrawOverlayIfNeeded();
                });
        int tsel = 0;
        for (int i = 0; i < TEXT_KEYS.length; i++) {
            if (TEXT_KEYS[i].equals(textColor)) {
                tsel = i;
            }
        }
        UiKit.spinner(spTextColor, new String[]{getString(R.string.ph_color_auto_text),
                getString(R.string.hs_text_white),
                getString(R.string.hs_text_yellow), getString(R.string.hs_text_cyan),
                getString(R.string.hs_text_black)}, tsel, pos -> {
                    textColor = TEXT_KEYS[pos];
                    savePrefs();
                    redrawOverlayIfNeeded();
                });
        seekOpacity.setProgress(opacity);
        txtOpacityVal.setText(getString(R.string.percent_format, opacity));
        seekOpacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                opacity = progress;
                txtOpacityVal.setText(getString(R.string.percent_format, progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                savePrefs();
                redrawOverlayIfNeeded();
            }
        });
    }

    private void wireButtons() {
        btnPickImage.setOnClickListener(v -> pickImage());
        btnCamera.setOnClickListener(v -> takePhoto());
        btnOpenModels.setOnClickListener(v -> openModels(ModelsActivity.TAB_GGUF, null));
        btnTranslate.setOnClickListener(v -> startTranslate());
        btnCancel.setOnClickListener(v -> {
            cancelFlag = true;
            setStatus(getString(R.string.ph_status_cancelling));
        });
        btnSaveImage.setOnClickListener(v -> saveOverlayImage());
        btnShareImage.setOnClickListener(v -> shareOverlayImage());
        findViewById(R.id.btnCopyAll).setOnClickListener(v -> copyAll());
    }

    private void openModels(int tab, String lang) {
        Intent intent = new Intent(this, ModelsActivity.class);
        intent.putExtra(ModelsActivity.EXTRA_TAB, tab);
        if (lang != null) {
            intent.putExtra(ModelsActivity.EXTRA_GOOGLE_LANG, lang);
        }
        startActivity(intent);
    }

    // ------------------------------------------------------------ photo in

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, REQ_PICK_IMAGE);
        } catch (Exception e) {
            toast(R.string.err_read_file);
        }
    }

    private void takePhoto() {
        File dir = new File(getCacheDir(), "camera");
        if (!dir.exists() && !dir.mkdirs()) {
            toast(R.string.ph_err_camera);
            return;
        }
        cameraFile = new File(dir, "capture_" + System.currentTimeMillis() + ".jpg");
        Uri uri = FileProvider.getUriForFile(this,
                "com.example.gharpuztranslator.fileprovider", cameraFile);
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
        intent.setClipData(ClipData.newRawUri("", uri));
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_CAMERA);
        } catch (Exception e) {
            toast(R.string.ph_err_camera);
        }
    }

    private void loadPhoto(final Uri uri) {
        setStatus(getString(R.string.ph_status_loading));
        executor.execute(() -> {
            Bitmap bitmap = decodePhoto(uri);
            runOnUiThread(() -> {
                if (destroyed) {
                    recycle(bitmap);
                    return;
                }
                if (bitmap == null) {
                    setStatus(getString(R.string.ph_err_decode));
                    return;
                }
                setStatus(null);
                setPhoto(bitmap);
            });
        });
    }

    private void setPhoto(Bitmap bitmap) {
        imgPhoto.setImageBitmap(null);
        recycle(photoBitmap);
        recycle(overlayBitmap);
        overlayBitmap = null;
        photoBitmap = bitmap;
        blocks = new ArrayList<>();
        translations = new ArrayList<>();
        txtDetected.setVisibility(View.GONE);
        resultActions.setVisibility(View.GONE);
        blocksContainer.removeAllViews();
        txtNoImage.setVisibility(View.GONE);
        imgPhoto.setImageBitmap(bitmap);
        imgPhoto.post(this::fitImage);
    }

    /** Decodes with the long edge capped and EXIF orientation applied. */
    private Bitmap decodePhoto(Uri uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            int longEdge = Math.max(bounds.outWidth, bounds.outHeight);
            while (longEdge / (sample * 2) >= MAX_PHOTO_EDGE) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bitmap;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                bitmap = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bitmap == null) {
                return null;
            }
            // Exact cap of the long edge (inSampleSize is a power of two).
            int le = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (le > MAX_PHOTO_EDGE) {
                float s = MAX_PHOTO_EDGE / (float) le;
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap,
                        Math.max(1, Math.round(bitmap.getWidth() * s)),
                        Math.max(1, Math.round(bitmap.getHeight() * s)), true);
                if (scaled != bitmap) {
                    bitmap.recycle();
                }
                bitmap = scaled;
            }
            return applyExifRotation(uri, bitmap);
        } catch (OutOfMemoryError e) {
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap applyExifRotation(Uri uri, Bitmap bitmap) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return bitmap;
            }
            ExifInterface exif = new ExifInterface(in);
            int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            Matrix matrix = new Matrix();
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    matrix.postRotate(90);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    matrix.postRotate(180);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    matrix.postRotate(270);
                    break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                    matrix.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                    matrix.postScale(1, -1);
                    break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    matrix.postRotate(90);
                    matrix.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    matrix.postRotate(270);
                    matrix.postScale(-1, 1);
                    break;
                default:
                    return bitmap;
            }
            Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                    bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (rotated != bitmap) {
                bitmap.recycle();
            }
            return rotated;
        } catch (Exception e) {
            return bitmap;
        }
    }

    // ------------------------------------------------------------ zoom

    private void setupZoom() {
        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float newScale = clampScale(currentScale * detector.getScaleFactor());
                        float factor = newScale / currentScale;
                        float fx = detector.getFocusX();
                        float fy = detector.getFocusY();
                        transX = fx - (fx - transX) * factor;
                        transY = fy - (fy - transY) * factor;
                        currentScale = newScale;
                        clampTranslation();
                        applyMatrix();
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        fitImage();
                        return true;
                    }
                });
        imgPhoto.setOnTouchListener((v, event) -> {
            if (photoBitmap == null) {
                return false;
            }
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    downX = event.getX();
                    downY = event.getY();
                    if (overlayBitmap != null && resultMode == AppPrefs.PH_RESULT_OVERLAY) {
                        compareHandler.postDelayed(compareShow, 350);
                    }
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() > 1 || Math.hypot(event.getX() - downX,
                            event.getY() - downY) > 24) {
                        compareHandler.removeCallbacks(compareShow);
                    }
                    if (!scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                        transX += event.getX() - lastTouchX;
                        transY += event.getY() - lastTouchY;
                        clampTranslation();
                        applyMatrix();
                    }
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    compareHandler.removeCallbacks(compareShow);
                    if (showingOriginal) {
                        showOriginalWhileHeld(false);
                    }
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    private float downX, downY;

    /** Press and hold the photo to see the original; release to see the translation. */
    private void showOriginalWhileHeld(boolean original) {
        if (photoBitmap == null || overlayBitmap == null) {
            return;
        }
        showingOriginal = original;
        imgPhoto.setImageBitmap(original ? photoBitmap : overlayBitmap);
        applyMatrix();
        if (original) {
            imgPhoto.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        }
    }

    private Bitmap shownBitmap() {
        return resultMode == AppPrefs.PH_RESULT_OVERLAY && overlayBitmap != null
                ? overlayBitmap : photoBitmap;
    }

    private void fitImage() {
        Bitmap bitmap = shownBitmap();
        if (bitmap == null || imgPhoto.getWidth() <= 0 || imgPhoto.getHeight() <= 0) {
            return;
        }
        fitScale = Math.min((float) imgPhoto.getWidth() / bitmap.getWidth(),
                (float) imgPhoto.getHeight() / bitmap.getHeight());
        currentScale = fitScale;
        transX = (imgPhoto.getWidth() - bitmap.getWidth() * fitScale) / 2f;
        transY = (imgPhoto.getHeight() - bitmap.getHeight() * fitScale) / 2f;
        applyMatrix();
    }

    private float clampScale(float scale) {
        return Math.max(fitScale * 0.9f, Math.min(fitScale * 8f, scale));
    }

    private void clampTranslation() {
        Bitmap bitmap = shownBitmap();
        if (bitmap == null) {
            return;
        }
        float sw = bitmap.getWidth() * currentScale;
        float sh = bitmap.getHeight() * currentScale;
        float vw = imgPhoto.getWidth();
        float vh = imgPhoto.getHeight();
        transX = sw <= vw ? (vw - sw) / 2f : Math.max(vw - sw, Math.min(0, transX));
        transY = sh <= vh ? (vh - sh) / 2f : Math.max(vh - sh, Math.min(0, transY));
    }

    private void applyMatrix() {
        imageMatrix.reset();
        imageMatrix.postScale(currentScale, currentScale);
        imageMatrix.postTranslate(transX, transY);
        imgPhoto.setImageMatrix(imageMatrix);
    }

    // ------------------------------------------------------------ translate

    private void startTranslate() {
        if (running) {
            return;
        }
        if (photoBitmap == null) {
            toast(R.string.ph_no_image);
            return;
        }
        final String tgt = tgtLang;
        final boolean auto = srcAuto;
        final String manualSrc = srcLang;
        final int mode = translateMode;
        running = true;
        cancelFlag = false;
        updateRunningUi();
        progressBar.setProgress(0);
        showProgress(-1);
        setStatus(getString(R.string.ph_status_ocr));
        final Bitmap bitmap = photoBitmap;
        executor.execute(() -> runTranslate(bitmap, auto, manualSrc, tgt, mode, false));
    }

    /** Worker: OCR → language → model check → translate → show. */
    private void runTranslate(Bitmap bitmap, boolean auto, String manualSrc, String tgt,
                              int mode, boolean modelsConfirmed) {
        try {
            List<PhotoOcr.Block> found;
            try {
                found = PhotoOcr.recognize(bitmap);
            } catch (Exception e) {
                failUi(getString(R.string.ph_err_ocr, reason(e)));
                return;
            }
            if (cancelFlag) {
                cancelledUi();
                return;
            }
            if (found.isEmpty()) {
                failUi(getString(R.string.ph_err_no_text));
                return;
            }
            uiProgress(15);
            String src = manualSrc;
            if (auto) {
                StringBuilder joined = new StringBuilder();
                for (PhotoOcr.Block b : found) {
                    joined.append(b.sentence).append('\n');
                }
                String detected = LangDetect.detect(joined.toString());
                final String note;
                if (detected == null) {
                    // The OCR only reads Latin script; English is the most
                    // likely language. Continue instead of stopping.
                    src = "en".equals(tgt) ? manualSrc : "en";
                    note = getString(R.string.ph_detect_fallback, LanguageList.displayName(src));
                } else {
                    src = detected;
                    note = getString(R.string.ph_detected, LanguageList.displayName(src));
                }
                runOnUiThread(() -> {
                    if (!destroyed) {
                        txtDetected.setText(note);
                        txtDetected.setVisibility(View.VISIBLE);
                    }
                });
            }
            final List<String> sentences = new ArrayList<>();
            for (PhotoOcr.Block b : found) {
                sentences.add(b.sentence);
            }
            List<String> results;
            if (src.equals(tgt)) {
                results = new ArrayList<>(sentences);
            } else if (mode == PipelineService.TRANSLATE_MLKIT) {
                final String srcF = src;
                List<String> missing = missingModels(src, tgt);
                if (!missing.isEmpty() && !modelsConfirmed) {
                    runOnUiThread(() -> askDownload(missing, bitmap, auto, manualSrc, tgt, mode));
                    return;
                }
                results = translateMlKit(sentences, srcF, tgt, !missing.isEmpty());
                if (results == null) {
                    return; // failUi / cancelledUi already called
                }
            } else {
                File gguf = mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                        ? AppPrefs.getPipeGgufCustomFile(this)
                        : AppPrefs.getPipeGgufDownloadedFile(this);
                if (gguf == null) {
                    failUi(getString(mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                            ? R.string.err_pipe_gguf_no_custom
                            : R.string.err_pipe_gguf_no_downloaded));
                    return;
                }
                uiStatus(getString(R.string.ph_status_loading_model));
                CueTranslator.StringsResult tr = CueTranslator.translateStrings(this, sentences,
                        mode, src, tgt, gguf.getAbsolutePath(),
                        mode == PipelineService.TRANSLATE_GGUF_CUSTOM
                                ? PipelineService.GGUF_MODEL_CUSTOM : gguf.getName(),
                        AppPrefs.ggufFallbackEnabled(this),
                        (done, total) -> {
                            uiProgress(20 + done * 80 / Math.max(1, total));
                            uiStatus(getString(R.string.ph_status_translating_n, done, total));
                        },
                        () -> cancelFlag);
                if (tr.cancelled || cancelFlag) {
                    cancelledUi();
                    return;
                }
                if (tr.failed) {
                    failUi(getString(R.string.ph_err_translate_gguf));
                    return;
                }
                results = tr.texts;
            }
            final List<PhotoOcr.Block> fb = found;
            final List<String> fr = results;
            final String target = tgt;
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                blocks = fb;
                translations = fr;
                lastTargetForOverlay = target;
                showProgress(100);
                setStatus(getString(R.string.ph_done_blocks, blocks.size()));
                showResult();
            });
        } catch (Throwable t) {
            failUi(getString(R.string.ph_err_translate) + " (" + reason(t) + ")");
        } finally {
            running = false;
            runOnUiThread(() -> {
                if (!destroyed) {
                    updateRunningUi();
                }
            });
        }
    }

    /** Languages whose ML Kit model is not on the phone (checked now). */
    private List<String> missingModels(String src, String tgt) {
        List<String> missing = new ArrayList<>();
        RemoteModelManager mm = RemoteModelManager.getInstance();
        for (String lang : new String[]{src, tgt}) {
            if ("en".equals(lang)) {
                continue; // English is built in
            }
            boolean ok;
            try {
                ok = Tasks.await(mm.isModelDownloaded(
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

    private void askDownload(List<String> missing, Bitmap bitmap, boolean auto,
                             String manualSrc, String tgt, int mode) {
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
        showProgress(-2);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ph_need_model_title)
                .setMessage(getString(R.string.ph_need_model_msg, names.toString()))
                .setPositiveButton(R.string.ph_download_now, (d, w) -> {
                    running = true;
                    cancelFlag = false;
                    updateRunningUi();
                    showProgress(-1);
                    executor.execute(() -> runTranslate(bitmap, auto, manualSrc, tgt, mode, true));
                })
                .setNeutralButton(R.string.ph_open_models, (d, w) ->
                        openModels(ModelsActivity.TAB_GOOGLE, missing.get(0)))
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    /** Whole-paragraph ML Kit translation; null after an error / cancel. */
    private List<String> translateMlKit(List<String> sentences, String src, String tgt,
                                        boolean download) {
        Translator translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(src).setTargetLanguage(tgt).build());
        try {
            if (download) {
                uiStatus(getString(R.string.ph_status_downloading_model));
                uiProgress(-1);
            }
            try {
                Tasks.await(translator.downloadModelIfNeeded(
                        new DownloadConditions.Builder().build()), 10, TimeUnit.MINUTES);
            } catch (Exception e) {
                failUi(getString(R.string.ph_err_model_download, reason(e)));
                return null;
            }
            List<String> out = new ArrayList<>();
            int total = sentences.size();
            for (int i = 0; i < total; i++) {
                if (cancelFlag) {
                    cancelledUi();
                    return null;
                }
                uiStatus(getString(R.string.ph_status_translating_n, i + 1, total));
                String s = sentences.get(i);
                String r = s;
                if (SrtParser.hasLetter(s)) {
                    try {
                        r = Tasks.await(translator.translate(s), 2, TimeUnit.MINUTES);
                    } catch (Exception e) {
                        failUi(getString(R.string.ph_err_translate) + " (" + reason(e) + ")");
                        return null;
                    }
                }
                out.add(r == null || r.trim().isEmpty() ? s : r.trim());
                uiProgress(20 + (i + 1) * 80 / Math.max(1, total));
            }
            return out;
        } finally {
            translator.close();
        }
    }

    private static String reason(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        String m = c.getMessage();
        return c.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    private void uiProgress(int pct) {
        runOnUiThread(() -> {
            if (!destroyed) {
                showProgress(pct);
            }
        });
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
                showProgress(-2);
                setStatus(message);
                txtStatus.setTextColor(getResources().getColor(R.color.error, getTheme()));
            }
        });
    }

    private void cancelledUi() {
        uiStatus(getString(R.string.ex_cancelled));
        uiProgress(-2);
    }

    /** -2 = hidden, -1 = indeterminate (truly unknown), 0..100 = value. */
    private void showProgress(int pct) {
        if (pct == -2) {
            progressBar.setVisibility(View.GONE);
            return;
        }
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(pct < 0);
        if (pct >= 0) {
            progressBar.setProgress(Math.max(progressBar.getProgress(), pct));
        } else {
            progressBar.setProgress(0);
        }
    }

    private void updateRunningUi() {
        btnTranslate.setEnabled(!running);
        btnPickImage.setEnabled(!running);
        btnCamera.setEnabled(!running);
        btnCancel.setVisibility(running ? View.VISIBLE : View.GONE);
        if (!running && progressBar.isIndeterminate()) {
            progressBar.setVisibility(View.GONE);
        }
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

    // ------------------------------------------------------------ results

    private void showResult() {
        blocksContainer.removeAllViews();
        if (blocks.isEmpty() || translations.isEmpty()) {
            resultActions.setVisibility(View.GONE);
            return;
        }
        resultActions.setVisibility(View.VISIBLE);
        boolean overlay = resultMode == AppPrefs.PH_RESULT_OVERLAY;
        btnSaveImage.setVisibility(overlay ? View.VISIBLE : View.GONE);
        btnShareImage.setVisibility(overlay ? View.VISIBLE : View.GONE);
        if (overlay) {
            redrawOverlay();
            Toast.makeText(this, R.string.ph_hold_compare, Toast.LENGTH_SHORT).show();
        } else {
            imgPhoto.setImageBitmap(photoBitmap);
            imgPhoto.post(this::fitImage);
        }
        // The list is always shown under the photo (copy per block).
        for (int i = 0; i < blocks.size() && i < translations.size(); i++) {
            View row = getLayoutInflater().inflate(R.layout.item_photo_block, blocksContainer, false);
            ((TextView) row.findViewById(R.id.txtBlockOriginal)).setText(blocks.get(i).text);
            ((TextView) row.findViewById(R.id.txtBlockTranslated)).setText(translations.get(i));
            final String t = translations.get(i);
            row.setOnClickListener(v -> {
                copyText(t);
                toast(R.string.ph_copied);
            });
            blocksContainer.addView(row);
        }
    }

    private void redrawOverlayIfNeeded() {
        if (resultMode == AppPrefs.PH_RESULT_OVERLAY && !blocks.isEmpty() && !translations.isEmpty()) {
            redrawOverlay();
        }
    }

    private void redrawOverlay() {
        if (photoBitmap == null) {
            return;
        }
        Bitmap drawn;
        try {
            drawn = drawOverlay(photoBitmap, blocks, translations);
        } catch (OutOfMemoryError e) {
            toast(R.string.ph_err_memory);
            return;
        }
        Bitmap old = overlayBitmap;
        overlayBitmap = drawn;
        imgPhoto.setImageBitmap(drawn);
        recycle(old);
        imgPhoto.post(this::fitImage);
    }

    /** Covers each paragraph and draws its translation fitted inside. */
    private Bitmap drawOverlay(Bitmap base, List<PhotoOcr.Block> blks, List<String> texts) {
        Bitmap out = base.copy(Bitmap.Config.ARGB_8888, true);
        Canvas canvas = new Canvas(out);
        Paint patchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean autoBox = KEY_AUTO.equals(boxColor);
        boolean autoText = KEY_AUTO.equals(textColor);
        TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setTypeface(overlayTypeface());
        Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean rtl = "fa".equals(lastTargetForOverlay) || "ar".equals(lastTargetForOverlay)
                || "he".equals(lastTargetForOverlay) || "ur".equals(lastTargetForOverlay);
        for (int i = 0; i < blks.size() && i < texts.size(); i++) {
            Rect box = blks.get(i).box;
            String text = texts.get(i) == null ? "" : texts.get(i).trim();
            if (box.width() <= 0 || box.height() <= 0) {
                continue;
            }
            float lineH = box.height() / (float) Math.max(1, blks.get(i).lineCount);
            float pad = Math.max(4f, lineH * 0.15f);
            RectF patch = new RectF(box.left - pad, box.top - pad, box.right + pad, box.bottom + pad);
            float radius = Math.max(4f, lineH * 0.15f);
            int bg;
            int fg;
            if (autoBox) {
                bg = sampleBackground(base, box);
            } else {
                bg = AppPrefs.HS_BOX_WHITE.equals(boxColor) ? Color.WHITE : Color.BLACK;
            }
            if (autoText) {
                fg = autoBox ? sampleTextColor(base, box, bg) : contrastColor(bg);
            } else {
                fg = textColorValue(textColor);
            }
            // Auto background is painted solid so the original text is fully replaced.
            patchPaint.setColor(bg);
            patchPaint.setAlpha(autoBox ? 255 : Math.round(opacity * 255f / 100f));
            canvas.drawRoundRect(patch, radius, radius, patchPaint);
            textPaint.setColor(fg);
            // A soft halo in the background colour keeps text readable on busy photos.
            textPaint.setShadowLayer(Math.max(1.5f, lineH * 0.06f), 0, 0,
                    (bg & 0x00FFFFFF) | 0xCC000000);
            if (text.isEmpty()) {
                continue;
            }
            float innerPad = pad * 0.6f;
            int availW = Math.max(8, (int) (patch.width() - innerPad * 2));
            float availH = patch.height() - innerPad * 2;
            float size = Math.max(10f, lineH * 0.85f);
            StaticLayout layout = null;
            while (size >= 8f) {
                textPaint.setTextSize(size);
                layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint, availW)
                        .setAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setTextDirection(rtl ? TextDirectionHeuristics.FIRSTSTRONG_RTL
                                : TextDirectionHeuristics.FIRSTSTRONG_LTR)
                        .setIncludePad(false)
                        .build();
                if (layout.getHeight() <= availH) {
                    break;
                }
                size *= 0.9f;
            }
            if (layout == null) {
                continue;
            }
            float y = patch.top + Math.max(0f, (patch.height() - layout.getHeight()) / 2f);
            int save = canvas.save();
            canvas.clipRect(patch);
            canvas.translate(patch.left + innerPad, y);
            layout.draw(canvas);
            canvas.restoreToCount(save);
        }
        return out;
    }

    private Typeface overlayTypeface() {
        if (overlayTypeface == null) {
            try {
                overlayTypeface = Typeface.createFromAsset(getAssets(), "fonts/Vazirmatn-Regular.ttf");
            } catch (Exception e) {
                overlayTypeface = Typeface.DEFAULT;
            }
        }
        return overlayTypeface;
    }

    /** Median colour of a thin ring just outside the block: the photo's real background. */
    private static int sampleBackground(Bitmap bmp, Rect box) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int ring = Math.max(2, Math.min(box.height(), box.width()) / 8);
        List<Integer> rs = new ArrayList<>();
        List<Integer> gs = new ArrayList<>();
        List<Integer> bs = new ArrayList<>();
        int stepX = Math.max(1, box.width() / 24);
        int stepY = Math.max(1, box.height() / 12);
        for (int x = box.left; x <= box.right; x += stepX) {
            addPx(bmp, x, box.top - ring, w, h, rs, gs, bs);
            addPx(bmp, x, box.bottom + ring, w, h, rs, gs, bs);
        }
        for (int y = box.top; y <= box.bottom; y += stepY) {
            addPx(bmp, box.left - ring, y, w, h, rs, gs, bs);
            addPx(bmp, box.right + ring, y, w, h, rs, gs, bs);
        }
        if (rs.isEmpty()) {
            return Color.BLACK;
        }
        return Color.rgb(median(rs), median(gs), median(bs));
    }

    private static void addPx(Bitmap bmp, int x, int y, int w, int h,
                              List<Integer> rs, List<Integer> gs, List<Integer> bs) {
        if (x < 0 || y < 0 || x >= w || y >= h) {
            return;
        }
        int c = bmp.getPixel(x, y);
        rs.add(Color.red(c));
        gs.add(Color.green(c));
        bs.add(Color.blue(c));
    }

    private static int median(List<Integer> v) {
        java.util.Collections.sort(v);
        return v.get(v.size() / 2);
    }

    /** Colour of the original letters: the pixels inside the block farthest from the background. */
    private static int sampleTextColor(Bitmap bmp, Rect box, int bg) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int stepX = Math.max(1, box.width() / 60);
        int stepY = Math.max(1, box.height() / 20);
        List<int[]> px = new ArrayList<>();
        for (int y = Math.max(0, box.top); y < Math.min(h, box.bottom); y += stepY) {
            for (int x = Math.max(0, box.left); x < Math.min(w, box.right); x += stepX) {
                int c = bmp.getPixel(x, y);
                int d = Math.abs(Color.red(c) - Color.red(bg)) + Math.abs(Color.green(c) - Color.green(bg))
                        + Math.abs(Color.blue(c) - Color.blue(bg));
                px.add(new int[]{d, c});
            }
        }
        if (px.size() < 4) {
            return contrastColor(bg);
        }
        java.util.Collections.sort(px, (a, b) -> Integer.compare(b[0], a[0]));
        int n = Math.max(1, px.size() / 10);
        long r = 0, g = 0, b = 0;
        for (int i = 0; i < n; i++) {
            r += Color.red(px.get(i)[1]);
            g += Color.green(px.get(i)[1]);
            b += Color.blue(px.get(i)[1]);
        }
        int c = Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
        // Too close to the background to read: fall back to black or white.
        if (Math.abs(luma(c) - luma(bg)) < 90) {
            return contrastColor(bg);
        }
        return c;
    }

    private static double luma(int c) {
        return 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
    }

    private static int contrastColor(int bg) {
        return luma(bg) > 140 ? Color.BLACK : Color.WHITE;
    }

    private static int textColorValue(String key) {
        if (AppPrefs.HS_TEXT_YELLOW.equals(key)) {
            return Color.YELLOW;
        }
        if (AppPrefs.HS_TEXT_CYAN.equals(key)) {
            return Color.CYAN;
        }
        if (AppPrefs.HS_TEXT_BLACK.equals(key)) {
            return Color.BLACK;
        }
        return Color.WHITE;
    }

    // ------------------------------------------------------------ actions

    private void saveOverlayImage() {
        if (overlayBitmap == null) {
            toast(R.string.ph_err_no_result);
            return;
        }
        final Bitmap bitmap = overlayBitmap.copy(Bitmap.Config.ARGB_8888, false);
        setStatus(getString(R.string.ph_status_saving));
        executor.execute(() -> {
            boolean ok = saveToPictures(bitmap);
            bitmap.recycle();
            uiStatus(getString(ok ? R.string.ph_saved : R.string.ph_err_save));
        });
    }

    private boolean saveToPictures(Bitmap bitmap) {
        String name = "gharpuz_photo_" + System.currentTimeMillis() + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                values.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/GharpuzTranslator");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    return false;
                }
                boolean ok;
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    ok = out != null && bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out);
                }
                if (!ok) {
                    getContentResolver().delete(uri, null, null);
                    return false;
                }
                values.clear();
                values.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(uri, values, null, null);
                return true;
            }
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "GharpuzTranslator");
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            try (OutputStream out = new FileOutputStream(new File(dir, name))) {
                return bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out);
            }
        } catch (Exception e) {
            return false;
        }
    }

    private void shareOverlayImage() {
        if (overlayBitmap == null) {
            toast(R.string.ph_err_no_result);
            return;
        }
        final Bitmap bitmap = overlayBitmap.copy(Bitmap.Config.ARGB_8888, false);
        executor.execute(() -> {
            File file = null;
            try {
                File dir = new File(getCacheDir(), "shared");
                if (dir.exists() || dir.mkdirs()) {
                    File f = new File(dir, "gharpuz_photo.jpg");
                    try (OutputStream out = new FileOutputStream(f)) {
                        if (bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                            file = f;
                        }
                    }
                }
            } catch (Exception ignored) {
                file = null;
            } finally {
                bitmap.recycle();
            }
            final File shared = file;
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                if (shared == null) {
                    toast(R.string.ph_err_save);
                    return;
                }
                Uri uri = FileProvider.getUriForFile(this,
                        "com.example.gharpuztranslator.fileprovider", shared);
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("image/jpeg");
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(intent, getString(R.string.ph_share)));
            });
        });
    }

    private void copyAll() {
        if (translations.isEmpty()) {
            toast(R.string.ph_err_no_result);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String t : translations) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(t);
        }
        copyText(sb.toString());
        toast(R.string.ph_copied);
    }

    private void copyText(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("gharpuz", text));
        }
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }
}
