// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground service running multi-GB system and firmware export/import ({@link SystemBackup})
 * with a partial wake lock and persistent progress notification so Android does not interrupt
 * long transfers when the screen turns off or the user switches apps.
 */
public final class BackupService extends Service {
    private static final String ACTION_RUN = "dev.idroid.panel.backup.RUN";
    private static final String ACTION_CANCEL = "dev.idroid.panel.backup.CANCEL";
    private static final String EXTRA_OP = "op";
    private static final String CHANNEL = "backup";
    private static final int NOTIFICATION = 2;

    private static volatile boolean active;
    private static final AtomicBoolean cancelFlag = new AtomicBoolean(false);

    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;

    static boolean running() { return active; }

    static void startExportSystem(Context c, Uri destFile) {
        startOp(c, SystemBackup.Operation.EXPORT_SYSTEM, destFile, Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }

    static void startImportSystem(Context c, Uri srcFile) {
        startOp(c, SystemBackup.Operation.IMPORT_SYSTEM, srcFile, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static void startExportFirmware(Context c, Uri destTree) {
        startOp(c, SystemBackup.Operation.EXPORT_FIRMWARE, destTree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }

    static void startImportFirmware(Context c, Uri srcTree) {
        startOp(c, SystemBackup.Operation.IMPORT_FIRMWARE, srcTree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private static void startOp(Context c, SystemBackup.Operation op, Uri uri, int grantFlags) {
        Intent i = new Intent(c, BackupService.class)
                .setAction(ACTION_RUN)
                .setData(uri)
                .putExtra(EXTRA_OP, op.name())
                .addFlags(grantFlags);
        c.startService(i);
    }

    static void cancel(Context c) {
        cancelFlag.set(true);
        c.startService(new Intent(c, BackupService.class).setAction(ACTION_CANCEL));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancelFlag.set(true);
            if (!active) stopSelf();
            return START_NOT_STICKY;
        }
        String opName = intent == null ? null : intent.getStringExtra(EXTRA_OP);
        Uri uri = intent == null ? null : intent.getData();
        if (opName == null || uri == null || active) return START_NOT_STICKY;

        SystemBackup.Operation op;
        try { op = SystemBackup.Operation.valueOf(opName); }
        catch (IllegalArgumentException e) { return START_NOT_STICKY; }

        active = true;
        cancelFlag.set(false);
        SystemBackup.status.op = op;
        SystemBackup.status.phase = SystemBackup.Phase.SCANNING;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else
                startForeground(NOTIFICATION, notification());
        } catch (RuntimeException e) {
            Log.w("iDroidBackup", "backup service not let into foreground", e);
        }

        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iDroid:backup");
        wake.acquire();

        new Thread(() -> {
            try {
                switch (op) {
                    case EXPORT_SYSTEM: SystemBackup.exportSystem(this, uri, cancelFlag); break;
                    case IMPORT_SYSTEM: SystemBackup.importSystem(this, uri, cancelFlag); break;
                    case EXPORT_FIRMWARE: SystemBackup.exportFirmware(this, uri, cancelFlag); break;
                    case IMPORT_FIRMWARE: SystemBackup.importFirmware(this, uri, cancelFlag); break;
                }
            } finally {
                main.post(() -> {
                    active = false;
                    if (wake != null && wake.isHeld()) wake.release();
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    getSystemService(NotificationManager.class).cancel(NOTIFICATION);
                    stopSelf();
                });
            }
        }, "idroid-backup").start();
        main.postDelayed(update, 500);
        return START_NOT_STICKY;
    }

    private final Runnable update = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
            main.postDelayed(this, 800);
        }
    };

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.backup_section),
                NotificationManager.IMPORTANCE_LOW));
        SystemBackup.Status s = SystemBackup.status;
        String title = titleFor(s.op);
        int permille = s.totalBytes > 0 ? (int) Math.min(1000, s.doneBytes * 1000 / s.totalBytes) : 0;
        boolean indeterminate = s.phase == SystemBackup.Phase.SCANNING || s.phase == SystemBackup.Phase.VERIFYING
                || s.totalBytes <= 0;
        String text;
        if (s.phase == SystemBackup.Phase.SCANNING) {
            text = getString(R.string.backup_scanning);
        } else if (s.phase == SystemBackup.Phase.VERIFYING) {
            text = getString(R.string.backup_verifying);
        } else if (s.totalBytes > 0) {
            text = Setup.bytes(s.doneBytes) + " / " + Setup.bytes(s.totalBytes) + " (" + (permille / 10) + "%)";
            if (s.speed > 0) text += " · " + Setup.bytes((long) s.speed) + "/s";
        } else {
            text = Setup.bytes(s.doneBytes);
        }

        PendingIntent open = PendingIntent.getActivity(this, 10, new Intent(this, SettingsActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel = PendingIntent.getService(this, 11,
                new Intent(this, BackupService.class).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(1000, permille, indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_launcher_monochrome),
                        getString(android.R.string.cancel), cancel).build())
                .build();
    }

    private String titleFor(SystemBackup.Operation op) {
        if (op == null) return getString(R.string.backup_section);
        switch (op) {
            case EXPORT_SYSTEM: return getString(R.string.backup_export_system);
            case IMPORT_SYSTEM: return getString(R.string.backup_import_system);
            case EXPORT_FIRMWARE: return getString(R.string.backup_export_firmware);
            case IMPORT_FIRMWARE: return getString(R.string.backup_import_firmware);
            default: return getString(R.string.backup_section);
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
