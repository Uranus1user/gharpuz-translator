package com.example.gharpuztranslator;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.ui.PlayerView;
import com.google.android.exoplayer2.video.VideoSize;
import com.google.android.material.button.MaterialButton;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Subtitle editor (v1.0 rewrite).
 *
 * Opens from Home (video + existing subtitle, or video from scratch)
 * and from the pipeline / all-in-one review. Video preview with a
 * style-accurate subtitle overlay, adaptive timeline, labelled tool
 * row, cue panel with precise start/end nudging, undo/redo, cue list
 * with search & replace, shift timings, subtitle style with imported
 * fonts, and export (SRT, soft-sub mux, hard-sub burn).
 *
 * Root cause of the old "added subtitle does not appear" bug: typed
 * text was only copied into the cue when the text box lost focus, which
 * never happens on a touch screen when a button (play, add …) is
 * pressed, and the playback overlay read a cached copy of the cues
 * that was only refreshed on that commit. Now every keystroke updates
 * the cue directly and the overlay reads the live cue list.
 */
public class TimelineEditorActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_URI = "tl_video_uri";
    public static final String EXTRA_VIDEO_NAME = "tl_video_name";
    public static final String EXTRA_SRT_PATH = "tl_srt_path";
    /** v1.0: what to do when opened from Home. */
    public static final String EXTRA_START_MODE = "ed_start_mode";
    public static final String START_VIDEO_AND_SUB = "video_and_sub";
    public static final String START_VIDEO_NEW = "video_new";
    public static final String START_SUB_ONLY = "sub_only";

    private static final int REQ_PICK_VIDEO = 3001;
    private static final int REQ_PICK_SUB = 3002;
    private static final int REQ_CREATE_SRT = 3003;
    private static final int REQ_PICK_FONT = 3004;

    private static final String KEY_RATIO = "ed_video_ratio";
    private static final float RATIO_DEFAULT = 0.30f;
    private static final long[] STEPS = {40, 100, 500, 1000};

    // Views
    private LinearLayout rootLayout;
    private FrameLayout videoFrame;
    private View dividerBar;
    private PlayerView playerView;
    private ImageView imgFrame;
    private TextView txtFrameBadge;
    private SubtitleOverlayView overlayView;
    private View emptyState;
    private TextView txtVideoName;
    private ImageButton btnUndo;
    private ImageButton btnRedo;
    private ImageButton btnPlayPause;
    private TextView txtTime;
    private TimelineView timelineView;
    private ScrollView editorScroll;
    private TextView txtCueInfo;
    private TextView txtCueStats;
    private MaterialButton btnStep;
    private EditText edtStart;
    private EditText edtEnd;
    private EditText edtCueText;
    private final List<View> cueOnlyViews = new ArrayList<>();

    // State
    private Uri videoUri;
    private String videoName = "";
    private String srtPath;
    private String startMode;
    private ExoPlayer player;
    private long savedPositionMs = 0;
    private boolean wasPlaying = false;
    private long durationMs = 0;
    private boolean durationKnown = false;
    private int boundIndex = -1;
    private boolean bindingPanel = false;
    private boolean typingSession = false;
    private boolean fromTyping = false;
    private int stepIndex = 1;
    private int maxRootH = 0;
    private boolean destroyed = false;
    private boolean dirtySinceSave = false;
    private SubStyle style;
    private Typeface styleTypeface;
    private volatile boolean thumbCancelled = false;
    private Map<Long, Bitmap> thumbMap;
    private String thumbUriKey;
    private String pendingSaveContent;
    private boolean pendingPickSubAfterVideo = false;
    private Runnable fontPickedCallback;

    // Frame-preview fallback when ExoPlayer cannot decode the file.
    private boolean frameMode = false;
    private boolean framePlaying = false;
    private Bitmap frameBitmap;
    private long frameShownMs = -1;
    private long frameRequestedMs = -1;
    private final ExecutorService frameExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    // Export progress dialog
    private AlertDialog exportDialog;
    private ProgressBar exportBar;
    private TextView exportText;
    private long exportSeenVersion = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            long pos;
            if (frameMode) {
                pos = timelineView.getPlayheadMs();
                if (framePlaying) {
                    pos += 40;
                    if (durationMs > 0 && pos >= durationMs) {
                        pos = durationMs;
                        framePlaying = false;
                        updatePlayButton();
                    }
                    timelineView.setPlayheadMs(pos);
                    requestFrame(pos, false);
                }
            } else if (player != null) {
                pos = player.getCurrentPosition();
                timelineView.setPlayheadMs(pos);
                if (!durationKnown) {
                    long d = player.getDuration();
                    if (d != C.TIME_UNSET && d > 0) {
                        onDurationKnown(d);
                    }
                }
            } else {
                pos = timelineView.getPlayheadMs();
            }
            updateTimeLabel(pos);
            updateOverlay(pos);
            pollExport();
            handler.postDelayed(this, 40);
        }
    };

    private final Runnable autosave = this::writeDraft;

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int playbackState) {
            if (playbackState == Player.STATE_READY && !durationKnown && player != null) {
                long d = player.getDuration();
                if (d != C.TIME_UNSET && d > 0) {
                    onDurationKnown(d);
                }
            }
            updatePlayButton();
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            updatePlayButton();
        }

        @Override
        public void onVideoSizeChanged(VideoSize size) {
            if (size.width > 0 && size.height > 0) {
                int w = Math.round(size.width * (size.pixelWidthHeightRatio > 0
                        ? size.pixelWidthHeightRatio : 1f));
                boolean rotated = size.unappliedRotationDegrees == 90
                        || size.unappliedRotationDegrees == 270;
                overlayView.setVideoSize(rotated ? size.height : w, rotated ? w : size.height);
            }
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            enterFrameMode();
        }
    };

    private final TimelineView.Listener timelineListener = new TimelineView.Listener() {
        @Override
        public void onCueSelected(int index) {
            bindPanel(index);
        }

        @Override
        public void onCuesChanged() {
            markDirty();
            updateUndoButtons();
            if (fromTyping) {
                // The text box is the source of this change: only
                // refresh the numbers, never rewrite the text box.
                refreshPanelTimes();
            } else if (timelineView.getSelectedIndex() != boundIndex) {
                bindPanel(timelineView.getSelectedIndex());
            } else {
                refreshPanelAll();
            }
            updateOverlay(currentPos());
        }

        @Override
        public void onSeek(long ms) {
            seekToMs(ms);
        }

        @Override
        public void onCueLongPressed(int index) {
            showCueMenu(index);
        }
    };

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_timeline_editor);
        bindViews();
        style = SubStyle.load(this);
        applyStyleToOverlay();
        timelineView.setListener(timelineListener);
        timelineView.setSnapEnabled(AppPrefs.prefs(this).getBoolean("ed_snap", true));
        buildToolRow();
        wireButtons();
        setupDivider();
        readExtrasAndRestore();
        setCuesAndRefresh(loadInitialCues(), false);
        updateVideoUi();
        updatePlayButton();
        updateTimeLabel(0);
        updateStepButton();
        rootLayout.post(() -> applyVideoRatio(
                AppPrefs.prefs(this).getFloat(KEY_RATIO, RATIO_DEFAULT)));
        // Keyboard open (adjustResize shrinks the root): make the video
        // smaller and hide the tool row so the cue text box stays visible.
        rootLayout.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            if (h <= 0 || h == ob - ot) {
                return;
            }
            if (r - l != or - ol) {
                maxRootH = h; // rotation / window resize: new reference height
            }
            maxRootH = Math.max(maxRootH, h);
            final boolean keyboard = h < maxRootH * 0.75f;
            rootLayout.post(() -> {
                findViewById(R.id.toolRow).setVisibility(keyboard ? View.GONE : View.VISIBLE);
                applyVideoRatio(keyboard ? 0.2f
                        : AppPrefs.prefs(this).getFloat(KEY_RATIO, RATIO_DEFAULT));
            });
        });
        if (videoUri != null) {
            probeDurationProvisional(videoUri);
        }
        if (savedInstanceState == null && startMode != null) {
            if (START_SUB_ONLY.equals(startMode)) {
                pickSubtitle();
            } else {
                pendingPickSubAfterVideo = START_VIDEO_AND_SUB.equals(startMode);
                pickVideo();
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        buildPlayer();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(poller);
        handler.post(poller);
        updatePlayButton();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(poller);
        endTypingSession();
        writeDraft();
        if (frameMode) {
            framePlaying = false;
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        releasePlayer();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        thumbCancelled = true;
        handler.removeCallbacksAndMessages(null);
        frameExecutor.shutdownNow();
        ioExecutor.shutdown();
        if (frameBitmap != null && !frameBitmap.isRecycled()) {
            frameBitmap.recycle();
        }
        frameBitmap = null;
        if (thumbMap != null) {
            timelineView.setThumbnails(null, 0);
            recycleMap(thumbMap);
            thumbMap = null;
        }
        if (exportDialog != null) {
            exportDialog.dismiss();
        }
        releasePlayer();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = data == null ? null : data.getData();
        if (resultCode != RESULT_OK || uri == null) {
            if (requestCode == REQ_PICK_VIDEO) {
                pendingPickSubAfterVideo = false;
            }
            return;
        }
        if (requestCode == REQ_PICK_VIDEO) {
            onVideoPicked(uri);
        } else if (requestCode == REQ_PICK_SUB) {
            onSubtitlePicked(uri);
        } else if (requestCode == REQ_CREATE_SRT) {
            writeCreatedDocument(uri);
        } else if (requestCode == REQ_PICK_FONT) {
            onFontPicked(uri);
        }
    }

    // ------------------------------------------------------------ setup

    private void bindViews() {
        rootLayout = findViewById(R.id.rootLayout);
        videoFrame = findViewById(R.id.videoFrame);
        dividerBar = findViewById(R.id.dividerBar);
        playerView = findViewById(R.id.playerView);
        playerView.setUseController(false);
        imgFrame = findViewById(R.id.imgFrame);
        txtFrameBadge = findViewById(R.id.txtFrameBadge);
        overlayView = findViewById(R.id.overlayView);
        emptyState = findViewById(R.id.emptyState);
        txtVideoName = findViewById(R.id.txtVideoName);
        btnUndo = findViewById(R.id.btnUndo);
        btnRedo = findViewById(R.id.btnRedo);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        txtTime = findViewById(R.id.txtTime);
        timelineView = findViewById(R.id.timelineView);
        editorScroll = findViewById(R.id.editorScroll);
        txtCueInfo = findViewById(R.id.txtCueInfo);
        txtCueStats = findViewById(R.id.txtCueStats);
        btnStep = findViewById(R.id.btnStep);
        edtStart = findViewById(R.id.edtStart);
        edtEnd = findViewById(R.id.edtEnd);
        edtCueText = findViewById(R.id.edtCueText);
        cueOnlyViews.add(edtStart);
        cueOnlyViews.add(edtEnd);
        cueOnlyViews.add(edtCueText);
        cueOnlyViews.add(findViewById(R.id.btnStartMinus));
        cueOnlyViews.add(findViewById(R.id.btnStartPlus));
        cueOnlyViews.add(findViewById(R.id.btnEndMinus));
        cueOnlyViews.add(findViewById(R.id.btnEndPlus));
    }

    /** One labelled tool button: icon on top, short label below. */
    private View addTool(LinearLayout row, int icon, int label, View.OnClickListener l,
                         boolean needsCue) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(dp(4), dp(4), dp(4), dp(2));
        item.setMinimumWidth(dp(60));
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        item.setBackgroundResource(tv.resourceId);
        item.setClickable(true);
        item.setFocusable(true);
        item.setContentDescription(getString(label));
        if (Build.VERSION.SDK_INT >= 26) {
            item.setTooltipText(getString(label));
        }
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(ContextCompat.getColor(this, R.color.text_primary));
        item.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView tvl = new TextView(this);
        tvl.setText(label);
        tvl.setTextSize(10.5f);
        tvl.setMaxLines(1);
        tvl.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        item.addView(tvl, lp);
        item.setOnClickListener(l);
        row.addView(item);
        if (needsCue) {
            cueOnlyViews.add(item);
        }
        return item;
    }

    private void buildToolRow() {
        LinearLayout row = findViewById(R.id.toolRow);
        addTool(row, R.drawable.ic_add, R.string.ed_tool_add, v -> onAddCue(), false);
        addTool(row, R.drawable.ic_set_start, R.string.ed_tool_set_start,
                v -> withCue(() -> {
                    if (!timelineView.setSelectedStartAtPlayhead()) {
                        toast(R.string.tl_err_overlap);
                    }
                }), true);
        addTool(row, R.drawable.ic_set_end, R.string.ed_tool_set_end,
                v -> withCue(() -> {
                    if (!timelineView.setSelectedEndAtPlayhead()) {
                        toast(R.string.tl_err_overlap);
                    }
                }), true);
        addTool(row, R.drawable.ic_split, R.string.ed_tool_split, v -> withCue(() -> {
            if (!timelineView.splitSelectedAtPlayhead()) {
                toast(R.string.tl_err_split);
            }
        }), true);
        addTool(row, R.drawable.ic_merge, R.string.ed_tool_merge, v -> withCue(() -> {
            if (!timelineView.mergeSelectedWithNext()) {
                toast(R.string.tl_err_no_next);
            }
        }), true);
        addTool(row, R.drawable.ic_duplicate, R.string.ed_tool_duplicate, v -> withCue(() -> {
            if (!timelineView.duplicateSelected()) {
                toast(R.string.tl_err_no_space);
            }
        }), true);
        addTool(row, R.drawable.ic_delete, R.string.ed_tool_delete,
                v -> withCue(() -> timelineView.deleteSelected()), true);
        addTool(row, R.drawable.ic_list, R.string.ed_tool_list, v -> showCueList(false), false);
        addTool(row, R.drawable.ic_shift, R.string.ed_tool_shift, v -> showShiftDialog(), false);
        addTool(row, R.drawable.ic_style, R.string.ed_tool_style, v -> showStyleDialog(null), false);
        addTool(row, R.drawable.ic_export, R.string.ed_tool_export, v -> showExportDialog(), false);
    }

    private void wireButtons() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnUndo.setOnClickListener(v -> {
            endTypingSession();
            timelineView.undo();
        });
        btnRedo.setOnClickListener(v -> {
            endTypingSession();
            timelineView.redo();
        });
        findViewById(R.id.btnSave).setOnClickListener(v -> onSaveClicked());
        findViewById(R.id.btnMore).setOnClickListener(this::showOverflow);
        findViewById(R.id.btnEmptyOpenVideo).setOnClickListener(v -> pickVideo());
        btnPlayPause.setOnClickListener(v -> onPlayPauseClicked());
        findViewById(R.id.btnBack5).setOnClickListener(v -> seekToMs(currentPos() - 5000));
        findViewById(R.id.btnFwd5).setOnClickListener(v -> seekToMs(currentPos() + 5000));
        findViewById(R.id.btnPrevCue).setOnClickListener(v -> jumpCue(-1));
        findViewById(R.id.btnNextCue).setOnClickListener(v -> jumpCue(1));
        findViewById(R.id.btnZoomIn).setOnClickListener(v -> timelineView.zoomIn());
        findViewById(R.id.btnZoomOut).setOnClickListener(v -> timelineView.zoomOut());
        findViewById(R.id.btnZoomOut).setOnLongClickListener(v -> {
            timelineView.zoomFit();
            return true;
        });
        findViewById(R.id.btnStartMinus).setOnClickListener(v ->
                timelineView.nudgeSelectedStart(-STEPS[stepIndex]));
        findViewById(R.id.btnStartPlus).setOnClickListener(v ->
                timelineView.nudgeSelectedStart(STEPS[stepIndex]));
        findViewById(R.id.btnEndMinus).setOnClickListener(v ->
                timelineView.nudgeSelectedEnd(-STEPS[stepIndex]));
        findViewById(R.id.btnEndPlus).setOnClickListener(v ->
                timelineView.nudgeSelectedEnd(STEPS[stepIndex]));
        btnStep.setOnClickListener(v -> {
            stepIndex = (stepIndex + 1) % STEPS.length;
            updateStepButton();
        });

        edtCueText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (bindingPanel || boundIndex < 0) {
                    return;
                }
                if (!typingSession) {
                    // One undo step per typing session, not per letter.
                    timelineView.pushUndo();
                    typingSession = true;
                }
                fromTyping = true;
                try {
                    timelineView.setCueText(boundIndex, s.toString(), false);
                } finally {
                    fromTyping = false;
                }
                updateCueStats();
            }
        });
        edtCueText.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                endTypingSession();
            }
        });
        TextView.OnEditorActionListener applyOnDone = (v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                applyTimeFields();
                v.clearFocus();
                hideKeyboard(v);
                return true;
            }
            return false;
        };
        edtStart.setOnEditorActionListener(applyOnDone);
        edtEnd.setOnEditorActionListener(applyOnDone);
        View.OnFocusChangeListener applyOnBlur = (v, hasFocus) -> {
            if (!hasFocus) {
                applyTimeFields();
            }
        };
        edtStart.setOnFocusChangeListener(applyOnBlur);
        edtEnd.setOnFocusChangeListener(applyOnBlur);
    }

    private void withCue(Runnable action) {
        if (timelineView.getSelectedIndex() < 0) {
            toast(R.string.tl_err_no_cue_selected);
            return;
        }
        endTypingSession();
        action.run();
    }

    private void endTypingSession() {
        typingSession = false;
    }

    private void updateStepButton() {
        btnStep.setText(getString(R.string.ed_step_format,
                String.format(Locale.US, "%.2f", STEPS[stepIndex] / 1000f)
                        .replaceAll("0+$", "").replaceAll("\\.$", "")));
    }

    // ------------------------------------------------------------ divider

    private void setupDivider() {
        final GestureDetector doubleTap = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        AppPrefs.prefs(TimelineEditorActivity.this).edit()
                                .putFloat(KEY_RATIO, RATIO_DEFAULT).apply();
                        applyVideoRatio(RATIO_DEFAULT);
                        return true;
                    }
                });
        dividerBar.setOnTouchListener((v, event) -> {
            doubleTap.onTouchEvent(event);
            int rootH = rootLayout.getHeight();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    if (rootH > 0) {
                        int[] loc = new int[2];
                        videoFrame.getLocationOnScreen(loc);
                        float h = event.getRawY() - loc[1];
                        applyVideoRatio(h / rootH);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (rootH > 0) {
                        AppPrefs.prefs(this).edit().putFloat(KEY_RATIO,
                                clampRatio(videoFrame.getHeight() / (float) rootH)).apply();
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    private static float clampRatio(float r) {
        return Math.max(0.16f, Math.min(0.6f, r));
    }

    private void applyVideoRatio(float ratio) {
        int rootH = rootLayout.getHeight();
        if (rootH <= 0) {
            return;
        }
        int h = Math.round(rootH * clampRatio(ratio));
        ViewGroup.LayoutParams lp = videoFrame.getLayoutParams();
        if (lp.height != h) {
            lp.height = h;
            videoFrame.setLayoutParams(lp);
        }
    }

    // ------------------------------------------------------------ extras / restore

    private void readExtrasAndRestore() {
        Intent intent = getIntent();
        if (intent != null) {
            startMode = intent.getStringExtra(EXTRA_START_MODE);
            String uriStr = intent.getStringExtra(EXTRA_VIDEO_URI);
            if (uriStr != null && !uriStr.isEmpty()) {
                videoUri = Uri.parse(uriStr);
                String name = intent.getStringExtra(EXTRA_VIDEO_NAME);
                videoName = name == null ? "" : name;
            }
            String path = intent.getStringExtra(EXTRA_SRT_PATH);
            if (path != null && !path.isEmpty()) {
                srtPath = path;
            }
        }
        SharedPreferences prefs = AppPrefs.prefs(this);
        if (videoUri == null && startMode == null) {
            String saved = prefs.getString(AppPrefs.KEY_TL_VIDEO_URI, null);
            if (saved != null && !saved.isEmpty() && canRead(Uri.parse(saved))) {
                videoUri = Uri.parse(saved);
                String name = prefs.getString(AppPrefs.KEY_TL_VIDEO_NAME, "");
                videoName = name == null ? "" : name;
            }
        } else if (videoUri != null) {
            rememberVideo();
        }
        if (videoUri != null && videoName.isEmpty()) {
            videoName = VideoOutput.displayName(this, videoUri);
        }
    }

    private boolean canRead(Uri uri) {
        try (android.os.ParcelFileDescriptor pfd =
                     getContentResolver().openFileDescriptor(uri, "r")) {
            return pfd != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void rememberVideo() {
        AppPrefs.prefs(this).edit()
                .putString(AppPrefs.KEY_TL_VIDEO_URI, videoUri.toString())
                .putString(AppPrefs.KEY_TL_VIDEO_NAME, videoName)
                .apply();
    }

    private void updateVideoUi() {
        boolean hasVideo = videoUri != null;
        emptyState.setVisibility(hasVideo ? View.GONE : View.VISIBLE);
        playerView.setVisibility(hasVideo && !frameMode ? View.VISIBLE : View.INVISIBLE);
        imgFrame.setVisibility(hasVideo && frameMode ? View.VISIBLE : View.GONE);
        txtFrameBadge.setVisibility(hasVideo && frameMode ? View.VISIBLE : View.GONE);
        txtVideoName.setText(hasVideo ? videoName : getString(R.string.ed_no_video_short));
    }

    // ------------------------------------------------------------ player

    private void buildPlayer() {
        if (videoUri == null || player != null || frameMode) {
            return;
        }
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);
        player.addListener(playerListener);
        player.setMediaItem(MediaItem.fromUri(videoUri));
        player.prepare();
        if (savedPositionMs > 0) {
            player.seekTo(savedPositionMs);
        }
        if (wasPlaying) {
            player.play();
        }
        updatePlayButton();
    }

    private void releasePlayer() {
        if (player == null) {
            return;
        }
        savedPositionMs = player.getCurrentPosition();
        wasPlaying = player.isPlaying();
        player.removeListener(playerListener);
        playerView.setPlayer(null);
        player.release();
        player = null;
        updatePlayButton();
    }

    private void enterFrameMode() {
        if (frameMode) {
            return;
        }
        frameMode = true;
        framePlaying = false;
        savedPositionMs = timelineView.getPlayheadMs();
        releasePlayer();
        if (!durationKnown) {
            probeDurationProvisional(videoUri);
        }
        updateVideoUi();
        updatePlayButton();
        requestFrame(timelineView.getPlayheadMs(), true);
        toast(R.string.tl_frame_preview_note);
    }

    private void probeDurationProvisional(final Uri uri) {
        if (uri == null) {
            return;
        }
        new Thread(() -> {
            HardsubOcr.VideoInfo info;
            try {
                info = HardsubOcr.probe(this, uri);
            } catch (Exception e) {
                info = null;
            }
            if (info == null) {
                return;
            }
            final HardsubOcr.VideoInfo fi = info;
            runOnUiThread(() -> {
                if (destroyed || !uri.equals(videoUri)) {
                    return;
                }
                if (fi.displayW > 0 && fi.displayH > 0) {
                    overlayView.setVideoSize(fi.displayW, fi.displayH);
                }
                if (!durationKnown && fi.durationSec > 0) {
                    onDurationKnown(Math.round(fi.durationSec * 1000.0));
                }
            });
        }, "ed-probe").start();
    }

    private void requestFrame(final long ms, boolean force) {
        if (!frameMode || videoUri == null) {
            return;
        }
        if (!force && Math.abs(ms - frameShownMs) < 250) {
            return;
        }
        if (ms == frameRequestedMs) {
            return;
        }
        frameRequestedMs = ms;
        final Uri uri = videoUri;
        final int maxW = Math.max(320, videoFrame.getWidth());
        try {
            frameExecutor.execute(() -> {
                Bitmap frame = HardsubOcr.grabFrame(this, uri, ms, maxW);
                runOnUiThread(() -> {
                    if (destroyed || !frameMode || !uri.equals(videoUri)) {
                        if (frame != null && !frame.isRecycled()) {
                            frame.recycle();
                        }
                        return;
                    }
                    if (frame != null) {
                        imgFrame.setImageBitmap(frame);
                        if (frameBitmap != null && !frameBitmap.isRecycled()) {
                            frameBitmap.recycle();
                        }
                        frameBitmap = frame;
                        frameShownMs = ms;
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Activity is closing.
        }
    }

    private void onDurationKnown(long duration) {
        durationKnown = true;
        durationMs = duration;
        timelineView.setDurationMs(duration);
        startThumbnails();
    }

    private void onPlayPauseClicked() {
        endTypingSession();
        if (videoUri == null) {
            pickVideo();
            return;
        }
        if (frameMode) {
            if (!framePlaying && durationMs > 0 && timelineView.getPlayheadMs() >= durationMs) {
                timelineView.setPlayheadMs(0);
            }
            framePlaying = !framePlaying;
            requestFrame(timelineView.getPlayheadMs(), true);
            updatePlayButton();
            return;
        }
        if (player == null) {
            buildPlayer();
            if (player == null) {
                return;
            }
        }
        if (player.isPlaying()) {
            player.pause();
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) {
                player.seekTo(0);
            }
            player.play();
        }
        updatePlayButton();
    }

    private void updatePlayButton() {
        if (btnPlayPause == null) {
            return;
        }
        boolean playing = frameMode ? framePlaying : player != null && player.isPlaying();
        btnPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        String d = getString(playing ? R.string.tl_pause : R.string.tl_play);
        btnPlayPause.setContentDescription(d);
        if (Build.VERSION.SDK_INT >= 26) {
            btnPlayPause.setTooltipText(d);
        }
    }

    private long currentPos() {
        return player != null && !frameMode ? player.getCurrentPosition()
                : timelineView.getPlayheadMs();
    }

    private void seekToMs(long ms) {
        long value = Math.max(0, ms);
        if (durationMs > 0) {
            value = Math.min(value, durationMs);
        }
        if (player != null && !frameMode) {
            player.seekTo(value);
        }
        timelineView.setPlayheadMs(value);
        updateTimeLabel(value);
        updateOverlay(value);
        if (frameMode) {
            requestFrame(value, true);
        }
    }

    /** Jumps to the previous / next cue start and selects it. */
    private void jumpCue(int dir) {
        int n = timelineView.getCueCount();
        if (n == 0) {
            return;
        }
        long pos = currentPos();
        int target = -1;
        if (dir > 0) {
            for (int i = 0; i < n; i++) {
                if (timelineView.cueAt(i).startMs > pos + 10) {
                    target = i;
                    break;
                }
            }
        } else {
            for (int i = n - 1; i >= 0; i--) {
                if (timelineView.cueAt(i).startMs < pos - 300) {
                    target = i;
                    break;
                }
            }
        }
        if (target >= 0) {
            endTypingSession();
            timelineView.select(target);
            seekToMs(timelineView.cueAt(target).startMs);
        }
    }

    private void updateTimeLabel(long pos) {
        txtTime.setText(SubtitleIO.formatEditTime(pos) + "\n/ "
                + SubtitleIO.formatEditTime(durationMs));
    }

    /** Overlay reads the LIVE cue list, so typed text shows at once. */
    private void updateOverlay(long pos) {
        overlayView.setText(timelineView.textAtTime(pos));
    }

    // ------------------------------------------------------------ cue panel

    private void bindPanel(int index) {
        bindingPanel = true;
        endTypingSession();
        TimelineView.TlCue cue = timelineView.cueAt(index);
        boundIndex = cue == null ? -1 : index;
        if (cue != null) {
            if (!cue.text.equals(edtCueText.getText().toString())) {
                edtCueText.setText(cue.text);
                edtCueText.setSelection(edtCueText.getText().length());
            }
        } else {
            edtCueText.setText("");
        }
        bindingPanel = false;
        refreshPanelAll();
    }

    private void refreshPanelAll() {
        TimelineView.TlCue cue = timelineView.cueAt(boundIndex);
        boolean has = cue != null;
        for (View v : cueOnlyViews) {
            v.setEnabled(has);
            v.setAlpha(has ? 1f : 0.4f);
        }
        if (has && !cue.text.equals(edtCueText.getText().toString())) {
            // e.g. after undo / redo / replace-all on the bound cue
            bindingPanel = true;
            edtCueText.setText(cue.text);
            edtCueText.setSelection(edtCueText.getText().length());
            bindingPanel = false;
        }
        refreshPanelTimes();
    }

    private void refreshPanelTimes() {
        TimelineView.TlCue cue = timelineView.cueAt(boundIndex);
        if (cue == null) {
            txtCueInfo.setText(timelineView.getCueCount() == 0
                    ? getString(R.string.ed_no_cues_yet) : getString(R.string.tl_cue_none));
            if (!edtStart.hasFocus()) {
                edtStart.setText("");
            }
            if (!edtEnd.hasFocus()) {
                edtEnd.setText("");
            }
            txtCueStats.setText("");
            return;
        }
        txtCueInfo.setText(getString(R.string.tl_cue_info_format, boundIndex + 1,
                timelineView.getCueCount()));
        if (!edtStart.hasFocus()) {
            edtStart.setText(SubtitleIO.formatEditTime(cue.startMs));
        }
        if (!edtEnd.hasFocus()) {
            edtEnd.setText(SubtitleIO.formatEditTime(cue.endMs));
        }
        updateCueStats();
    }

    /** Duration and reading speed (characters per second). */
    private void updateCueStats() {
        TimelineView.TlCue cue = timelineView.cueAt(boundIndex);
        if (cue == null) {
            txtCueStats.setText("");
            return;
        }
        double sec = (cue.endMs - cue.startMs) / 1000.0;
        int chars = cue.text.replace("\n", "").length();
        double cps = sec > 0 ? chars / sec : 0;
        txtCueStats.setText(getString(R.string.ed_cue_stats,
                String.format(Locale.US, "%.1f", sec), String.format(Locale.US, "%.0f", cps)));
        txtCueStats.setTextColor(ContextCompat.getColor(this,
                cps > 21 ? R.color.error : R.color.text_hint));
    }

    private void applyTimeFields() {
        TimelineView.TlCue cue = timelineView.cueAt(boundIndex);
        if (cue == null) {
            return;
        }
        long start = parseUserTime(edtStart.getText().toString());
        long end = parseUserTime(edtEnd.getText().toString());
        if (start < 0 || end < 0) {
            toast(R.string.tl_err_bad_time);
            refreshPanelTimes();
            return;
        }
        if (start == cue.startMs && end == cue.endMs) {
            return;
        }
        if (!timelineView.setCueTimes(boundIndex, start, end)) {
            toast(R.string.tl_err_overlap);
            refreshPanelTimes();
        }
    }

    /** Accepts 1:02.5, 00:01:02,500, 62.5 … */
    static long parseUserTime(String s) {
        if (s == null) {
            return -1;
        }
        String t = s.trim().replace('٫', '.').replace('،', ',');
        t = toLatinDigits(t);
        if (t.isEmpty()) {
            return -1;
        }
        if (!t.contains(":")) {
            try {
                return Math.round(Double.parseDouble(t.replace(',', '.')) * 1000);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return SubtitleIO.parseTime(t);
    }

    static String toLatinDigits(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c >= '۰' && c <= '۹') {
                sb.append((char) ('0' + (c - '۰')));
            } else if (c >= '٠' && c <= '٩') {
                sb.append((char) ('0' + (c - '٠')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void updateUndoButtons() {
        btnUndo.setEnabled(timelineView.canUndo());
        btnUndo.setAlpha(timelineView.canUndo() ? 1f : 0.35f);
        btnRedo.setEnabled(timelineView.canRedo());
        btnRedo.setAlpha(timelineView.canRedo() ? 1f : 0.35f);
    }

    private void onAddCue() {
        endTypingSession();
        if (timelineView.addCueAtPlayhead()) {
            // Ready to type: focus the text box of the new cue.
            edtCueText.requestFocus();
            editorScroll.post(() -> editorScroll.smoothScrollTo(0, 0));
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(edtCueText, 0);
            }
        } else {
            toast(R.string.tl_err_no_space);
        }
    }

    private void showCueMenu(int index) {
        View anchor = findViewById(R.id.timelineView);
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.CENTER);
        Menu m = menu.getMenu();
        m.add(0, 1, 0, R.string.ed_tool_split);
        m.add(0, 2, 1, R.string.ed_tool_merge);
        m.add(0, 3, 2, R.string.ed_tool_duplicate);
        m.add(0, 4, 3, R.string.ed_tool_set_start);
        m.add(0, 5, 4, R.string.ed_tool_set_end);
        m.add(0, 6, 5, R.string.ed_tool_delete);
        menu.setOnMenuItemClickListener(item -> {
            timelineView.select(index);
            switch (item.getItemId()) {
                case 1:
                    if (!timelineView.splitSelectedAtPlayhead()) {
                        toast(R.string.tl_err_split);
                    }
                    return true;
                case 2:
                    if (!timelineView.mergeSelectedWithNext()) {
                        toast(R.string.tl_err_no_next);
                    }
                    return true;
                case 3:
                    if (!timelineView.duplicateSelected()) {
                        toast(R.string.tl_err_no_space);
                    }
                    return true;
                case 4:
                    timelineView.setSelectedStartAtPlayhead();
                    return true;
                case 5:
                    timelineView.setSelectedEndAtPlayhead();
                    return true;
                case 6:
                    timelineView.deleteSelected();
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    // ------------------------------------------------------------ overflow

    private void showOverflow(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        Menu m = menu.getMenu();
        m.add(0, 1, 0, R.string.ed_menu_open_video);
        m.add(0, 2, 1, R.string.ed_menu_import_sub);
        m.add(0, 3, 2, R.string.tl_save_srt);
        m.add(0, 4, 3, R.string.ed_menu_save_as);
        m.add(0, 5, 4, R.string.ed_tool_export);
        m.add(0, 6, 5, R.string.ed_menu_search);
        m.add(0, 7, 6, R.string.ed_tool_shift);
        m.add(0, 8, 7, R.string.ed_tool_style);
        m.add(0, 9, 8, R.string.ed_menu_snap).setCheckable(true)
                .setChecked(timelineView.isSnapEnabled());
        m.add(0, 10, 9, R.string.ed_menu_attach_screen);
        m.add(0, 11, 10, R.string.ed_menu_clear);
        m.add(0, 12, 11, R.string.ed_menu_help);
        menu.setOnMenuItemClickListener(item -> {
            endTypingSession();
            switch (item.getItemId()) {
                case 1:
                    pickVideo();
                    return true;
                case 2:
                    pickSubtitle();
                    return true;
                case 3:
                    onSaveClicked();
                    return true;
                case 4:
                    onSaveAsClicked();
                    return true;
                case 5:
                    showExportDialog();
                    return true;
                case 6:
                    showCueList(true);
                    return true;
                case 7:
                    showShiftDialog();
                    return true;
                case 8:
                    showStyleDialog(null);
                    return true;
                case 9: {
                    boolean on = !timelineView.isSnapEnabled();
                    timelineView.setSnapEnabled(on);
                    AppPrefs.prefs(this).edit().putBoolean("ed_snap", on).apply();
                    return true;
                }
                case 10:
                    onAttachClicked();
                    return true;
                case 11:
                    confirmClearAll();
                    return true;
                case 12:
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.ed_menu_help)
                            .setMessage(R.string.ed_help_text)
                            .setPositiveButton(R.string.ok, null)
                            .show();
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    private void confirmClearAll() {
        if (timelineView.getCueCount() == 0) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_menu_clear)
                .setMessage(R.string.ed_clear_confirm)
                .setPositiveButton(R.string.tl_delete, (d, w) -> timelineView.clearAll())
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    // ------------------------------------------------------------ cues in / out

    private List<TimelineView.TlCue> loadInitialCues() {
        if (srtPath != null && new File(srtPath).exists()) {
            return SubtitleIO.parse(SubtitleIO.decode(readFileBytes(new File(srtPath))));
        }
        if (videoUri != null && startMode == null) {
            File draft = draftFile(videoUri);
            if (draft.exists()) {
                return SubtitleIO.parse(SrtWriter.readFile(draft));
            }
        }
        return new ArrayList<>();
    }

    private static byte[] readFileBytes(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readAll(in);
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private void setCuesAndRefresh(List<TimelineView.TlCue> cues, boolean keepPlayhead) {
        timelineView.setCues(cues);
        if (durationMs == 0 && !cues.isEmpty()) {
            long maxEnd = 0;
            for (TimelineView.TlCue cue : cues) {
                maxEnd = Math.max(maxEnd, cue.endMs);
            }
            timelineView.setDurationMs(Math.max(timelineView.getDurationMs(), maxEnd + 2000));
        }
        if (!keepPlayhead) {
            timelineView.setPlayheadMs(0);
        }
        dirtySinceSave = false;
        bindPanel(-1);
        updateUndoButtons();
        updateOverlay(currentPos());
    }

    private void markDirty() {
        dirtySinceSave = true;
        handler.removeCallbacks(autosave);
        handler.postDelayed(autosave, 4000);
    }

    private String buildSrtContent() {
        return SubtitleIO.toSrt(timelineView.getCues());
    }

    private String srtSaveName() {
        if (srtPath != null && !srtPath.isEmpty()) {
            return new File(srtPath).getName();
        }
        return VideoOutput.baseName(videoName.isEmpty() ? "subtitle" : videoName) + "_edited.srt";
    }

    private File draftFile(Uri uri) {
        File dir = new File(getFilesDir(), "editor_drafts");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        String key = Integer.toHexString(uri.toString().hashCode());
        return new File(dir, key + ".srt");
    }

    /** Autosave: a private draft per video + back into the source file. */
    private void writeDraft() {
        handler.removeCallbacks(autosave);
        if (!dirtySinceSave) {
            return;
        }
        final String content = buildSrtContent();
        final Uri uri = videoUri;
        final String path = srtPath;
        try {
            ioExecutor.execute(() -> {
                try {
                    if (uri != null) {
                        SrtWriter.writeFile(draftFile(uri), content);
                    }
                    if (path != null) {
                        SrtWriter.writeFile(new File(path), content);
                    }
                } catch (IOException ignored) {
                    // Best effort; Save reports errors explicitly.
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // closing
        }
    }

    private boolean warnEmptyCues() {
        List<TimelineView.TlCue> cues = timelineView.getCues();
        if (cues.isEmpty()) {
            toast(R.string.editor_empty);
            return true;
        }
        if (SubtitleIO.countNonEmpty(cues) == 0) {
            toast(R.string.ed_err_all_empty);
            return true;
        }
        return false;
    }

    private void onSaveClicked() {
        endTypingSession();
        if (warnEmptyCues()) {
            return;
        }
        final String content = buildSrtContent();
        final String name = srtSaveName();
        final String path = srtPath;
        final int empty = timelineView.getCueCount()
                - SubtitleIO.countNonEmpty(timelineView.getCues());
        ioExecutor.execute(() -> {
            boolean ok = false;
            if (path != null) {
                try {
                    SrtWriter.writeFile(new File(path), content);
                    ok = true;
                } catch (IOException ignored) {
                    // Downloads copy below may still work.
                }
            }
            try {
                VideoOutput.saveSrt(this, name, content);
                ok = true;
            } catch (IOException ignored) {
                // reported below
            }
            final boolean saved = ok;
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                if (!saved) {
                    toast(R.string.tl_err_save_failed);
                    return;
                }
                dirtySinceSave = true; // keep draft in sync too
                writeDraft();
                String msg = getString(R.string.ed_saved_to, "Download/GharpuzTranslator/" + name);
                if (empty > 0) {
                    msg = msg + "\n" + getString(R.string.ed_skipped_empty, empty);
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void onSaveAsClicked() {
        if (warnEmptyCues()) {
            return;
        }
        pendingSaveContent = buildSrtContent();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/x-subrip");
        intent.putExtra(Intent.EXTRA_TITLE, srtSaveName());
        try {
            startActivityForResult(intent, REQ_CREATE_SRT);
        } catch (Exception e) {
            toast(R.string.tl_err_save_failed);
        }
    }

    private void writeCreatedDocument(Uri uri) {
        final String content = pendingSaveContent;
        pendingSaveContent = null;
        if (content == null) {
            return;
        }
        ioExecutor.execute(() -> {
            boolean ok = false;
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out != null) {
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                    ok = true;
                }
            } catch (Exception ignored) {
                ok = false;
            }
            final boolean saved = ok;
            runOnUiThread(() -> toast(saved ? R.string.tl_saved : R.string.tl_err_save_failed));
        });
    }

    private void onAttachClicked() {
        if (videoUri == null) {
            toast(R.string.tl_no_video);
            return;
        }
        if (warnEmptyCues()) {
            return;
        }
        File file = new File(new File(getCacheDir(), "timeline"), "attach.srt");
        try {
            SrtWriter.writeFile(file, buildSrtContent());
        } catch (IOException e) {
            toast(R.string.tl_err_save_failed);
            return;
        }
        Intent intent = new Intent(this, AttachActivity.class);
        intent.putExtra(AttachActivity.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(AttachActivity.EXTRA_VIDEO_NAME, videoName);
        intent.putExtra(AttachActivity.EXTRA_SRT_PATH, file.getAbsolutePath());
        intent.putExtra(AttachActivity.EXTRA_SRT_NAME, srtSaveName());
        startActivity(intent);
    }

    // ------------------------------------------------------------ pickers

    private void pickVideo() {
        try {
            startActivityForResult(VideoPickers.videoPickerIntent(), REQ_PICK_VIDEO);
        } catch (Exception e) {
            toast(R.string.err_read_file);
        }
    }

    private void pickSubtitle() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK_SUB);
        } catch (Exception e) {
            toast(R.string.err_read_file);
        }
    }

    private void onVideoPicked(Uri uri) {
        toast(R.string.ed_checking_video);
        VideoPickers.probeAsync(this, uri, this::runOnUiThread, probe -> {
            if (destroyed) {
                return;
            }
            if (probe == null || !probe.hasVideo) {
                pendingPickSubAfterVideo = false;
                toast(R.string.err_not_video);
                return;
            }
            applyVideoPicked(uri, probe);
        });
    }

    private void applyVideoPicked(Uri uri, HardsubOcr.VideoInfo probe) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // A temporary grant is enough while the app runs.
        }
        endTypingSession();
        writeDraft();
        releasePlayer();
        frameMode = false;
        framePlaying = false;
        frameShownMs = -1;
        frameRequestedMs = -1;
        imgFrame.setImageBitmap(null);
        if (frameBitmap != null && !frameBitmap.isRecycled()) {
            frameBitmap.recycle();
        }
        frameBitmap = null;
        thumbCancelled = true;
        if (thumbMap != null) {
            timelineView.setThumbnails(null, 0);
            recycleMap(thumbMap);
            thumbMap = null;
        }
        thumbUriKey = null;
        videoUri = uri;
        videoName = VideoOutput.displayName(this, uri);
        if (videoName.isEmpty()) {
            videoName = "video";
        }
        rememberVideo();
        savedPositionMs = 0;
        wasPlaying = false;
        durationKnown = false;
        durationMs = 0;
        if (probe.displayW > 0 && probe.displayH > 0) {
            overlayView.setVideoSize(probe.displayW, probe.displayH);
        }
        updateVideoUi();
        updateTimeLabel(0);
        if (probe.durationSec > 0) {
            onDurationKnown(Math.round(probe.durationSec * 1000.0));
        }
        buildPlayer();
        seekToMs(0);
        if (pendingPickSubAfterVideo) {
            pendingPickSubAfterVideo = false;
            pickSubtitle();
        } else if (timelineView.getCueCount() == 0 && srtPath == null) {
            offerDraft(uri);
        }
    }

    /** A previous draft exists for this video: offer to continue it. */
    private void offerDraft(Uri uri) {
        File draft = draftFile(uri);
        if (!draft.exists() || draft.length() == 0) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_draft_title)
                .setMessage(R.string.ed_draft_msg)
                .setPositiveButton(R.string.ed_draft_continue, (d, w) ->
                        setCuesAndRefresh(SubtitleIO.parse(SrtWriter.readFile(draft)), true))
                .setNegativeButton(R.string.ed_draft_new, null)
                .show();
    }

    private void onSubtitlePicked(Uri uri) {
        final String name = VideoOutput.displayName(this, uri);
        ioExecutor.execute(() -> {
            byte[] bytes = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    bytes = readAll(in);
                }
            } catch (Exception ignored) {
                bytes = null;
            }
            final List<TimelineView.TlCue> cues = bytes == null ? null
                    : SubtitleIO.parse(SubtitleIO.decode(bytes));
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                if (cues == null) {
                    toast(R.string.err_read_file);
                    return;
                }
                if (cues.isEmpty()) {
                    toast(R.string.ed_err_not_subtitle);
                    return;
                }
                Runnable apply = () -> {
                    srtPath = null;
                    setCuesAndRefresh(cues, true);
                    dirtySinceSave = true;
                    writeDraft();
                    toast(getString(R.string.tl_srt_imported, cues.size()));
                };
                if (timelineView.getCueCount() > 0) {
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.ed_replace_title)
                            .setMessage(getString(R.string.ed_replace_msg, name))
                            .setPositiveButton(R.string.ed_replace_yes, (d, w) -> apply.run())
                            .setNegativeButton(R.string.btn_cancel, null)
                            .show();
                } else {
                    apply.run();
                }
            });
        });
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        long total = 0;
        while ((read = in.read(buffer)) != -1) {
            baos.write(buffer, 0, read);
            total += read;
            if (total > 30L * 1024 * 1024) {
                throw new IOException("file too large");
            }
        }
        return baos.toByteArray();
    }

    // ------------------------------------------------------------ cue list / search

    private void showCueList(boolean focusSearch) {
        endTypingSession();
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_cue_list, null);
        EditText edtSearch = view.findViewById(R.id.edtSearch);
        EditText edtReplace = view.findViewById(R.id.edtReplace);
        View btnReplaceAll = view.findViewById(R.id.btnReplaceAll);
        TextView txtCount = view.findViewById(R.id.txtCount);
        ListView list = view.findViewById(R.id.lstCues);
        final List<Integer> shown = new ArrayList<>();
        final BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int position) {
                return shown.get(position);
            }

            @Override
            public long getItemId(int position) {
                return shown.get(position);
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_cue_row, parent, false);
                int idx = shown.get(position);
                TimelineView.TlCue cue = timelineView.cueAt(idx);
                ((TextView) row.findViewById(R.id.txtRowIndex)).setText(String.valueOf(idx + 1));
                ((TextView) row.findViewById(R.id.txtRowTimes)).setText(cue == null ? ""
                        : SubtitleIO.formatEditTime(cue.startMs) + "  →  "
                        + SubtitleIO.formatEditTime(cue.endMs));
                TextView txt = row.findViewById(R.id.txtRowText);
                txt.setText(cue == null || cue.text.trim().isEmpty()
                        ? getString(R.string.ed_empty_cue) : cue.text);
                row.setBackgroundColor(idx == timelineView.getSelectedIndex()
                        ? 0x332196F3 : 0x00000000);
                return row;
            }
        };
        final Runnable filter = () -> {
            String q = edtSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (int i = 0; i < timelineView.getCueCount(); i++) {
                if (q.isEmpty() || timelineView.cueAt(i).text.toLowerCase(Locale.ROOT).contains(q)) {
                    shown.add(i);
                }
            }
            txtCount.setText(getString(R.string.ed_list_count, shown.size(),
                    timelineView.getCueCount()));
            adapter.notifyDataSetChanged();
        };
        list.setAdapter(adapter);
        filter.run();
        edtSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                filter.run();
            }
        });
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.ed_tool_list)
                .setView(view)
                .setNegativeButton(R.string.ed_close, null)
                .create();
        list.setOnItemClickListener((parent, v, position, id) -> {
            int idx = shown.get(position);
            timelineView.select(idx);
            seekToMs(timelineView.cueAt(idx).startMs);
            dialog.dismiss();
        });
        btnReplaceAll.setOnClickListener(v -> {
            String find = edtSearch.getText().toString();
            if (find.isEmpty()) {
                toast(R.string.ed_err_find_empty);
                return;
            }
            int n = timelineView.replaceAll(find, edtReplace.getText().toString(), true);
            toast(getString(R.string.ed_replaced, n));
            filter.run();
        });
        int sel = timelineView.getSelectedIndex();
        if (sel >= 0) {
            list.setSelection(Math.max(0, sel - 2));
        }
        dialog.show();
        if (focusSearch) {
            edtSearch.requestFocus();
        }
    }

    // ------------------------------------------------------------ shift

    private void showShiftDialog() {
        endTypingSession();
        if (timelineView.getCueCount() == 0) {
            toast(R.string.editor_empty);
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_shift, null);
        EditText edt = view.findViewById(R.id.edtShift);
        RadioButton rbFrom = view.findViewById(R.id.rbShiftFromSelected);
        RadioButton rbAll = view.findViewById(R.id.rbShiftAll);
        boolean hasSel = timelineView.getSelectedIndex() >= 0;
        rbFrom.setEnabled(hasSel);
        if (hasSel) {
            rbFrom.setText(getString(R.string.ed_shift_from, timelineView.getSelectedIndex() + 1));
        }
        rbAll.setChecked(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_tool_shift)
                .setView(view)
                .setPositiveButton(R.string.ed_apply, (d, w) -> {
                    String t = toLatinDigits(edt.getText().toString().trim()).replace('٫', '.');
                    double sec;
                    try {
                        sec = Double.parseDouble(t);
                    } catch (NumberFormatException e) {
                        toast(R.string.tl_err_bad_time);
                        return;
                    }
                    long delta = Math.round(sec * 1000);
                    int from = rbFrom.isChecked() ? timelineView.getSelectedIndex() : 0;
                    if (timelineView.shiftCues(delta, from)) {
                        toast(getString(R.string.ed_shifted, t));
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    // ------------------------------------------------------------ style

    private void applyStyleToOverlay() {
        styleTypeface = FontStore.typeface(this, style.fontKey);
        overlayView.setStyle(style, styleTypeface);
    }

    /** Style dialog with live preview. {@code after} runs on OK. */
    private void showStyleDialog(final Runnable after) {
        final SubStyle work = style.copy();
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_style, null);
        final SubtitleOverlayView preview = view.findViewById(R.id.stylePreview);
        preview.setVideoSize(16, 9);
        preview.setText(getString(R.string.ed_style_sample));
        final Spinner spFont = view.findViewById(R.id.spFont);
        final Spinner spText = view.findViewById(R.id.spTextColor);
        final Spinner spOutline = view.findViewById(R.id.spOutlineColor);
        final Spinner spBoxColor = view.findViewById(R.id.spBoxColor);
        final Spinner spPos = view.findViewById(R.id.spPosition);
        final SeekBar sbSize = view.findViewById(R.id.sbSize);
        final SeekBar sbOutline = view.findViewById(R.id.sbOutline);
        final SeekBar sbBoxAlpha = view.findViewById(R.id.sbBoxAlpha);
        final SeekBar sbMargin = view.findViewById(R.id.sbMargin);
        final TextView txtSize = view.findViewById(R.id.txtSizeVal);
        final TextView txtOutline = view.findViewById(R.id.txtOutlineVal);
        final TextView txtBoxAlpha = view.findViewById(R.id.txtBoxAlphaVal);
        final TextView txtMargin = view.findViewById(R.id.txtMarginVal);
        final SwitchCompat swBox = view.findViewById(R.id.swBox);
        final CheckBox cbBold = view.findViewById(R.id.cbBold);
        final CheckBox cbShadow = view.findViewById(R.id.cbShadow);
        final View boxRow = view.findViewById(R.id.boxOptions);
        final View outlineRow = view.findViewById(R.id.outlineOptions);

        final Runnable refresh = () -> {
            preview.setStyle(work, FontStore.typeface(this, work.fontKey));
            boxRow.setVisibility(work.boxEnabled ? View.VISIBLE : View.GONE);
            outlineRow.setVisibility(work.boxEnabled ? View.GONE : View.VISIBLE);
            txtSize.setText(String.valueOf(work.sizePx));
            txtOutline.setText(String.format(Locale.US, "%.1f", work.outlineWidth));
            txtBoxAlpha.setText(getString(R.string.percent_format,
                    Math.round(((work.boxColor >>> 24) & 0xFF) * 100f / 255f)));
            txtMargin.setText(String.valueOf(work.marginV));
        };

        // Colours
        String[] colorNames = new String[SubStyle.COLORS.length];
        for (int i = 0; i < colorNames.length; i++) {
            colorNames[i] = getString(SubStyle.COLOR_NAMES[i]);
        }
        spText.setAdapter(spinnerAdapter(colorNames));
        spOutline.setAdapter(spinnerAdapter(colorNames));
        spBoxColor.setAdapter(spinnerAdapter(colorNames));
        spText.setSelection(SubStyle.colorIndex(work.textColor));
        spOutline.setSelection(SubStyle.colorIndex(work.outlineColor));
        spBoxColor.setSelection(SubStyle.colorIndex(work.boxColor));
        spText.setOnItemSelectedListener(simpleListener(pos -> {
            work.textColor = SubStyle.COLORS[pos];
            refresh.run();
        }));
        spOutline.setOnItemSelectedListener(simpleListener(pos -> {
            work.outlineColor = SubStyle.COLORS[pos];
            refresh.run();
        }));
        spBoxColor.setOnItemSelectedListener(simpleListener(pos -> {
            int alpha = work.boxColor & 0xFF000000;
            work.boxColor = alpha | (SubStyle.COLORS[pos] & 0x00FFFFFF);
            refresh.run();
        }));
        spPos.setAdapter(spinnerAdapter(new String[]{getString(R.string.ed_pos_bottom),
                getString(R.string.ed_pos_middle), getString(R.string.ed_pos_top)}));
        spPos.setSelection(work.position);
        spPos.setOnItemSelectedListener(simpleListener(pos -> {
            work.position = pos;
            refresh.run();
        }));

        // Fonts (+ import)
        final List<FontStore.FontEntry> fonts = new ArrayList<>();
        final Runnable fillFonts = () -> {
            fonts.clear();
            fonts.addAll(FontStore.list(this));
            List<String> labels = new ArrayList<>();
            int sel = 0;
            for (int i = 0; i < fonts.size(); i++) {
                labels.add(fonts.get(i).label);
                if (fonts.get(i).key.equals(work.fontKey)) {
                    sel = i;
                }
            }
            labels.add(getString(R.string.ed_font_import));
            spFont.setAdapter(spinnerAdapter(labels.toArray(new String[0])));
            spFont.setSelection(sel);
        };
        fillFonts.run();
        spFont.setOnItemSelectedListener(simpleListener(pos -> {
            if (pos >= fonts.size()) {
                // "Import a font file…"
                fontPickedCallback = () -> {
                    String key = lastImportedFontKey;
                    if (key != null) {
                        work.fontKey = key;
                    }
                    fillFonts.run();
                    refresh.run();
                };
                pickFont();
                // Reset selection to the current font meanwhile.
                for (int i = 0; i < fonts.size(); i++) {
                    if (fonts.get(i).key.equals(work.fontKey)) {
                        spFont.setSelection(i);
                    }
                }
                return;
            }
            work.fontKey = fonts.get(pos).key;
            refresh.run();
        }));

        sbSize.setMax(96 - 14);
        sbSize.setProgress(work.sizePx - 14);
        sbSize.setOnSeekBarChangeListener(seekListener(p -> {
            work.sizePx = 14 + p;
            refresh.run();
        }));
        sbOutline.setMax(12);
        sbOutline.setProgress(Math.round(work.outlineWidth * 2));
        sbOutline.setOnSeekBarChangeListener(seekListener(p -> {
            work.outlineWidth = p / 2f;
            refresh.run();
        }));
        sbBoxAlpha.setMax(100);
        sbBoxAlpha.setProgress(Math.round(((work.boxColor >>> 24) & 0xFF) * 100f / 255f));
        sbBoxAlpha.setOnSeekBarChangeListener(seekListener(p -> {
            int a = Math.round(p * 255f / 100f);
            work.boxColor = (a << 24) | (work.boxColor & 0x00FFFFFF);
            refresh.run();
        }));
        sbMargin.setMax(200);
        sbMargin.setProgress(work.marginV);
        sbMargin.setOnSeekBarChangeListener(seekListener(p -> {
            work.marginV = p;
            refresh.run();
        }));
        swBox.setChecked(work.boxEnabled);
        swBox.setOnCheckedChangeListener((b, c) -> {
            work.boxEnabled = c;
            refresh.run();
        });
        cbBold.setChecked(work.bold);
        cbBold.setOnCheckedChangeListener((b, c) -> {
            work.bold = c;
            refresh.run();
        });
        cbShadow.setChecked(work.shadow);
        cbShadow.setOnCheckedChangeListener((b, c) -> {
            work.shadow = c;
            refresh.run();
        });
        refresh.run();

        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_tool_style)
                .setView(view)
                .setPositiveButton(R.string.ed_apply, (d, w) -> {
                    style = work;
                    style.save(this);
                    applyStyleToOverlay();
                    if (after != null) {
                        after.run();
                    }
                })
                .setNeutralButton(R.string.ed_style_reset, (d, w) -> {
                    style = new SubStyle();
                    style.save(this);
                    applyStyleToOverlay();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .setOnDismissListener(d -> fontPickedCallback = null)
                .show();
    }

    private String lastImportedFontKey;

    private void pickFont() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"font/ttf", "font/otf",
                "application/x-font-ttf", "application/x-font-otf", "font/sfnt",
                "application/vnd.ms-opentype", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_PICK_FONT);
        } catch (Exception e) {
            toast(R.string.err_read_file);
        }
    }

    private void onFontPicked(Uri uri) {
        final String name = VideoOutput.displayName(this, uri);
        ioExecutor.execute(() -> {
            String key = null;
            try {
                key = FontStore.importFont(this, uri, name);
            } catch (Exception ignored) {
                key = null;
            }
            final String k = key;
            runOnUiThread(() -> {
                if (destroyed) {
                    return;
                }
                if (k == null) {
                    toast(R.string.ed_err_font);
                    return;
                }
                lastImportedFontKey = k;
                toast(R.string.ed_font_imported);
                if (fontPickedCallback != null) {
                    fontPickedCallback.run();
                }
            });
        });
    }

    private ArrayAdapter<String> spinnerAdapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, R.layout.item_spinner, items);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown);
        return a;
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private static AdapterView.OnItemSelectedListener simpleListener(IntConsumer c) {
        return new AdapterView.OnItemSelectedListener() {
            private boolean first = true;

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (first) {
                    // The initial setSelection callback is not a user choice.
                    first = false;
                    return;
                }
                c.accept(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
    }

    private static SeekBar.OnSeekBarChangeListener seekListener(IntConsumer c) {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    c.accept(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        };
    }

    // ------------------------------------------------------------ export

    private void showExportDialog() {
        endTypingSession();
        if (EditorExportState.INSTANCE.running) {
            showExportProgress();
            return;
        }
        if (warnEmptyCues()) {
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_export, null);
        RadioGroup rg = view.findViewById(R.id.rgExportMode);
        View softOptions = view.findViewById(R.id.softOptions);
        View hardOptions = view.findViewById(R.id.hardOptions);
        View nameRow = view.findViewById(R.id.nameRow);
        Spinner spContainer = view.findViewById(R.id.spContainer);
        Spinner spLang = view.findViewById(R.id.spLang);
        Spinner spEncoder = view.findViewById(R.id.spEncoder);
        EditText edtName = view.findViewById(R.id.edtOutName);
        TextView txtStyleSummary = view.findViewById(R.id.txtStyleSummary);
        View btnEditStyle = view.findViewById(R.id.btnEditStyle);
        spContainer.setAdapter(spinnerAdapter(new String[]{"MP4 (mov_text)", "MKV (SubRip)"}));
        spLang.setAdapter(LanguageList.adapter(this));
        spLang.setSelection(Math.max(0, LanguageList.indexOf(AppPrefs.getTargetLang(this))));
        spEncoder.setAdapter(spinnerAdapter(new String[]{getString(R.string.ed_enc_standard),
                getString(R.string.ed_enc_hw)}));
        edtName.setText(VideoOutput.baseName(videoName.isEmpty() ? "video" : videoName)
                + "_sub");
        final Runnable updateSummary = () -> txtStyleSummary.setText(styleSummary());
        updateSummary.run();
        btnEditStyle.setOnClickListener(v -> showStyleDialog(updateSummary));
        rg.setOnCheckedChangeListener((group, id) -> {
            softOptions.setVisibility(id == R.id.rbSoft ? View.VISIBLE : View.GONE);
            hardOptions.setVisibility(id == R.id.rbHard ? View.VISIBLE : View.GONE);
            nameRow.setVisibility(id == R.id.rbSrt ? View.GONE : View.VISIBLE);
        });
        rg.check(R.id.rbSoft);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_tool_export)
                .setView(view)
                .setPositiveButton(R.string.ed_export_start, (d, w) -> {
                    int id = rg.getCheckedRadioButtonId();
                    if (id == R.id.rbSrt) {
                        onSaveClicked();
                        return;
                    }
                    if (videoUri == null) {
                        toast(R.string.tl_no_video);
                        pickVideo();
                        return;
                    }
                    startExport(id == R.id.rbHard,
                            spContainer.getSelectedItemPosition() == 1 ? "mkv" : "mp4",
                            LanguageList.codeAt(spLang.getSelectedItemPosition()),
                            spEncoder.getSelectedItemPosition() == 1
                                    ? EditorExportService.ENCODER_HW
                                    : EditorExportService.ENCODER_MPEG4,
                            edtName.getText().toString());
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private String styleSummary() {
        String font = "";
        for (FontStore.FontEntry e : FontStore.list(this)) {
            if (e.key.equals(style.fontKey)) {
                font = e.label;
            }
        }
        return getString(R.string.ed_style_summary, font, style.sizePx,
                getString(SubStyle.COLOR_NAMES[SubStyle.colorIndex(style.textColor)]),
                getString(style.position == SubStyle.POS_TOP ? R.string.ed_pos_top
                        : style.position == SubStyle.POS_MIDDLE ? R.string.ed_pos_middle
                        : R.string.ed_pos_bottom));
    }

    private void startExport(boolean hard, String container, String lang, String encoder,
                             String name) {
        File srt = new File(new File(getCacheDir(), "export"), "editor_export.srt");
        try {
            SrtWriter.writeFile(srt, buildSrtContent());
        } catch (IOException e) {
            toast(R.string.tl_err_save_failed);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 77);
        }
        if (player != null && player.isPlaying()) {
            player.pause();
        }
        Intent intent = new Intent(this, EditorExportService.class);
        intent.setAction(EditorExportService.ACTION_START);
        intent.putExtra(EditorExportService.EXTRA_VIDEO_URI, videoUri.toString());
        intent.putExtra(EditorExportService.EXTRA_SRT_PATH, srt.getAbsolutePath());
        intent.putExtra(EditorExportService.EXTRA_MODE, hard
                ? EditorExportService.MODE_HARD : EditorExportService.MODE_SOFT);
        intent.putExtra(EditorExportService.EXTRA_CONTAINER, container);
        intent.putExtra(EditorExportService.EXTRA_LANG, lang);
        intent.putExtra(EditorExportService.EXTRA_ENCODER, encoder);
        intent.putExtra(EditorExportService.EXTRA_OUT_NAME, name);
        exportSeenVersion = -1;
        ContextCompat.startForegroundService(this, intent);
        showExportProgress();
    }

    private void showExportProgress() {
        if (exportDialog != null && exportDialog.isShowing()) {
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_progress, null);
        exportBar = view.findViewById(R.id.progressBar);
        exportText = view.findViewById(R.id.txtProgress);
        exportDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.ex_notif_title)
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(R.string.btn_cancel, (d, w) -> {
                    Intent stop = new Intent(this, EditorExportService.class);
                    stop.setAction(EditorExportService.ACTION_STOP);
                    try {
                        startService(stop);
                    } catch (Exception ignored) {
                        // Service already gone.
                    }
                })
                .setPositiveButton(R.string.ed_hide, null)
                .create();
        exportDialog.show();
        exportSeenVersion = -1;
        pollExport();
    }

    private void pollExport() {
        EditorExportState s = EditorExportState.INSTANCE;
        if (s.version == exportSeenVersion) {
            return;
        }
        exportSeenVersion = s.version;
        if (s.running) {
            if (exportDialog != null && exportDialog.isShowing()) {
                if (s.pct < 0) {
                    exportBar.setIndeterminate(true);
                } else {
                    exportBar.setIndeterminate(false);
                    exportBar.setProgress(s.pct);
                }
                String text = s.text;
                if (s.pct >= 0) {
                    text = text + "\n" + getString(R.string.percent_format, s.pct);
                    if (s.etaSec > 0) {
                        text = text + " · " + getString(R.string.ex_eta,
                                ProgressMeter.formatEta(s.etaSec));
                    }
                }
                exportText.setText(text);
            }
            return;
        }
        if (s.stage == EditorExportState.STAGE_IDLE) {
            return;
        }
        if (exportDialog != null) {
            exportDialog.dismiss();
            exportDialog = null;
        }
        final int stage = s.stage;
        final Uri out = s.outputUri;
        final String msg = s.message;
        s.acknowledge();
        exportSeenVersion = s.version;
        if (stage == EditorExportState.STAGE_DONE) {
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle(R.string.ex_done_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.ok, null);
            if (out != null) {
                b.setNeutralButton(R.string.ed_open_video, (d, w) -> {
                    Intent view = new Intent(Intent.ACTION_VIEW);
                    view.setDataAndType(out, "video/*");
                    view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(view);
                    } catch (Exception e) {
                        toast(R.string.ed_err_no_player);
                    }
                });
            }
            b.show();
        } else if (stage == EditorExportState.STAGE_ERROR) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.ex_failed_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.ok, null)
                    .show();
        } else if (stage == EditorExportState.STAGE_CANCELLED) {
            toast(R.string.ex_cancelled);
        }
    }

    // ------------------------------------------------------------ thumbnails

    private void startThumbnails() {
        if (videoUri == null || durationMs <= 0) {
            return;
        }
        String key = videoUri.toString();
        if (key.equals(thumbUriKey)) {
            return;
        }
        thumbUriKey = key;
        thumbCancelled = false;
        final Uri uri = videoUri;
        final long dur = durationMs;
        new Thread(() -> loadThumbnails(uri, dur), "ed-thumbs").start();
    }

    private void loadThumbnails(Uri uri, long dur) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Map<Long, Bitmap> map = new HashMap<>();
        final long step = Math.max(2000, dur / 40);
        try {
            retriever.setDataSource(this, uri);
            for (long t = 0; t < dur && !thumbCancelled; t += step) {
                Bitmap frame;
                try {
                    frame = retriever.getFrameAtTime(t * 1000,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                } catch (Exception e) {
                    frame = null;
                }
                if (frame != null) {
                    int h = 54;
                    int w = Math.max(1, Math.round(frame.getWidth() * h / (float) frame.getHeight()));
                    Bitmap scaled = Bitmap.createScaledBitmap(frame, Math.min(w, 160), h, true);
                    if (scaled != frame) {
                        frame.recycle();
                    }
                    map.put(t, scaled);
                }
            }
        } catch (Exception ignored) {
            // Thumbnails are decoration only.
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
                // ignore
            }
        }
        if (thumbCancelled) {
            recycleMap(map);
            return;
        }
        runOnUiThread(() -> {
            if (destroyed || !uri.equals(videoUri)) {
                recycleMap(map);
                return;
            }
            Map<Long, Bitmap> old = thumbMap;
            thumbMap = map;
            timelineView.setThumbnails(map, step);
            if (old != null) {
                recycleMap(old);
            }
        });
    }

    private static void recycleMap(Map<Long, Bitmap> map) {
        for (Bitmap bitmap : map.values()) {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    // ------------------------------------------------------------ helpers

    private void hideKeyboard(View v) {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void toast(int resId) {
        toast(getString(resId));
    }
}
