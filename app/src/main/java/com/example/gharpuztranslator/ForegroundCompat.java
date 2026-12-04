package com.example.gharpuztranslator;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.os.PowerManager;
import android.content.pm.ServiceInfo;
import android.os.Build;

/**
 * v1.0: one place to enter the foreground state with the declared
 * foregroundServiceType (dataSync), as Android 14 expects. Every
 * onStartCommand calls this FIRST, also for starts it then ignores
 * (stop / busy / null intent): a service started with
 * startForegroundService() that never calls startForeground() makes
 * Android 12+ kill the whole app.
 */
public final class ForegroundCompat {

    private ForegroundCompat() {
    }

    private static final java.util.Map<String, PowerManager.WakeLock> LOCKS =
            new java.util.HashMap<>();

    public static void start(Service service, int id, Notification notification) {
        acquire(service);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                service.startForeground(id, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                service.startForeground(id, notification);
            }
        } catch (RuntimeException e) {
            // e.g. ForegroundServiceStartNotAllowedException when the app
            // is in the background on Android 12+: fall back to a plain
            // start so at least no crash happens.
            try {
                service.startForeground(id, notification);
            } catch (RuntimeException ignored) {
                // Nothing more we can do; the job still runs.
            }
        }
    }

    /**
     * Partial wake lock while a job service lives, so long jobs
     * (transcription, burning) keep running with the screen off.
     * Released in the service's onDestroy (and after 8 h at most).
     */
    private static synchronized void acquire(Service service) {
        String key = service.getClass().getName();
        PowerManager.WakeLock lock = LOCKS.get(key);
        if (lock != null && lock.isHeld()) {
            return;
        }
        PowerManager pm = (PowerManager) service.getSystemService(Context.POWER_SERVICE);
        if (pm == null) {
            return;
        }
        try {
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "Gharpuz:" + service.getClass().getSimpleName());
            lock.setReferenceCounted(false);
            lock.acquire(8L * 60 * 60 * 1000);
            LOCKS.put(key, lock);
        } catch (RuntimeException ignored) {
            // Without the lock the job still runs while the screen is on.
        }
    }

    public static synchronized void release(Service service) {
        PowerManager.WakeLock lock = LOCKS.remove(service.getClass().getName());
        if (lock != null && lock.isHeld()) {
            try {
                lock.release();
            } catch (RuntimeException ignored) {
                // ignore
            }
        }
    }

    /** Leaves the foreground state and stops the service. */
    public static void stop(Service service) {
        try {
            service.stopForeground(true);
        } catch (RuntimeException ignored) {
            // ignore
        }
        service.stopSelf();
    }
}
