package com.example.gharpuztranslator;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.StatFs;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Hardware scan + auto recommendation (v1.1).
 *
 * The scan reads only public on-device facts: RAM, CPU cores, ABI list,
 * free storage, Android version, battery level / power-save mode, whether
 * Google Play services is installed, and which GGUF models are already
 * downloaded in filesDir/models. No phone model name or test result is
 * ever shown to the user — the recommendation always says
 * «برای گوشی شما» ("for your phone").
 *
 * Tiers (RAM is the primary signal, cores the secondary):
 *   low      (<= 3 GiB RAM or <= 4 cores)  -> ML Kit first (GGUF is too
 *                                             slow and hot here); the
 *                                             lightest GGUF model is
 *                                             still named as the first
 *                                             download for users who
 *                                             want the offline model.
 *   mid      (4-6 GiB RAM)                -> Index-Translate-2B, else
 *                                             Hy-MT2-1.8B.
 *   high     (8-12 GiB RAM)               -> TranslateGemma-4B, else
 *                                             MiLMMT-46-4B.
 *   flagship (> 12 GiB RAM)               -> Index-Translate-9B, only
 *                                             offered with a size/speed
 *                                             warning (its description
 *                                             in the catalog already
 *                                             says so).
 *   no arm64-v8a ABI                      -> GGUF/Whisper cannot run at
 *                                             all (their native libs are
 *                                             arm64 only); ML Kit is the
 *                                             only option and the scan
 *                                             says so plainly.
 *
 * applyRecommendation() never switches the engine to GGUF without a
 * model that is actually downloaded. If no GGUF model is downloaded it
 * keeps ML Kit and the UI tells the user which model to download first.
 */
public final class DeviceScan {

    private DeviceScan() {
    }

    /** Battery temperature at or above this counts as "hot" (43.0 C). */
    public static final int HOT_BATTERY_TENTHS_C = 430;

    private static final long ONE_GB = 1024L * 1024L * 1024L;

    public static final class Result {
        public long totalRamBytes;
        public long availRamBytes;
        public int cores;
        public boolean hasArm64;
        public long freeBytes;
        public int apiLevel;
        public int batteryPct = -1;
        public boolean powerSave;
        public boolean playServicesInstalled;
        /** Fully downloaded catalog GGUF models. */
        public List<GgufModelCatalog.Model> downloadedGguf = new ArrayList<>();
        /** User-picked .gguf file (Translate screen), if any. */
        public File customGguf;
        /** "mlkit" or "gguf" — the recommended engine. */
        public String engine = AppPrefs.ENGINE_MLKIT;
        /** Best downloaded GGUF model for this phone, or null. */
        public GgufModelCatalog.Model recommendedModel;
        /** First model to download when none is downloaded, or null. */
        public GgufModelCatalog.Model recommendDownload;
        /** False when free space is too small for the recommended download. */
        public boolean enoughSpace = true;
    }

    public static Result scan(Context context) {
        Result r = new Result();
        ActivityManager am = (ActivityManager) context.getSystemService(
                Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            r.totalRamBytes = mi.totalMem;
            r.availRamBytes = mi.availMem;
        }
        r.cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        r.hasArm64 = false;
        if (Build.SUPPORTED_ABIS != null) {
            for (String abi : Build.SUPPORTED_ABIS) {
                if ("arm64-v8a".equals(abi)) {
                    r.hasArm64 = true;
                    break;
                }
            }
        }
        try {
            r.freeBytes = new StatFs(context.getFilesDir().getAbsolutePath())
                    .getAvailableBytes();
        } catch (Exception ignored) {
            r.freeBytes = 0;
        }
        r.apiLevel = Build.VERSION.SDK_INT;
        try {
            Intent battery = context.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) {
                    r.batteryPct = level * 100 / scale;
                }
            }
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                PowerManager pm = (PowerManager) context.getSystemService(
                        Context.POWER_SERVICE);
                if (pm != null) {
                    r.powerSave = pm.isPowerSaveMode();
                }
            } catch (Exception ignored) {
            }
        }
        try {
            context.getPackageManager().getPackageInfo(
                    "com.google.android.gms", 0);
            r.playServicesInstalled = true;
        } catch (PackageManager.NameNotFoundException ignored) {
            r.playServicesInstalled = false;
        } catch (Exception ignored) {
            r.playServicesInstalled = false;
        }
        File modelsDir = new File(context.getFilesDir(), "models");
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            File f = new File(modelsDir, m.fileName);
            if (f.exists() && f.length() == m.sizeBytes) {
                r.downloadedGguf.add(m);
            }
        }
        r.customGguf = AppPrefs.getGgufModelFile(context);

        if (!r.hasArm64) {
            // GGUF/Whisper native libs are arm64 only: ML Kit is the only
            // option on this phone.
            r.engine = AppPrefs.ENGINE_MLKIT;
            return r;
        }
        int tier;
        if (r.totalRamBytes <= 3 * ONE_GB || r.cores <= 4) {
            tier = 0; // low
        } else if (r.totalRamBytes <= 6 * ONE_GB) {
            tier = 1; // mid
        } else if (r.totalRamBytes <= 12 * ONE_GB) {
            tier = 2; // high
        } else {
            tier = 3; // flagship
        }
        if (tier == 0) {
            r.engine = AppPrefs.ENGINE_MLKIT;
            r.recommendDownload = byFileName("Hy-MT2-1.8B-Q4_K_M.gguf");
        } else {
            r.engine = AppPrefs.ENGINE_GGUF;
            r.recommendedModel = bestDownloadedForTier(r.downloadedGguf, tier);
            if (r.recommendedModel == null) {
                if (tier == 1) {
                    r.recommendDownload = byFileName("Index-Translate-2B.Q4_K_M.gguf");
                } else if (tier == 2) {
                    r.recommendDownload = byFileName("translategemma-4b-it.Q4_K_M.gguf");
                } else {
                    r.recommendDownload = byFileName("Index-Translate-9B.Q4_K_M.gguf");
                }
            }
        }
        if (r.recommendDownload != null) {
            r.enoughSpace = r.freeBytes >= r.recommendDownload.sizeBytes
                    + 100L * 1024L * 1024L;
        }
        return r;
    }

    private static GgufModelCatalog.Model byFileName(String fileName) {
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            if (m.fileName.equals(fileName)) {
                return m;
            }
        }
        return null;
    }

    private static GgufModelCatalog.Model findDownloaded(
            List<GgufModelCatalog.Model> downloaded, String fileName) {
        for (GgufModelCatalog.Model m : downloaded) {
            if (m.fileName.equals(fileName)) {
                return m;
            }
        }
        return null;
    }

    /** Best downloaded model for the tier, or null when none is downloaded. */
    private static GgufModelCatalog.Model bestDownloadedForTier(
            List<GgufModelCatalog.Model> downloaded, int tier) {
        if (downloaded.isEmpty()) {
            return null;
        }
        GgufModelCatalog.Model pick = null;
        if (tier == 1) {
            pick = findDownloaded(downloaded, "Index-Translate-2B.Q4_K_M.gguf");
            if (pick == null) {
                pick = findDownloaded(downloaded, "Hy-MT2-1.8B-Q4_K_M.gguf");
            }
            if (pick == null) {
                pick = smallest(downloaded);
            }
        } else if (tier == 2) {
            pick = findDownloaded(downloaded, "translategemma-4b-it.Q4_K_M.gguf");
            if (pick == null) {
                pick = findDownloaded(downloaded, "MiLMMT-46-4B-v0.1.Q4_K_M.gguf");
            }
            if (pick == null) {
                pick = largest(downloaded);
            }
        } else {
            pick = findDownloaded(downloaded, "Index-Translate-9B.Q4_K_M.gguf");
            if (pick == null) {
                pick = findDownloaded(downloaded, "translategemma-4b-it.Q4_K_M.gguf");
            }
            if (pick == null) {
                pick = largest(downloaded);
            }
        }
        return pick;
    }

    private static GgufModelCatalog.Model smallest(
            List<GgufModelCatalog.Model> models) {
        GgufModelCatalog.Model best = null;
        for (GgufModelCatalog.Model m : models) {
            if (best == null || m.sizeBytes < best.sizeBytes) {
                best = m;
            }
        }
        return best;
    }

    private static GgufModelCatalog.Model largest(
            List<GgufModelCatalog.Model> models) {
        GgufModelCatalog.Model best = null;
        for (GgufModelCatalog.Model m : models) {
            if (best == null || m.sizeBytes > best.sizeBytes) {
                best = m;
            }
        }
        return best;
    }

    /**
     * Applies a scan result: engine + GGUF file when a model is really
     * downloaded. Never switches the engine to GGUF without a downloaded
     * model (or the user's own picked file) — otherwise the Translate
     * screen would say "no model".
     */
    public static void applyRecommendation(Context context, Result r) {
        if (r == null) {
            return;
        }
        if (AppPrefs.ENGINE_GGUF.equals(r.engine)) {
            if (r.recommendedModel != null) {
                File f = new File(new File(context.getFilesDir(), "models"),
                        r.recommendedModel.fileName);
                if (f.exists() && f.length() == r.recommendedModel.sizeBytes) {
                    AppPrefs.prefs(context).edit()
                            .putString(AppPrefs.KEY_ENGINE, AppPrefs.ENGINE_GGUF)
                            .putString(AppPrefs.KEY_GGUF_NAME,
                                    r.recommendedModel.fileName)
                            .putLong(AppPrefs.KEY_GGUF_SIZE,
                                    r.recommendedModel.sizeBytes)
                            .apply();
                    return;
                }
            }
            if (r.customGguf != null && r.customGguf.exists()) {
                // The user already has a .gguf file of their own: keep
                // GGUF and leave the file choice untouched.
                AppPrefs.prefs(context).edit()
                        .putString(AppPrefs.KEY_ENGINE, AppPrefs.ENGINE_GGUF)
                        .apply();
                return;
            }
        }
        AppPrefs.prefs(context).edit()
                .putString(AppPrefs.KEY_ENGINE, AppPrefs.ENGINE_MLKIT)
                .apply();
    }

    /** Plain-language one-line recommendation for a scan result. */
    public static String recommendationText(Context context, Result r) {
        if (r == null) {
            return "";
        }
        if (!r.hasArm64) {
            return context.getString(R.string.scan_rec_no_gguf);
        }
        StringBuilder sb = new StringBuilder();
        if (AppPrefs.ENGINE_GGUF.equals(r.engine) && r.recommendedModel != null) {
            sb.append(context.getString(R.string.scan_rec_gguf_format,
                    r.recommendedModel.displayName));
        } else {
            sb.append(context.getString(R.string.scan_rec_mlkit));
        }
        if (r.recommendDownload != null) {
            if (sb.length() > 0) {
                sb.append(" ");
            }
            if (!r.enoughSpace) {
                sb.append(context.getString(R.string.scan_rec_no_space_format,
                        r.recommendDownload.displayName));
            } else {
                sb.append(context.getString(
                        R.string.scan_rec_download_first_format,
                        r.recommendDownload.displayName));
            }
        }
        return sb.toString();
    }

    /**
     * Whether the phone is hot. ONE documented threshold, used everywhere
     * (Translate screen + pipeline): battery temperature >= 43.0 C, or
     * (API 29+) the system thermal status at MODERATE or worse.
     */
    public static boolean isHot(Context context) {
        try {
            Intent battery = context.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int tenths = battery.getIntExtra(
                        BatteryManager.EXTRA_TEMPERATURE, -1);
                if (tenths >= HOT_BATTERY_TENTHS_C) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                PowerManager pm = (PowerManager) context.getSystemService(
                        Context.POWER_SERVICE);
                if (pm != null && pm.getCurrentThermalStatus()
                        >= PowerManager.THERMAL_STATUS_MODERATE) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * The lightest fully downloaded catalog GGUF model that is smaller
     * than the current model (by file size), or null when there is none.
     * Used by the thermal dialog: "switch to a lighter model".
     */
    public static GgufModelCatalog.Model lowerModelThan(
            Context context, String currentFileName, long currentSizeBytes) {
        GgufModelCatalog.Model best = null;
        File dir = new File(context.getFilesDir(), "models");
        for (GgufModelCatalog.Model m : GgufModelCatalog.MODELS) {
            if (m.sizeBytes >= currentSizeBytes) {
                continue;
            }
            File f = new File(dir, m.fileName);
            if (!f.exists() || f.length() != m.sizeBytes) {
                continue;
            }
            if (best == null || m.sizeBytes < best.sizeBytes) {
                best = m;
            }
        }
        return best;
    }

    public static boolean hasLowerDownloadedModel(
            Context context, String currentFileName, long currentSizeBytes) {
        return lowerModelThan(context, currentFileName, currentSizeBytes) != null;
    }
}
