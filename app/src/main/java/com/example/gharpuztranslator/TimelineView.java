package com.example.gharpuztranslator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.core.content.ContextCompat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Video-editor style subtitle timeline (v1.0 rewrite).
 *
 * Rows from top to bottom: time ruler, video thumbnails, cue track.
 * - Ruler: tick spacing adapts to the zoom level and labels are only
 *   drawn where they fit, so they never overlap.
 * - Pinch to zoom, drag empty space to scroll, tap empty space to seek,
 *   double-tap empty space to add a cue, tap a cue to select it, drag a
 *   cue to move it, drag its edges to change start / end (edges snap to
 *   the playhead and to neighbouring cues), long-press for a menu.
 * - Full undo / redo history of every change.
 *
 * The cue list is the single source of truth for the editor: the
 * activity reads live text from here for the playback overlay, so a
 * cue's text is visible the moment it is typed.
 */
public class TimelineView extends View {

    /** One subtitle cue. */
    public static final class TlCue {
        public long startMs;
        public long endMs;
        public String text;

        public TlCue(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text == null ? "" : text;
        }

        public TlCue copy() {
            return new TlCue(startMs, endMs, text);
        }
    }

    public interface Listener {
        /** Selection changed (index -1 = nothing selected). */
        void onCueSelected(int index);

        /** Any cue data changed (times, text, count, undo/redo). */
        void onCuesChanged();

        /** The user tapped / scrubbed the timeline to a time. */
        void onSeek(long ms);

        /** Long-press on a cue. */
        void onCueLongPressed(int index);
    }

    public static final long MIN_CUE_MS = 200;
    private static final long DEFAULT_CUE_MS = 2000;
    private static final float MAX_PX_PER_SEC = 600f;
    private static final int UNDO_CAP = 100;

    private static final int MODE_NONE = 0;
    private static final int MODE_SCROLL = 1;
    private static final int MODE_MOVE = 2;
    private static final int MODE_LEFT = 3;
    private static final int MODE_RIGHT = 4;

    private static final long[] RULER_STEPS = {
            100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000,
            60000, 120000, 300000, 600000, 900000, 1800000, 3600000};

    private static final class Snapshot {
        final List<TlCue> cues;
        final int selected;

        Snapshot(List<TlCue> cues, int selected) {
            this.cues = cues;
            this.selected = selected;
        }
    }

    private Listener listener;
    private final List<TlCue> cues = new ArrayList<>();
    private final ArrayDeque<Snapshot> undoStack = new ArrayDeque<>();
    private final ArrayDeque<Snapshot> redoStack = new ArrayDeque<>();
    private long durationMs = 0;
    private float pxPerSec = 0f;
    private boolean fitApplied = false;
    private long scrollMs = 0;
    private long playheadMs = 0;
    private int selectedIndex = -1;
    private boolean snapEnabled = true;
    private Map<Long, Bitmap> thumbs;
    private long thumbBucketMs = 0;

    private int dragMode = MODE_NONE;
    private int dragIndex = -1;
    private float downX = 0f;
    private float lastX = 0f;
    private long origStart = 0;
    private long origEnd = 0;
    private boolean moved = false;
    private boolean scaling = false;

    private float density = 1f;
    private final Paint bgPaint = new Paint();
    private final Paint thumbPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint rulerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rulerTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cueFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cueStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptyCuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gripPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cueTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint indexPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF dst = new RectF();

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    public TimelineView(Context context) {
        super(context);
        init(context);
    }

    public TimelineView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public TimelineView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        density = getResources().getDisplayMetrics().density;
        // Time always runs left -> right, also in the RTL Persian UI.
        setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        int accent = ThemeHelper.accentColor(context);
        int textPrimary = ContextCompat.getColor(context, R.color.text_primary);
        int textSecondary = ContextCompat.getColor(context, R.color.text_secondary);
        int textHint = ContextCompat.getColor(context, R.color.text_hint);

        bgPaint.setColor(Color.argb(28, Color.red(textHint), Color.green(textHint),
                Color.blue(textHint)));
        rulerPaint.setStyle(Paint.Style.STROKE);
        rulerPaint.setStrokeWidth(dp(1));
        rulerPaint.setColor(textHint);
        rulerTextPaint.setColor(textSecondary);
        rulerTextPaint.setTextSize(sp(10));
        rulerTextPaint.setTextAlign(Paint.Align.CENTER);
        cueFillPaint.setStyle(Paint.Style.FILL);
        cueFillPaint.setColor(Color.argb(60, Color.red(textSecondary),
                Color.green(textSecondary), Color.blue(textSecondary)));
        cueStrokePaint.setStyle(Paint.Style.STROKE);
        cueStrokePaint.setStrokeWidth(dp(1));
        cueStrokePaint.setColor(textSecondary);
        emptyCuePaint.setStyle(Paint.Style.FILL);
        emptyCuePaint.setColor(Color.argb(70, 255, 193, 7));
        selFillPaint.setStyle(Paint.Style.FILL);
        selFillPaint.setColor(Color.argb(110, Color.red(accent),
                Color.green(accent), Color.blue(accent)));
        selStrokePaint.setStyle(Paint.Style.STROKE);
        selStrokePaint.setStrokeWidth(dp(2));
        selStrokePaint.setColor(accent);
        gripPaint.setStyle(Paint.Style.FILL);
        gripPaint.setColor(accent);
        cueTextPaint.setColor(textPrimary);
        cueTextPaint.setTextSize(sp(12));
        indexPaint.setColor(textHint);
        indexPaint.setTextSize(sp(9));
        playheadPaint.setStyle(Paint.Style.STROKE);
        playheadPaint.setStrokeWidth(dp(2));
        playheadPaint.setColor(accent);
        playheadFillPaint.setStyle(Paint.Style.FILL);
        playheadFillPaint.setColor(accent);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(ScaleGestureDetector detector) {
                        scaling = true;
                        dragMode = MODE_NONE;
                        return true;
                    }

                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        zoomAround(detector.getFocusX(), detector.getScaleFactor());
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        if (hitTest(e.getX(), e.getY()) >= 0) {
                            return true;
                        }
                        long t = clampTime(xToTime(e.getX()));
                        playheadMs = t;
                        invalidate();
                        if (listener != null) {
                            listener.onSeek(t);
                        }
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        int hit = hitTest(e.getX(), e.getY());
                        if (hit >= 0) {
                            // Double-tap a cue: jump the playhead to it.
                            long t = cues.get(hit).startMs;
                            playheadMs = t;
                            invalidate();
                            if (listener != null) {
                                listener.onSeek(t);
                            }
                            return true;
                        }
                        if (e.getY() >= trackTop()) {
                            addCueAt(xToTime(e.getX()), "");
                        }
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        if (scaling || moved) {
                            return;
                        }
                        int hit = hitTest(e.getX(), e.getY());
                        if (hit < 0) {
                            return;
                        }
                        dragMode = MODE_NONE;
                        dragIndex = -1;
                        select(hit);
                        if (listener != null) {
                            listener.onCueLongPressed(hit);
                        }
                    }
                });
    }

    // ------------------------------------------------------------ public API

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setSnapEnabled(boolean enabled) {
        snapEnabled = enabled;
    }

    public boolean isSnapEnabled() {
        return snapEnabled;
    }

    public void setDurationMs(long ms) {
        durationMs = Math.max(0, ms);
        if (getWidth() > 0 && !fitApplied && durationMs > 0) {
            pxPerSec = computeDefaultZoom();
            fitApplied = true;
        }
        if (pxPerSec <= 0) {
            pxPerSec = computeDefaultZoom();
        }
        pxPerSec = clampPx(pxPerSec);
        playheadMs = clampTime(playheadMs);
        clampScroll();
        invalidate();
    }

    public long getDurationMs() {
        return durationMs;
    }

    /** Replaces all cues (import / load). Clears the undo history. */
    public void setCues(List<TlCue> newCues) {
        cues.clear();
        if (newCues != null) {
            for (TlCue cue : newCues) {
                if (cue != null) {
                    cues.add(cue.copy());
                }
            }
        }
        normalize();
        undoStack.clear();
        redoStack.clear();
        selectedIndex = -1;
        clampScroll();
        invalidate();
        notifySelected();
        notifyChanged();
    }

    /** Deep copy of the cues. */
    public List<TlCue> getCues() {
        List<TlCue> out = new ArrayList<>(cues.size());
        for (TlCue cue : cues) {
            out.add(cue.copy());
        }
        return out;
    }

    public int getCueCount() {
        return cues.size();
    }

    /** Read-only access to one live cue (do not modify). */
    public TlCue cueAt(int index) {
        return index >= 0 && index < cues.size() ? cues.get(index) : null;
    }

    /** Index of the cue shown at {@code ms}, or -1. */
    public int indexAtTime(long ms) {
        int lo = 0;
        int hi = cues.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            TlCue cue = cues.get(mid);
            if (ms < cue.startMs) {
                hi = mid - 1;
            } else if (ms >= cue.endMs) {
                lo = mid + 1;
            } else {
                return mid;
            }
        }
        return -1;
    }

    /** Live text at {@code ms} ("" when no cue is active). */
    public String textAtTime(long ms) {
        int i = indexAtTime(ms);
        return i < 0 ? "" : cues.get(i).text;
    }

    public void setPlayheadMs(long ms) {
        long value = clampTime(ms);
        boolean changed = value != playheadMs;
        playheadMs = value;
        if (changed && getWidth() > 0 && dragMode == MODE_NONE) {
            float x = timeToX(value);
            if (x > getWidth() - dp(24) || x < dp(8)) {
                // Page the view so the playhead stays visible while playing.
                scrollMs = value - (long) (visibleMs() * 0.15f);
                clampScroll();
            }
        }
        invalidate();
    }

    public long getPlayheadMs() {
        return playheadMs;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public TlCue getSelectedCue() {
        return cueAt(selectedIndex);
    }

    /** Selects a cue (-1 clears) and scrolls it into view. */
    public void select(int index) {
        int value = (index < 0 || index >= cues.size()) ? -1 : index;
        boolean changed = value != selectedIndex;
        selectedIndex = value;
        if (value >= 0) {
            ensureVisible(cues.get(value));
        }
        invalidate();
        if (changed) {
            notifySelected();
        }
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    /** Records the current state so the next change can be undone. */
    public void pushUndo() {
        undoStack.push(new Snapshot(getCues(), selectedIndex));
        while (undoStack.size() > UNDO_CAP) {
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    public boolean undo() {
        if (undoStack.isEmpty()) {
            return false;
        }
        redoStack.push(new Snapshot(getCues(), selectedIndex));
        restore(undoStack.pop());
        return true;
    }

    public boolean redo() {
        if (redoStack.isEmpty()) {
            return false;
        }
        undoStack.push(new Snapshot(getCues(), selectedIndex));
        restore(redoStack.pop());
        return true;
    }

    private void restore(Snapshot snapshot) {
        cues.clear();
        for (TlCue cue : snapshot.cues) {
            cues.add(cue.copy());
        }
        selectedIndex = snapshot.selected < cues.size() ? snapshot.selected
                : cues.size() - 1;
        invalidate();
        notifySelected();
        notifyChanged();
    }

    /** Adds an empty cue at the playhead (fills the free gap there). */
    public boolean addCueAtPlayhead() {
        return addCueAt(playheadMs, "");
    }

    /**
     * Adds a cue starting at {@code t} (or in the free gap around it)
     * and selects it. Returns false when there is no free space.
     */
    public boolean addCueAt(long t, String text) {
        t = clampTime(t);
        int inside = indexAtTime(t);
        if (inside >= 0) {
            // Playhead inside an existing cue: put the new cue right after it.
            t = cues.get(inside).endMs;
        }
        long prevEnd = 0;
        long nextStart = durationMs > 0 ? durationMs : Long.MAX_VALUE / 4;
        for (TlCue cue : cues) {
            if (cue.endMs <= t) {
                prevEnd = Math.max(prevEnd, cue.endMs);
            }
            if (cue.startMs >= t) {
                nextStart = Math.min(nextStart, cue.startMs);
            }
        }
        long start = Math.max(t, prevEnd);
        long end = Math.min(start + DEFAULT_CUE_MS, nextStart);
        if (end - start < MIN_CUE_MS) {
            return false;
        }
        pushUndo();
        int index = insertionIndex(start);
        cues.add(index, new TlCue(start, end, text));
        selectedIndex = index;
        ensureVisible(cues.get(index));
        invalidate();
        notifySelected();
        notifyChanged();
        return true;
    }

    public boolean deleteSelected() {
        return deleteCueAt(selectedIndex);
    }

    public boolean deleteCueAt(int index) {
        if (index < 0 || index >= cues.size()) {
            return false;
        }
        pushUndo();
        cues.remove(index);
        if (selectedIndex >= cues.size()) {
            selectedIndex = cues.size() - 1;
        }
        invalidate();
        notifySelected();
        notifyChanged();
        return true;
    }

    public boolean duplicateSelected() {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long dur = cue.endMs - cue.startMs;
        long nextStart = nextStartOf(selectedIndex);
        long start = cue.endMs;
        long end = Math.min(start + dur, nextStart);
        if (end - start < MIN_CUE_MS) {
            return false;
        }
        pushUndo();
        cues.add(selectedIndex + 1, new TlCue(start, end, cue.text));
        selectedIndex++;
        invalidate();
        notifySelected();
        notifyChanged();
        return true;
    }

    /**
     * Splits the selected cue at the playhead. The text is divided at
     * the word boundary closest to the time ratio.
     */
    public boolean splitSelectedAtPlayhead() {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long ph = playheadMs;
        if (ph - cue.startMs < MIN_CUE_MS || cue.endMs - ph < MIN_CUE_MS) {
            // Playhead outside: split in the middle instead.
            ph = (cue.startMs + cue.endMs) / 2;
            if (ph - cue.startMs < MIN_CUE_MS) {
                return false;
            }
        }
        String text = cue.text == null ? "" : cue.text.trim();
        String first = text;
        String second = "";
        String[] words = text.split("\\s+");
        if (words.length > 1) {
            double ratio = (ph - cue.startMs) / (double) (cue.endMs - cue.startMs);
            int cut = (int) Math.round(words.length * ratio);
            cut = Math.max(1, Math.min(words.length - 1, cut));
            StringBuilder a = new StringBuilder();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < words.length; i++) {
                StringBuilder sb = i < cut ? a : b;
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(words[i]);
            }
            first = a.toString();
            second = b.toString();
        }
        pushUndo();
        long end = cue.endMs;
        cue.endMs = ph;
        cue.text = first;
        cues.add(selectedIndex + 1, new TlCue(ph, end, second));
        selectedIndex++;
        invalidate();
        notifySelected();
        notifyChanged();
        return true;
    }

    public boolean mergeSelectedWithNext() {
        TlCue cue = getSelectedCue();
        if (cue == null || selectedIndex + 1 >= cues.size()) {
            return false;
        }
        TlCue next = cues.get(selectedIndex + 1);
        String a = cue.text == null ? "" : cue.text.trim();
        String b = next.text == null ? "" : next.text.trim();
        pushUndo();
        cue.endMs = next.endMs;
        cue.text = a.isEmpty() ? b : (b.isEmpty() ? a : a + "\n" + b);
        cues.remove(selectedIndex + 1);
        invalidate();
        notifySelected();
        notifyChanged();
        return true;
    }

    /**
     * Sets a cue's text. When {@code recordUndo} is false the change is
     * folded into the last undo step (used while typing, after one
     * {@link #pushUndo()} at the start of the edit).
     */
    public void setCueText(int index, String text, boolean recordUndo) {
        if (index < 0 || index >= cues.size()) {
            return;
        }
        String value = text == null ? "" : text;
        TlCue cue = cues.get(index);
        if (value.equals(cue.text)) {
            return;
        }
        if (recordUndo) {
            pushUndo();
        }
        cue.text = value;
        invalidate();
        notifyChanged();
    }

    /** Sets exact times of a cue; false when invalid or overlapping. */
    public boolean setCueTimes(int index, long startMs, long endMs) {
        TlCue cue = cueAt(index);
        if (cue == null || startMs < 0 || endMs - startMs < MIN_CUE_MS) {
            return false;
        }
        if (durationMs > 0 && endMs > durationMs + 1000) {
            return false;
        }
        if (startMs < prevEndOf(index) || endMs > nextStartOf(index)) {
            return false;
        }
        if (startMs == cue.startMs && endMs == cue.endMs) {
            return true;
        }
        pushUndo();
        cue.startMs = startMs;
        cue.endMs = endMs;
        invalidate();
        notifyChanged();
        return true;
    }

    public boolean nudgeSelectedStart(long deltaMs) {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long value = clampL(cue.startMs + deltaMs, prevEndOf(selectedIndex),
                cue.endMs - MIN_CUE_MS);
        return setCueTimes(selectedIndex, value, cue.endMs);
    }

    public boolean nudgeSelectedEnd(long deltaMs) {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long value = clampL(cue.endMs + deltaMs, cue.startMs + MIN_CUE_MS,
                nextStartOf(selectedIndex));
        return setCueTimes(selectedIndex, cue.startMs, value);
    }

    /** Moves the whole selected cue (keeps its length). */
    public boolean nudgeSelected(long deltaMs) {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long len = cue.endMs - cue.startMs;
        long start = clampL(cue.startMs + deltaMs, prevEndOf(selectedIndex),
                nextStartOf(selectedIndex) - len);
        return setCueTimes(selectedIndex, start, start + len);
    }

    public boolean setSelectedStartAtPlayhead() {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long end = Math.max(cue.endMs, playheadMs + MIN_CUE_MS);
        end = Math.min(end, nextStartOf(selectedIndex));
        return setCueTimes(selectedIndex, playheadMs, end);
    }

    public boolean setSelectedEndAtPlayhead() {
        TlCue cue = getSelectedCue();
        if (cue == null) {
            return false;
        }
        long start = Math.min(cue.startMs, playheadMs - MIN_CUE_MS);
        start = Math.max(start, prevEndOf(selectedIndex));
        return setCueTimes(selectedIndex, start, playheadMs);
    }

    /**
     * Shifts cues by {@code deltaMs}: all of them, or from
     * {@code fromIndex} on. Cues pushed before 0 are clamped.
     */
    public boolean shiftCues(long deltaMs, int fromIndex) {
        if (cues.isEmpty() || deltaMs == 0) {
            return false;
        }
        int from = Math.max(0, fromIndex);
        if (from >= cues.size()) {
            return false;
        }
        if (from > 0 && deltaMs < 0) {
            long room = cues.get(from).startMs - cues.get(from - 1).endMs;
            if (-deltaMs > room) {
                deltaMs = -room;
            }
        }
        if (deltaMs == 0) {
            return false;
        }
        pushUndo();
        for (int i = from; i < cues.size(); i++) {
            TlCue cue = cues.get(i);
            long len = cue.endMs - cue.startMs;
            cue.startMs = Math.max(0, cue.startMs + deltaMs);
            cue.endMs = cue.startMs + len;
        }
        normalize();
        invalidate();
        notifyChanged();
        return true;
    }

    /** Removes every cue (undoable). */
    public void clearAll() {
        if (cues.isEmpty()) {
            return;
        }
        pushUndo();
        cues.clear();
        selectedIndex = -1;
        invalidate();
        notifySelected();
        notifyChanged();
    }

    /** Replaces text in every cue; returns the number of cues changed. */
    public int replaceAll(String find, String replacement, boolean ignoreCase) {
        if (find == null || find.isEmpty()) {
            return 0;
        }
        String repl = replacement == null ? "" : replacement;
        int changed = 0;
        List<TlCue> before = getCues();
        for (TlCue cue : cues) {
            String out = ignoreCase
                    ? cue.text.replaceAll("(?i)" + java.util.regex.Pattern.quote(find),
                    java.util.regex.Matcher.quoteReplacement(repl))
                    : cue.text.replace(find, repl);
            if (!out.equals(cue.text)) {
                cue.text = out;
                changed++;
            }
        }
        if (changed > 0) {
            undoStack.push(new Snapshot(before, selectedIndex));
            redoStack.clear();
            invalidate();
            notifyChanged();
        }
        return changed;
    }

    public void setThumbnails(Map<Long, Bitmap> thumbs, long bucketMs) {
        this.thumbs = thumbs;
        this.thumbBucketMs = bucketMs;
        invalidate();
    }

    public void zoomIn() {
        zoomAround(timeToX(playheadMs), 1.6f);
    }

    public void zoomOut() {
        zoomAround(timeToX(playheadMs), 1f / 1.6f);
    }

    /** Fits the whole video in the view. */
    public void zoomFit() {
        if (getWidth() <= 0) {
            return;
        }
        pxPerSec = clampPx(fitPx());
        scrollMs = 0;
        clampScroll();
        invalidate();
    }

    // ------------------------------------------------------------ measure / draw

    private float rulerH() {
        return dp(22);
    }

    private float thumbH() {
        return dp(34);
    }

    private float trackTop() {
        return getPaddingTop() + rulerH() + thumbH();
    }

    private float cueH() {
        return dp(48);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desired = Math.round(rulerH() + thumbH() + cueH() + dp(12))
                + getPaddingTop() + getPaddingBottom();
        int width = resolveSize(getSuggestedMinimumWidth(), widthMeasureSpec);
        setMeasuredDimension(width, resolveSize(desired, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!fitApplied && durationMs > 0 && w > 0) {
            pxPerSec = computeDefaultZoom();
            fitApplied = true;
        }
        if (pxPerSec <= 0) {
            pxPerSec = computeDefaultZoom();
        }
        pxPerSec = clampPx(pxPerSec);
        clampScroll();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        float top = getPaddingTop();
        canvas.drawRect(0, top + rulerH(), getWidth(), getHeight(), bgPaint);
        drawRuler(canvas, top);
        drawThumbs(canvas, top + rulerH());
        drawCues(canvas, trackTop() + dp(6));
        drawPlayhead(canvas);
    }

    private void drawRuler(Canvas canvas, float top) {
        float baseY = top + rulerH();
        canvas.drawLine(0, baseY, getWidth(), baseY, rulerPaint);
        if (pxPerSec <= 0) {
            return;
        }
        // Major step: the smallest step whose labels fit with a gap.
        float labelW = rulerTextPaint.measureText("00:00:00") + dp(14);
        long step = RULER_STEPS[RULER_STEPS.length - 1];
        for (long s : RULER_STEPS) {
            if (s / 1000f * pxPerSec >= labelW) {
                step = s;
                break;
            }
        }
        float stepPx = step / 1000f * pxPerSec;
        int minorCount = stepPx >= dp(60) ? 10 : (stepPx >= dp(30) ? 5 : 2);
        long minor = Math.max(1, step / minorCount);
        boolean drawMinor = minor / 1000f * pxPerSec >= dp(5);
        long visEnd = scrollMs + visibleMs();
        long first = Math.max(0, (scrollMs / step) * step);
        float lastLabelRight = -Float.MAX_VALUE;
        float textY = top + sp(10) + dp(1);
        for (long t = first; t <= visEnd + step; t += step) {
            float x = timeToX(t);
            canvas.drawLine(x, baseY - dp(8), x, baseY, rulerPaint);
            String label = rulerLabel(t, step);
            float half = rulerTextPaint.measureText(label) / 2f;
            if (x - half > lastLabelRight + dp(6) && x - half >= -half) {
                canvas.drawText(label, x, textY, rulerTextPaint);
                lastLabelRight = x + half;
            }
            if (drawMinor) {
                for (int i = 1; i < minorCount; i++) {
                    float mx = timeToX(t + minor * i);
                    float len = (minorCount == 10 && i == 5) ? dp(6) : dp(3);
                    canvas.drawLine(mx, baseY - len, mx, baseY, rulerPaint);
                }
            }
        }
    }

    private static String rulerLabel(long t, long step) {
        long h = t / 3600000;
        long m = (t % 3600000) / 60000;
        long s = (t % 60000) / 1000;
        if (step < 1000) {
            long tenth = (t % 1000) / 100;
            if (h > 0) {
                return String.format(Locale.US, "%d:%02d:%02d.%d", h, m, s, tenth);
            }
            return String.format(Locale.US, "%d:%02d.%d", m, s, tenth);
        }
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void drawThumbs(Canvas canvas, float top) {
        if (thumbs == null || thumbBucketMs <= 0 || durationMs <= 0) {
            return;
        }
        float h = thumbH();
        long visEnd = scrollMs + visibleMs();
        long first = (scrollMs / thumbBucketMs) * thumbBucketMs;
        for (long t = first; t <= visEnd; t += thumbBucketMs) {
            Bitmap bitmap = thumbs.get(t);
            if (bitmap == null || bitmap.isRecycled() || bitmap.getHeight() <= 0) {
                continue;
            }
            float x0 = timeToX(t);
            float x1 = Math.min(timeToX(t + thumbBucketMs), timeToX(durationMs));
            float bw = bitmap.getWidth() * h / bitmap.getHeight();
            int save = canvas.save();
            canvas.clipRect(x0, top, x1, top + h);
            for (float x = x0; x < x1; x += bw) {
                dst.set(x, top, x + bw, top + h);
                canvas.drawBitmap(bitmap, null, dst, thumbPaint);
            }
            canvas.restoreToCount(save);
        }
    }

    private void drawCues(Canvas canvas, float cueTop) {
        float h = cueH() - dp(6);
        long visEnd = scrollMs + visibleMs();
        for (int i = 0; i < cues.size(); i++) {
            TlCue cue = cues.get(i);
            if (cue.endMs <= scrollMs || cue.startMs >= visEnd) {
                continue;
            }
            float x0 = timeToX(cue.startMs);
            float x1 = timeToX(cue.endMs);
            rect.set(x0, cueTop, x1, cueTop + h);
            boolean selected = i == selectedIndex;
            boolean empty = cue.text == null || cue.text.trim().isEmpty();
            canvas.drawRoundRect(rect, dp(6), dp(6), selected ? selFillPaint
                    : (empty ? emptyCuePaint : cueFillPaint));
            canvas.drawRoundRect(rect, dp(6), dp(6),
                    selected ? selStrokePaint : cueStrokePaint);
            int save = canvas.save();
            canvas.clipRect(rect);
            float avail = (x1 - x0) - dp(10);
            if (avail > dp(10)) {
                canvas.drawText(String.valueOf(i + 1), x0 + dp(5),
                        cueTop + sp(9) + dp(2), indexPaint);
                String text = empty ? "…" : cue.text.replace('\n', ' ');
                CharSequence shown = android.text.TextUtils.ellipsize(text,
                        cueTextPaint, avail, android.text.TextUtils.TruncateAt.END);
                float ty = cueTop + h / 2f + dp(4)
                        - (cueTextPaint.descent() + cueTextPaint.ascent()) / 2f;
                canvas.drawText(shown, 0, shown.length(), x0 + dp(5), ty, cueTextPaint);
            }
            canvas.restoreToCount(save);
            if (selected) {
                float gt = cueTop + dp(10);
                float gb = cueTop + h - dp(10);
                rect.set(x0 - dp(2), gt, x0 + dp(2), gb);
                canvas.drawRoundRect(rect, dp(2), dp(2), gripPaint);
                rect.set(x1 - dp(2), gt, x1 + dp(2), gb);
                canvas.drawRoundRect(rect, dp(2), dp(2), gripPaint);
            }
        }
    }

    private void drawPlayhead(Canvas canvas) {
        float x = timeToX(playheadMs);
        if (x < -dp(6) || x > getWidth() + dp(6)) {
            return;
        }
        float top = getPaddingTop() + rulerH();
        canvas.drawLine(x, top - dp(8), x, getHeight(), playheadPaint);
        float r = dp(5);
        canvas.drawCircle(x, top - dp(8), r, playheadFillPaint);
    }

    // ------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (scaleDetector.isInProgress() || event.getPointerCount() > 1) {
            dragMode = MODE_NONE;
            dragIndex = -1;
            if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                scaling = false;
            }
            return true;
        }
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                scaling = false;
                downX = x;
                lastX = x;
                moved = false;
                int hit = hitTest(x, y);
                if (hit >= 0) {
                    dragIndex = hit;
                    if (hit != selectedIndex) {
                        selectedIndex = hit;
                        notifySelected();
                    }
                    TlCue cue = cues.get(hit);
                    origStart = cue.startMs;
                    origEnd = cue.endMs;
                    float x0 = timeToX(cue.startMs);
                    float x1 = timeToX(cue.endMs);
                    float edge = Math.min(dp(22), (x1 - x0) / 3f);
                    if (x - x0 <= edge) {
                        dragMode = MODE_LEFT;
                    } else if (x1 - x <= edge) {
                        dragMode = MODE_RIGHT;
                    } else {
                        dragMode = MODE_MOVE;
                    }
                    invalidate();
                } else {
                    dragMode = MODE_SCROLL;
                    dragIndex = -1;
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragMode == MODE_NONE || scaling) {
                    return true;
                }
                float dxTotal = x - downX;
                if (!moved && Math.abs(dxTotal) > dp(8)) {
                    moved = true;
                    if (dragMode != MODE_SCROLL) {
                        pushUndo();
                    }
                }
                if (moved) {
                    if (dragMode == MODE_SCROLL) {
                        if (pxPerSec > 0) {
                            scrollMs -= (long) ((x - lastX) / pxPerSec * 1000f);
                            clampScroll();
                        }
                    } else if (dragIndex >= 0 && dragIndex < cues.size()) {
                        long dt = pxPerSec > 0 ? (long) (dxTotal / pxPerSec * 1000f) : 0;
                        applyDrag(dt);
                        autoScrollNearEdge(x);
                    }
                    invalidate();
                }
                lastX = x;
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (moved && dragMode != MODE_SCROLL && dragMode != MODE_NONE) {
                    notifyChanged();
                }
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                dragMode = MODE_NONE;
                dragIndex = -1;
                moved = false;
                scaling = false;
                return true;
            }
            default:
                return true;
        }
    }

    private void autoScrollNearEdge(float x) {
        float edge = dp(28);
        long step = (long) (visibleMs() * 0.02f);
        if (x > getWidth() - edge) {
            scrollMs += step;
            clampScroll();
        } else if (x < edge) {
            scrollMs -= step;
            clampScroll();
        }
    }

    private void applyDrag(long dt) {
        TlCue cue = cues.get(dragIndex);
        long prevEnd = prevEndOf(dragIndex);
        long nextStart = nextStartOf(dragIndex);
        long snap = (long) (dp(10) / Math.max(1f, pxPerSec) * 1000f);
        if (dragMode == MODE_MOVE) {
            long len = origEnd - origStart;
            long start = origStart + dt;
            if (snapEnabled) {
                start = snapTo(start, snap, prevEnd);
                long end = snapTo(start + len, snap, nextStart);
                start = end - len;
            }
            start = clampL(start, prevEnd, nextStart - len);
            cue.startMs = start;
            cue.endMs = start + len;
        } else if (dragMode == MODE_LEFT) {
            long start = origStart + dt;
            if (snapEnabled) {
                start = snapTo(start, snap, prevEnd);
            }
            cue.startMs = clampL(start, prevEnd, cue.endMs - MIN_CUE_MS);
        } else if (dragMode == MODE_RIGHT) {
            long end = origEnd + dt;
            if (snapEnabled) {
                end = snapTo(end, snap, nextStart);
            }
            cue.endMs = clampL(end, cue.startMs + MIN_CUE_MS, nextStart);
        }
    }

    /** Snaps to the playhead or a neighbour edge when within range. */
    private long snapTo(long t, long range, long neighbour) {
        if (Math.abs(t - playheadMs) <= range) {
            return playheadMs;
        }
        if (neighbour >= 0 && neighbour < Long.MAX_VALUE / 8
                && Math.abs(t - neighbour) <= range) {
            return neighbour;
        }
        return t;
    }

    private int hitTest(float x, float y) {
        float top = trackTop();
        if (y < top || y > top + cueH() + dp(8)) {
            return -1;
        }
        long t = xToTime(x);
        long slop = (long) (dp(6) / Math.max(1f, pxPerSec) * 1000f);
        int best = -1;
        for (int i = 0; i < cues.size(); i++) {
            TlCue cue = cues.get(i);
            if (t >= cue.startMs - slop && t <= cue.endMs + slop) {
                best = i;
                if (t >= cue.startMs && t <= cue.endMs) {
                    return i;
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------------ helpers

    private void zoomAround(float focusX, float factor) {
        if (pxPerSec <= 0) {
            return;
        }
        long tFocus = xToTime(focusX);
        pxPerSec = clampPx(pxPerSec * factor);
        scrollMs = tFocus - (long) (focusX / pxPerSec * 1000f);
        clampScroll();
        invalidate();
    }

    private void ensureVisible(TlCue cue) {
        if (getWidth() <= 0 || pxPerSec <= 0) {
            return;
        }
        float x0 = timeToX(cue.startMs);
        float x1 = timeToX(cue.endMs);
        if (x0 < 0 || x1 > getWidth()) {
            scrollMs = cue.startMs - (long) (visibleMs() * 0.2f);
            clampScroll();
        }
    }

    private void normalize() {
        Collections.sort(cues, (a, b) -> Long.compare(a.startMs, b.startMs));
        long prevEnd = 0;
        for (TlCue cue : cues) {
            if (cue.text == null) {
                cue.text = "";
            }
            if (cue.startMs < 0) {
                cue.startMs = 0;
            }
            if (cue.startMs < prevEnd) {
                cue.startMs = prevEnd;
            }
            if (cue.endMs < cue.startMs + MIN_CUE_MS) {
                cue.endMs = cue.startMs + MIN_CUE_MS;
            }
            prevEnd = cue.endMs;
        }
    }

    private int insertionIndex(long start) {
        int index = 0;
        while (index < cues.size() && cues.get(index).startMs < start) {
            index++;
        }
        return index;
    }

    private long prevEndOf(int index) {
        return index > 0 && index - 1 < cues.size() ? cues.get(index - 1).endMs : 0;
    }

    private long nextStartOf(int index) {
        if (index + 1 < cues.size()) {
            return cues.get(index + 1).startMs;
        }
        long limit = Math.max(durationMs, cues.isEmpty() ? 0 : cues.get(cues.size() - 1).endMs);
        return durationMs > 0 ? Math.max(limit, durationMs) : Long.MAX_VALUE / 4;
    }

    private void notifySelected() {
        if (listener != null) {
            listener.onCueSelected(selectedIndex);
        }
    }

    private void notifyChanged() {
        if (listener != null) {
            listener.onCuesChanged();
        }
    }

    private long contentEndMs() {
        long end = durationMs;
        if (!cues.isEmpty()) {
            end = Math.max(end, cues.get(cues.size() - 1).endMs);
        }
        return Math.max(end, 10000);
    }

    private float fitPx() {
        if (getWidth() <= 0) {
            return 50f * density;
        }
        return getWidth() / (contentEndMs() / 1000f);
    }

    /** Default zoom: about 12 s visible, never less than the whole video fit. */
    private float computeDefaultZoom() {
        if (getWidth() <= 0) {
            return 50f * density;
        }
        float twelve = getWidth() / 12f;
        return Math.max(fitPx(), twelve);
    }

    private float clampPx(float px) {
        float min = Math.min(fitPx(), 50f * density);
        return Math.max(min, Math.min(MAX_PX_PER_SEC * density, px));
    }

    private long visibleMs() {
        return pxPerSec <= 0 ? 0 : (long) (getWidth() / pxPerSec * 1000f);
    }

    private void clampScroll() {
        long max = Math.max(0, contentEndMs() - visibleMs() + 500);
        scrollMs = clampL(scrollMs, 0, max);
    }

    private long clampTime(long t) {
        long max = durationMs > 0 ? durationMs : contentEndMs();
        return clampL(t, 0, max);
    }

    private float timeToX(long t) {
        return (t - scrollMs) / 1000f * pxPerSec;
    }

    private long xToTime(float x) {
        return pxPerSec <= 0 ? 0 : scrollMs + (long) (x / pxPerSec * 1000f);
    }

    private static long clampL(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? Math.max(lo, hi) : v);
    }

    private float dp(float v) {
        return v * density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }
}
