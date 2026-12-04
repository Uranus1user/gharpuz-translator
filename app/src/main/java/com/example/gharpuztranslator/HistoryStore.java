package com.example.gharpuztranslator;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Translation history, kept in SharedPreferences as a JSON array
 * (no new dependency). Capped at 50 entries; the oldest are pruned.
 * Each entry records what was translated, with which engine/model,
 * how many cues, how long it took, and when.
 */
public final class HistoryStore {

    private HistoryStore() {
    }

    private static final String KEY_HISTORY = "history_json";
    private static final int MAX_ENTRIES = 50;

    public static final String KIND_TRANSLATE = "translate";
    public static final String KIND_PIPELINE = "pipeline";

    public static class Entry {
        public final long id;
        public final String kind;
        public final String title;
        public final String engine;
        /** v7: language codes. Old entries (v6 and earlier) only stored
         * enToFa and are mapped to en/fa or fa/en when read. */
        public final String sourceLang;
        public final String targetLang;
        public final boolean enToFa;
        public final int cueCount;
        public final long durationSec;
        public final long timestampMs;
        /** v7: filename of the internal SRT copy under filesDir/subtitles
         * (null when there is none — e.g. entries from before v7). */
        public final String outName;

        Entry(long id, String kind, String title, String engine,
              String sourceLang, String targetLang,
              int cueCount, long durationSec, long timestampMs, String outName) {
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.engine = engine;
            this.sourceLang = sourceLang == null ? "en" : sourceLang;
            this.targetLang = targetLang == null ? "fa" : targetLang;
            this.enToFa = "en".equals(this.sourceLang) && "fa".equals(this.targetLang);
            this.cueCount = cueCount;
            this.durationSec = durationSec;
            this.timestampMs = timestampMs;
            this.outName = outName;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(AppPrefs.PREFS, Context.MODE_PRIVATE);
    }

    public static void add(Context context, String kind, String title, String engine,
                           String sourceLang, String targetLang,
                           int cueCount, long durationSec, String outName) {
        List<Entry> entries = list(context);
        long id = System.currentTimeMillis();
        entries.add(0, new Entry(id, kind, title == null ? "" : title,
                engine == null ? "" : engine,
                sourceLang == null ? "en" : sourceLang,
                targetLang == null ? "fa" : targetLang,
                cueCount, durationSec, id, outName));
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(entries.size() - 1);
        }
        save(context, entries);
    }

    /** v7: attach the internal SRT copy name to the newest matching entry
     * (the Translate screen only knows the saved name after the save). */
    public static void updateLatestOutName(Context context, String kind,
                                           String title, String outName) {
        List<Entry> entries = list(context);
        for (Entry e : entries) {
            if (kind.equals(e.kind) && title.equals(e.title)) {
                entries.set(entries.indexOf(e), new Entry(
                        e.id, e.kind, e.title, e.engine,
                        e.sourceLang, e.targetLang,
                        e.cueCount, e.durationSec, e.timestampMs, outName));
                break;
            }
        }
        save(context, entries);
    }

    public static List<Entry> list(Context context) {
        List<Entry> out = new ArrayList<>();
        String json = prefs(context).getString(KEY_HISTORY, null);
        if (json == null || json.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                // v7 entries store "src"/"tgt"; older entries only stored
                // "enToFa" and are mapped to en/fa or fa/en.
                String src = o.optString("src", null);
                String tgt = o.optString("tgt", null);
                if (src == null || tgt == null) {
                    boolean oldEnToFa = o.optBoolean("enToFa", true);
                    src = oldEnToFa ? "en" : "fa";
                    tgt = oldEnToFa ? "fa" : "en";
                }
                out.add(new Entry(
                        o.optLong("id", 0),
                        o.optString("kind", KIND_TRANSLATE),
                        o.optString("title", ""),
                        o.optString("engine", ""),
                        src, tgt,
                        o.optInt("cues", 0),
                        o.optLong("dur", 0),
                        o.optLong("ts", 0),
                        o.optString("out", null)));
            }
        } catch (Exception ignored) {
            // Corrupt history: start fresh instead of crashing.
            return new ArrayList<>();
        }
        return out;
    }

    public static int count(Context context) {
        return list(context).size();
    }

    public static void delete(Context context, long id) {
        List<Entry> entries = list(context);
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id == id) {
                entries.remove(i);
                break;
            }
        }
        save(context, entries);
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_HISTORY).apply();
    }

    private static void save(Context context, List<Entry> entries) {
        try {
            JSONArray arr = new JSONArray();
            for (Entry e : entries) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("kind", e.kind);
                o.put("title", e.title);
                o.put("engine", e.engine);
                o.put("src", e.sourceLang);
                o.put("tgt", e.targetLang);
                o.put("enToFa", e.enToFa);
                o.put("cues", e.cueCount);
                o.put("dur", e.durationSec);
                o.put("ts", e.timestampMs);
                if (e.outName != null) {
                    o.put("out", e.outName);
                }
                arr.put(o);
            }
            prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply();
        } catch (Exception ignored) {
            // History is best-effort; never break a translation over it.
        }
    }
}
