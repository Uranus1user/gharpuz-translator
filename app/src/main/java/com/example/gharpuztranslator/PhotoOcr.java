package com.example.gharpuztranslator;

import android.graphics.Bitmap;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Photo OCR for photo translation (v1.0).
 *
 * - The image is scaled so its LONG edge is at most 2048 px (the old
 *   code only limited the width, so tall phone photos were huge) and
 *   small images are upscaled so small print is readable.
 * - ML Kit lines are regrouped into paragraphs (lines that sit under
 *   each other with similar height and overlapping columns), because
 *   ML Kit's own blocks are often single words on signs or menus, and
 *   translating single words gives poor results.
 * - Paragraphs are returned in reading order (top-to-bottom, columns
 *   left-to-right) with their line boxes, in the original bitmap's
 *   coordinates.
 * - Errors are thrown, not swallowed, so the screen can show them.
 */
public final class PhotoOcr {

    private PhotoOcr() {
    }

    public static final class Block {
        /** Lines joined with '\n' (as seen on the photo). */
        public String text = "";
        /** Lines joined into one sentence for translation. */
        public String sentence = "";
        public final Rect box = new Rect();
        public final List<Rect> lineBoxes = new ArrayList<>();
        public int lineCount;
    }

    private static final class Line {
        String text;
        Rect box;
        boolean used;
    }

    private static final int MAX_EDGE = 2048;
    private static final int MIN_EDGE = 900;

    public static List<Block> recognize(Bitmap bitmap) throws Exception {
        List<Block> out = new ArrayList<>();
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return out;
        }
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        float scale = 1f;
        int maxEdge = Math.max(w, h);
        int minEdge = Math.min(w, h);
        if (maxEdge > MAX_EDGE) {
            scale = MAX_EDGE / (float) maxEdge;
        } else if (minEdge < MIN_EDGE) {
            scale = Math.min(2f, Math.min(MIN_EDGE / (float) minEdge, MAX_EDGE / (float) maxEdge));
        }
        Bitmap ocr = bitmap;
        if (Math.abs(scale - 1f) > 0.01f) {
            ocr = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(w * scale)),
                    Math.max(1, Math.round(h * scale)), true);
        }
        TextRecognizer recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            Text result = Tasks.await(recognizer.process(InputImage.fromBitmap(ocr, 0)),
                    90, TimeUnit.SECONDS);
            if (result == null) {
                return out;
            }
            float inv = 1f / scale;
            List<Line> lines = new ArrayList<>();
            for (Text.TextBlock block : result.getTextBlocks()) {
                for (Text.Line line : block.getLines()) {
                    Rect b = line.getBoundingBox();
                    String t = line.getText() == null ? "" : line.getText().trim();
                    if (b == null || t.isEmpty() || !SrtParser.hasLetter(t)) {
                        continue;
                    }
                    Line l = new Line();
                    l.text = t;
                    l.box = new Rect(Math.round(b.left * inv), Math.round(b.top * inv),
                            Math.round(b.right * inv), Math.round(b.bottom * inv));
                    if (l.box.width() > 0 && l.box.height() > 0) {
                        lines.add(l);
                    }
                }
            }
            out = group(lines);
            return out;
        } finally {
            try {
                recognizer.close();
            } catch (Exception ignored) {
                // best effort
            }
            if (ocr != bitmap) {
                ocr.recycle();
            }
        }
    }

    /** Groups lines into paragraphs and sorts them in reading order. */
    private static List<Block> group(List<Line> lines) {
        Collections.sort(lines, (a, b) -> Integer.compare(a.box.top, b.box.top));
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line first = lines.get(i);
            if (first.used) {
                continue;
            }
            first.used = true;
            List<Line> para = new ArrayList<>();
            para.add(first);
            Line last = first;
            for (int j = i + 1; j < lines.size(); j++) {
                Line cand = lines.get(j);
                if (cand.used) {
                    continue;
                }
                int lh = last.box.height();
                int ch = cand.box.height();
                int gap = cand.box.top - last.box.bottom;
                if (gap > Math.max(lh, ch) * 0.9f) {
                    if (cand.box.top > last.box.bottom + 3 * lh) {
                        break; // far below: later lines cannot join
                    }
                    continue;
                }
                float ratio = Math.max(lh, ch) / (float) Math.max(1, Math.min(lh, ch));
                int overlap = Math.min(last.box.right, cand.box.right)
                        - Math.max(last.box.left, cand.box.left);
                int narrow = Math.min(last.box.width(), cand.box.width());
                if (ratio <= 1.6f && gap >= -lh / 2 && overlap > narrow * 0.25f) {
                    cand.used = true;
                    para.add(cand);
                    last = cand;
                }
            }
            blocks.add(toBlock(para));
        }
        // Reading order: band blocks into rows (a block whose vertical
        // centre lies inside the current row joins it), then sort by
        // (row, left). A total order, so sorting can never throw.
        Collections.sort(blocks, (a, b) -> Integer.compare(a.box.top, b.box.top));
        final java.util.Map<Block, Integer> row = new java.util.IdentityHashMap<>();
        int current = -1;
        int bandTop = 0;
        int bandBottom = -1;
        for (Block blk : blocks) {
            int cy = blk.box.centerY();
            if (cy > bandBottom) {
                current++;
                bandTop = blk.box.top;
                bandBottom = blk.box.bottom;
            } else {
                bandBottom = Math.max(bandBottom, Math.min(blk.box.bottom, bandTop
                        + 2 * Math.max(1, bandBottom - bandTop)));
            }
            row.put(blk, current);
        }
        Collections.sort(blocks, (a, b) -> {
            int c = Integer.compare(row.get(a), row.get(b));
            return c != 0 ? c : Integer.compare(a.box.left, b.box.left);
        });
        return blocks;
    }

    private static Block toBlock(List<Line> para) {
        Block b = new Block();
        StringBuilder text = new StringBuilder();
        StringBuilder sentence = new StringBuilder();
        boolean firstLine = true;
        for (Line l : para) {
            if (firstLine) {
                b.box.set(l.box);
            } else {
                b.box.union(l.box);
                text.append('\n');
            }
            text.append(l.text);
            // Join lines into one sentence; undo end-of-line hyphenation.
            if (sentence.length() > 0) {
                char lastChar = sentence.charAt(sentence.length() - 1);
                if (lastChar == '-' && sentence.length() > 1
                        && Character.isLetter(sentence.charAt(sentence.length() - 2))
                        && Character.isLowerCase(l.text.charAt(0))) {
                    sentence.setLength(sentence.length() - 1);
                } else {
                    sentence.append(' ');
                }
            }
            sentence.append(l.text);
            b.lineBoxes.add(new Rect(l.box));
            firstLine = false;
        }
        b.text = text.toString();
        b.sentence = sentence.toString().replaceAll("\\s+", " ").trim();
        b.lineCount = para.size();
        return b;
    }
}
