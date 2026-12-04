package com.example.gharpuztranslator;

import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Fonts for subtitles (v1.0): the four bundled Persian fonts in
 * assets/fonts plus any .ttf / .otf the user imports from phone
 * storage (copied into filesDir/fonts/user). Gives a Typeface for the
 * preview and a ready font folder + family name for libass (burn).
 *
 * Keys: "asset:Name.ttf" or "user:Name.ttf".
 */
public final class FontStore {

    public static final String DEFAULT_KEY = "asset:Vazirmatn-Regular.ttf";

    private static final String[] ASSET_FILES = {
            "Vazirmatn-Regular.ttf", "Samim.ttf", "Shabnam.ttf", "Sahel.ttf"};
    private static final String[] ASSET_FAMILIES = {
            "Vazirmatn", "Samim", "Shabnam", "Sahel"};

    private FontStore() {
    }

    public static final class FontEntry {
        public final String key;
        public final String label;

        FontEntry(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    /** Bundled fonts first, then imported ones (sorted by name). */
    public static List<FontEntry> list(Context context) {
        List<FontEntry> out = new ArrayList<>();
        for (int i = 0; i < ASSET_FILES.length; i++) {
            out.add(new FontEntry("asset:" + ASSET_FILES[i], ASSET_FAMILIES[i]));
        }
        File[] files = userDir(context).listFiles();
        if (files != null) {
            Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File f : files) {
                if (isFontName(f.getName())) {
                    String family = familyName(f);
                    String label = (family == null ? f.getName() : family)
                            + "  (" + f.getName() + ")";
                    out.add(new FontEntry("user:" + f.getName(), label));
                }
            }
        }
        return out;
    }

    public static boolean isFontName(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.endsWith(".ttf") || n.endsWith(".otf");
    }

    static File userDir(Context context) {
        File dir = new File(new File(context.getFilesDir(), "fonts"), "user");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Copies a picked font into app storage. Returns its key, or null
     * when the file is not a readable TrueType / OpenType font.
     * Run off the main thread.
     */
    public static String importFont(Context context, Uri uri, String displayName)
            throws IOException {
        String name = displayName == null ? "" : displayName.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (!isFontName(name)) {
            name = "font_" + System.currentTimeMillis() + ".ttf";
        }
        File dest = new File(userDir(context), name);
        File tmp = new File(userDir(context), name + ".part");
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) {
                throw new IOException("no stream");
            }
            byte[] buf = new byte[64 * 1024];
            int r;
            long total = 0;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
                total += r;
                if (total > 60L * 1024 * 1024) {
                    throw new IOException("font too large");
                }
            }
        }
        if (!looksLikeFont(tmp)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return null;
        }
        try {
            Typeface tf = Typeface.createFromFile(tmp);
            if (tf == null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return null;
        }
        //noinspection ResultOfMethodCallIgnored
        dest.delete();
        if (!tmp.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("rename failed");
        }
        return "user:" + dest.getName();
    }

    public static boolean deleteUserFont(Context context, String key) {
        if (key == null || !key.startsWith("user:")) {
            return false;
        }
        return new File(userDir(context), key.substring(5)).delete();
    }

    /** Typeface for the preview (falls back to the default typeface). */
    public static Typeface typeface(Context context, String key) {
        try {
            if (key != null && key.startsWith("user:")) {
                File f = new File(userDir(context), key.substring(5));
                if (f.exists()) {
                    return Typeface.createFromFile(f);
                }
            } else {
                String asset = assetName(key);
                return Typeface.createFromAsset(context.getAssets(), "fonts/" + asset);
            }
        } catch (Exception ignored) {
            // fall through
        }
        return Typeface.DEFAULT;
    }

    private static String assetName(String key) {
        if (key != null && key.startsWith("asset:")) {
            String name = key.substring(6);
            for (String a : ASSET_FILES) {
                if (a.equals(name)) {
                    return a;
                }
            }
        }
        return ASSET_FILES[0];
    }

    /** Burn-ready font: a folder holding just this font + its family. */
    public static final class Prepared {
        public File dir;
        public File file;
        public String family;
    }

    /**
     * Prepares a folder with only the chosen font for libass
     * (fontsdir) and reads the family name from the font itself, which
     * is what libass matches against. Run off the main thread.
     */
    public static Prepared prepareForBurn(Context context, String key) throws IOException {
        File dir = new File(context.getCacheDir(), "burnfonts");
        if (dir.exists()) {
            File[] old = dir.listFiles();
            if (old != null) {
                for (File f : old) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } else if (!dir.mkdirs()) {
            throw new IOException("mkdir");
        }
        File out;
        if (key != null && key.startsWith("user:")) {
            File src = new File(userDir(context), key.substring(5));
            if (!src.exists()) {
                key = DEFAULT_KEY;
                return prepareForBurn(context, key);
            }
            out = new File(dir, src.getName());
            copy(new java.io.FileInputStream(src), out);
        } else {
            String asset = assetName(key);
            out = new File(dir, asset);
            copy(context.getAssets().open("fonts/" + asset), out);
        }
        Prepared p = new Prepared();
        p.dir = dir;
        p.file = out;
        String family = familyName(out);
        if (family == null) {
            String asset = assetName(key);
            int idx = Arrays.asList(ASSET_FILES).indexOf(asset);
            family = idx >= 0 ? ASSET_FAMILIES[idx] : "Sans";
        }
        p.family = family;
        return p;
    }

    private static void copy(InputStream in, File out) throws IOException {
        try (InputStream input = in; OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = input.read(buf)) != -1) {
                os.write(buf, 0, r);
            }
        }
    }

    private static boolean looksLikeFont(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            if (raf.length() < 12) {
                return false;
            }
            int tag = raf.readInt();
            return tag == 0x00010000 || tag == 0x4F54544F /* OTTO */
                    || tag == 0x74727565 /* true */;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Reads the family name (name table, nameID 16 then 1) from a
     * TTF/OTF file. Returns null when it cannot be read.
     */
    public static String familyName(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(4);
            int numTables = raf.readUnsignedShort();
            raf.seek(12);
            long nameOffset = -1;
            for (int i = 0; i < numTables; i++) {
                int tag = raf.readInt();
                raf.readInt(); // checksum
                long offset = raf.readInt() & 0xFFFFFFFFL;
                raf.readInt(); // length
                if (tag == 0x6E616D65) { // 'name'
                    nameOffset = offset;
                    break;
                }
            }
            if (nameOffset < 0) {
                return null;
            }
            raf.seek(nameOffset);
            raf.readUnsignedShort(); // format
            int count = raf.readUnsignedShort();
            int stringOffset = raf.readUnsignedShort();
            String best = null;
            int bestScore = -1;
            for (int i = 0; i < count; i++) {
                int platform = raf.readUnsignedShort();
                int encoding = raf.readUnsignedShort();
                int language = raf.readUnsignedShort();
                int nameId = raf.readUnsignedShort();
                int length = raf.readUnsignedShort();
                int off = raf.readUnsignedShort();
                if (nameId != 1 && nameId != 16) {
                    continue;
                }
                int score = (nameId == 1 ? 10 : 0)
                        + (platform == 3 ? 4 : (platform == 1 ? 2 : 1))
                        + ((platform == 3 && language == 0x409) || (platform == 1 && language == 0) ? 2 : 0);
                if (score <= bestScore) {
                    continue;
                }
                long here = raf.getFilePointer();
                raf.seek(nameOffset + stringOffset + off);
                byte[] data = new byte[length];
                raf.readFully(data);
                raf.seek(here);
                String s = (platform == 3 || platform == 0)
                        ? new String(data, StandardCharsets.UTF_16BE)
                        : new String(data, StandardCharsets.ISO_8859_1);
                s = s.trim();
                if (!s.isEmpty()) {
                    best = s;
                    bestScore = score;
                }
                if (encoding < 0) {
                    break;
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }
}
