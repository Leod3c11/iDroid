// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shares photos, videos, and files seamlessly between the iOS guest and Android internal storage.
 *
 * <ul>
 *   <li><b>iOS Photos &amp; Videos &rarr; Android Gallery:</b> watches {@code root/private/var/mobile/Media/DCIM/}
 *       and saves every finished photo, screenshot, and video straight into Android's
 *       {@code DCIM/iDroid} album via {@link MediaStore} (no storage permissions needed on Android 10+).</li>
 *   <li><b>Shared Folder (Android &harr; iOS Files):</b> bidirectionally syncs a user-chosen Android
 *       folder (via SAF persistent tree URI) with iOS's {@code Files -> On My iPhone -> Android}
 *       directory ({@code group.com.apple.FileProvider.LocalStorage/File Provider Storage/Android},
 *       or {@code Media/AndroidShared} before Files initializes).</li>
 *   <li><b>One-tap send Android &rarr; iOS:</b> copies picked Android photos/files straight into the
 *       iOS shared folder.</li>
 * </ul>
 */
final class SharedStorage {
    private static final String TAG = "iDroidShare";
    private static final String PREFS = "shared_storage";
    private static final String KEY_PHOTO_SYNC = "photo_sync_enabled";
    private static final String KEY_CONVERT_HEIC = "convert_heic_to_jpg";
    private static final String KEY_FOLDER_URI = "shared_folder_uri";
    private static final String KEY_FOLDER_NAME = "shared_folder_name";
    private static final String KEY_SYNCED_MEDIA = "synced_media_keys";
    private static final String KEY_FOLDER_STATE = "folder_sync_state";
    private static final String KEY_MEDIA_COUNT = "synced_media_count";
    private static final String KEY_FILE_COUNT = "synced_file_count";

    private static final String ALBUM_SUBDIR = "iDroid";
    private static final String IOS_SHARED_NAME = "Android";
    private static final String FILE_PROVIDER_ID = "group.com.apple.FileProvider.LocalStorage";
    private static final long STABLE_AGE_MS = 1500;
    private static final long POLL_INTERVAL_MS = 5000;
    private static final long MTIME_SLOP_MS = 2000;
    private static final int MAX_FOLDER_DEPTH = 4;
    private static final int IO_BUF = 256 * 1024;

    private static final Object LOCK = new Object();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static Thread watcher;
    private static volatile boolean watcherActive;

    private SharedStorage() { }

    static final class SyncResult {
        int mediaExported;
        int filesToAndroid;
        int filesToIos;
        String error;

        int total() { return mediaExported + filesToAndroid + filesToIos; }
    }

    // ---- settings ----

    static boolean isPhotoSyncEnabled(Context c) {
        return prefs(c).getBoolean(KEY_PHOTO_SYNC, true);
    }

    static void setPhotoSyncEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_PHOTO_SYNC, enabled).apply();
    }

    static boolean isConvertHeicEnabled(Context c) {
        return prefs(c).getBoolean(KEY_CONVERT_HEIC, false);
    }

    static void setConvertHeicEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_CONVERT_HEIC, enabled).apply();
    }

    static Uri sharedFolderUri(Context c) {
        String s = prefs(c).getString(KEY_FOLDER_URI, null);
        return s == null || s.isEmpty() ? null : Uri.parse(s);
    }

    static String sharedFolderName(Context c) {
        return prefs(c).getString(KEY_FOLDER_NAME, null);
    }

    static int syncedMediaCount(Context c) {
        return prefs(c).getInt(KEY_MEDIA_COUNT, 0);
    }

    static int syncedFileCount(Context c) {
        return prefs(c).getInt(KEY_FILE_COUNT, 0);
    }

    static void setSharedFolder(Context c, Uri treeUri) {
        ContentResolver cr = c.getContentResolver();
        try {
            cr.takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "Cannot persist folder permission", e);
        }
        String label = resolveTreeDisplayName(c, treeUri);
        prefs(c).edit()
                .putString(KEY_FOLDER_URI, treeUri.toString())
                .putString(KEY_FOLDER_NAME, label)
                .remove(KEY_FOLDER_STATE)
                .apply();
        syncNowAsync(c, true);
    }

    static void clearSharedFolder(Context c) {
        Uri prev = sharedFolderUri(c);
        if (prev != null) {
            try {
                c.getContentResolver().releasePersistableUriPermission(prev,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) { }
        }
        prefs(c).edit()
                .remove(KEY_FOLDER_URI)
                .remove(KEY_FOLDER_NAME)
                .remove(KEY_FOLDER_STATE)
                .apply();
    }

    // ---- lifecycle ----

    /** Starts lightweight periodic sync while iOS is active in the foreground. */
    static void start(Context context) {
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            watcherActive = true;
            if (watcher != null && watcher.isAlive()) return;
            Thread t = new Thread(() -> watchLoop(app), "shared-storage-sync");
            t.setDaemon(true);
            watcher = t;
            t.start();
        }
    }

    /** Stops periodic watching and performs one quick sync flush so newly captured photos appear right away. */
    static void pause(Context context) {
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            watcherActive = false;
            if (watcher != null) watcher.interrupt();
        }
        if (Device.current(app).ios() && (isPhotoSyncEnabled(app) || sharedFolderUri(app) != null)) {
            WORKER.execute(() -> syncOnce(app, true));
        }
    }

    /** Ensures the iOS shared folder exists on boot (called from GuestFiles.install). */
    static void ensureIosSharedFolder(File root) {
        File dir = resolveIosSharedDir(root);
        if (dir != null && !dir.isDirectory()) {
            if (dir.mkdirs()) {
                try { Os.chmod(dir.getPath(), 0755); } catch (ErrnoException ignored) { }
            }
        }
    }

    /** Triggers an immediate sync pass and optionally reports the result via Toast. */
    static void syncNowAsync(Context context, boolean notifyResult) {
        final Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            SyncResult r = syncOnce(app, false);
            if (!notifyResult) return;
            if (r.error != null) {
                toast(app, app.getString(R.string.shared_sync_failed, r.error));
            } else if (r.total() == 0) {
                toast(app, app.getString(R.string.shared_sync_up_to_date));
            } else {
                toast(app, app.getString(R.string.shared_sync_done,
                        r.mediaExported, r.filesToAndroid + r.filesToIos));
            }
        });
    }

    /** Copies user-picked Android files/photos straight into iOS Files -> On My iPhone -> Android. */
    static void importFilesToIos(Context context, List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        final Context app = context.getApplicationContext();
        final List<Uri> copy = new ArrayList<>(uris);
        WORKER.execute(() -> {
            File root = new File(Kernel.home(app), "root");
            if (!new File(root, "sbin/launchd").exists()) {
                toast(app, app.getString(R.string.ipa_no_ios));
                return;
            }
            File dstDir = resolveIosSharedDir(root);
            if (dstDir == null || (!dstDir.isDirectory() && !dstDir.mkdirs())) {
                toast(app, app.getString(R.string.shared_import_failed));
                return;
            }
            ContentResolver cr = app.getContentResolver();
            byte[] buf = new byte[IO_BUF];
            int copied = 0;
            for (Uri uri : copy) {
                String rawName = queryDisplayName(cr, uri);
                String name = sanitizeFileName(rawName != null ? rawName : ("file_" + System.currentTimeMillis()));
                File dst = uniqueFile(dstDir, name);
                File tmp = new File(dst.getPath() + ".idroidtmp");
                try (InputStream in = cr.openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) continue;
                    copyStream(in, out, buf);
                } catch (IOException | RuntimeException e) {
                    tmp.delete();
                    Log.w(TAG, "Cannot import " + uri, e);
                    continue;
                }
                if (tmp.renameTo(dst)) {
                    try { Os.chmod(dst.getPath(), 0644); } catch (ErrnoException ignored) { }
                    copied++;
                } else {
                    tmp.delete();
                }
            }
            if (copied > 0) {
                prefs(app).edit().putInt(KEY_FILE_COUNT, syncedFileCount(app) + copied).apply();
                toast(app, app.getString(R.string.shared_import_done, copied));
            } else {
                toast(app, app.getString(R.string.shared_import_failed));
            }
        });
    }

    private static void watchLoop(Context app) {
        while (watcherActive) {
            if (Device.current(app).ios() && (isPhotoSyncEnabled(app) || sharedFolderUri(app) != null)) {
                try {
                    syncOnce(app, true);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Background shared storage sync error", e);
                }
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                if (!watcherActive) break;
            }
        }
    }

    private static synchronized SyncResult syncOnce(Context app, boolean notifyNewMedia) {
        SyncResult result = new SyncResult();
        if (!Device.current(app).ios()) return result;
        File root = new File(Kernel.home(app), "root");
        if (!new File(root, "sbin/launchd").exists()) return result;

        if (isPhotoSyncEnabled(app)) {
            try {
                result.mediaExported = syncIosMediaToGallery(app, root);
            } catch (RuntimeException e) {
                Log.w(TAG, "iOS media sync failed", e);
                result.error = e.getMessage();
            }
        }
        Uri folderUri = sharedFolderUri(app);
        if (folderUri != null) {
            try {
                syncSharedFolder(app, root, folderUri, result);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Shared folder sync failed", e);
                if (result.error == null) result.error = e.getMessage();
            }
        }
        if (result.mediaExported > 0) {
            prefs(app).edit().putInt(KEY_MEDIA_COUNT, syncedMediaCount(app) + result.mediaExported).apply();
            if (notifyNewMedia) {
                toast(app, app.getString(R.string.shared_media_saved_toast, result.mediaExported));
            }
        }
        int filesMoved = result.filesToAndroid + result.filesToIos;
        if (filesMoved > 0) {
            prefs(app).edit().putInt(KEY_FILE_COUNT, syncedFileCount(app) + filesMoved).apply();
        }
        return result;
    }

    // ---- iOS DCIM -> Android MediaStore Gallery ----

    private static int syncIosMediaToGallery(Context app, File root) {
        File dcim = new File(root, "private/var/mobile/Media/DCIM");
        if (!dcim.isDirectory()) return 0;

        List<File> mediaFiles = new ArrayList<>();
        collectMediaFiles(dcim, mediaFiles, 0);
        if (mediaFiles.isEmpty()) return 0;

        SharedPreferences p = prefs(app);
        Set<String> synced = new HashSet<>(p.getStringSet(KEY_SYNCED_MEDIA, Collections.emptySet()));
        boolean convertHeic = isConvertHeicEnabled(app);
        long now = System.currentTimeMillis();
        int exported = 0;

        String dcimPrefix = dcim.getPath() + File.separator;
        for (File f : mediaFiles) {
            long size = f.length();
            long mtime = f.lastModified();
            if (size <= 0 || (now - mtime) < STABLE_AGE_MS) continue;
            String rel = f.getPath().startsWith(dcimPrefix) ? f.getPath().substring(dcimPrefix.length()) : f.getName();
            String key = mediaLedgerKey(rel, size, mtime);
            if (synced.contains(key)) continue;

            if (exportOneMediaToGallery(app, f, convertHeic)) {
                synced.add(key);
                exported++;
            }
        }
        if (exported > 0) {
            p.edit().putStringSet(KEY_SYNCED_MEDIA, synced).apply();
        }
        return exported;
    }

    private static void collectMediaFiles(File dir, List<File> out, int depth) {
        if (depth > 4 || dir == null || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName();
            if (name.startsWith(".") || "Thumbnails".equalsIgnoreCase(name)) continue;
            if (isSymlink(child)) continue;
            if (child.isDirectory()) {
                collectMediaFiles(child, out, depth + 1);
            } else if (child.isFile() && isSupportedMediaFile(name)) {
                out.add(child);
            }
        }
    }

    private static boolean exportOneMediaToGallery(Context app, File src, boolean convertHeic) {
        String name = src.getName();
        String lower = name.toLowerCase(Locale.ROOT);
        boolean isVideo = isVideoExt(lower);
        boolean doHeicToJpg = convertHeic && !isVideo && (lower.endsWith(".heic") || lower.endsWith(".heif"));

        byte[] convertedJpeg = null;
        if (doHeicToJpg) {
            convertedJpeg = transcodeToJpeg(src);
            if (convertedJpeg != null) {
                int dot = name.lastIndexOf('.');
                name = (dot > 0 ? name.substring(0, dot) : name) + ".jpg";
            }
        }
        String mime = convertedJpeg != null ? "image/jpeg" : mimeTypeForName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            return insertMediaStoreApi29(app, src, name, mime, isVideo, convertedJpeg);
        }
        return exportMediaLegacy(app, src, name, mime, convertedJpeg);
    }

    private static boolean insertMediaStoreApi29(Context app, File src, String displayName,
                                                 String mime, boolean isVideo, byte[] convertedJpeg) {
        ContentResolver cr = app.getContentResolver();
        Uri collection = isVideo
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/" + ALBUM_SUBDIR);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        long taken = src.lastModified();
        if (taken > 0) {
            values.put(MediaStore.MediaColumns.DATE_ADDED, taken / 1000L);
            values.put(MediaStore.MediaColumns.DATE_MODIFIED, taken / 1000L);
        }

        Uri inserted = null;
        try {
            inserted = cr.insert(collection, values);
            if (inserted == null) return false;
            try (OutputStream out = cr.openOutputStream(inserted, "w")) {
                if (out == null) throw new IOException("Cannot open MediaStore stream");
                if (convertedJpeg != null) {
                    out.write(convertedJpeg);
                } else {
                    try (InputStream in = new FileInputStream(src)) {
                        copyStream(in, out, new byte[IO_BUF]);
                    }
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(inserted, done, null, null);
            Log.i(TAG, "Saved iOS media to Android Gallery: DCIM/" + ALBUM_SUBDIR + "/" + displayName);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed saving " + displayName + " to MediaStore", e);
            if (inserted != null) {
                try { cr.delete(inserted, null, null); } catch (RuntimeException ignored) { }
            }
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean exportMediaLegacy(Context app, File src, String displayName,
                                             String mime, byte[] convertedJpeg) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), ALBUM_SUBDIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            File ext = app.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
            if (ext == null) return false;
            dir = new File(ext, ALBUM_SUBDIR);
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
        }
        File dst = uniqueFile(dir, displayName);
        try (OutputStream out = new FileOutputStream(dst)) {
            if (convertedJpeg != null) {
                out.write(convertedJpeg);
            } else {
                try (InputStream in = new FileInputStream(src)) {
                    copyStream(in, out, new byte[IO_BUF]);
                }
            }
            MediaScannerConnection.scanFile(app, new String[] {dst.getPath()}, new String[] {mime}, null);
            return true;
        } catch (IOException e) {
            dst.delete();
            Log.w(TAG, "Legacy media export failed for " + displayName, e);
            return false;
        }
    }

    private static byte[] transcodeToJpeg(File src) {
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeFile(src.getPath());
            if (bmp == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)) return null;
            return out.toByteArray();
        } catch (OutOfMemoryError | RuntimeException e) {
            Log.w(TAG, "Cannot transcode HEIC " + src.getName() + ", keeping original", e);
            return null;
        } finally {
            if (bmp != null) bmp.recycle();
        }
    }

    // ---- Bidirectional Shared Folder Sync (Android SAF <-> iOS Files/Android) ----

    private static final class DocEntry {
        final String docId;
        final String name;
        final Uri uri;
        final boolean dir;
        final long size;
        final long mtime;

        DocEntry(String docId, String name, Uri uri, boolean dir, long size, long mtime) {
            this.docId = docId;
            this.name = name;
            this.uri = uri;
            this.dir = dir;
            this.size = size;
            this.mtime = mtime;
        }
    }

    private static void syncSharedFolder(Context app, File root, Uri treeUri, SyncResult result) throws IOException {
        File iosDir = resolveIosSharedDir(root);
        if (iosDir == null || (!iosDir.isDirectory() && !iosDir.mkdirs())) {
            throw new IOException("Cannot prepare iOS shared folder");
        }
        ContentResolver cr = app.getContentResolver();
        String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        JSONObject state = loadFolderState(app);
        byte[] buf = new byte[IO_BUF];
        boolean[] dirty = {false};

        syncDirRecursive(cr, treeUri, rootDocId, iosDir, "", 0, state, buf, result, dirty);
        if (dirty[0]) saveFolderState(app, state);
    }

    private static void syncDirRecursive(ContentResolver cr, Uri treeUri, String parentDocId,
                                         File iosDir, String relPrefix, int depth,
                                         JSONObject state, byte[] buf,
                                         SyncResult result, boolean[] dirty) throws IOException {
        if (depth > MAX_FOLDER_DEPTH) return;
        Map<String, DocEntry> androidChildren = listDocChildren(cr, treeUri, parentDocId);
        Map<String, File> iosChildren = new HashMap<>();
        File[] localList = iosDir.listFiles();
        if (localList != null) {
            for (File f : localList) {
                String n = f.getName();
                if (shouldIgnoreSharedName(n) || isSymlink(f)) continue;
                iosChildren.put(n, f);
            }
        }

        Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        long now = System.currentTimeMillis();

        // 1. Android -> iOS (new or newer files & folders)
        for (DocEntry doc : androidChildren.values()) {
            if (shouldIgnoreSharedName(doc.name)) continue;
            String safeName = sanitizeFileName(doc.name);
            if (!safeName.equals(doc.name)) continue;
            String relKey = relPrefix.isEmpty() ? safeName : (relPrefix + "/" + safeName);
            File iosFile = iosChildren.get(safeName);

            if (doc.dir) {
                File subDir = new File(iosDir, safeName);
                if (!subDir.exists()) {
                    if (!subDir.mkdirs()) continue;
                    try { Os.chmod(subDir.getPath(), 0755); } catch (ErrnoException ignored) { }
                }
                if (subDir.isDirectory()) {
                    syncDirRecursive(cr, treeUri, doc.docId, subDir, relKey, depth + 1, state, buf, result, dirty);
                }
                continue;
            }

            if (iosFile == null) {
                if (copyDocToIos(cr, doc, new File(iosDir, safeName), buf)) {
                    File created = new File(iosDir, safeName);
                    recordSyncState(state, relKey, doc.mtime, created.lastModified(), created.length());
                    result.filesToIos++;
                    dirty[0] = true;
                }
            } else if (iosFile.isFile()) {
                if (shouldSyncAndroidToIos(state, relKey, doc, iosFile)) {
                    if (copyDocToIos(cr, doc, iosFile, buf)) {
                        recordSyncState(state, relKey, doc.mtime, iosFile.lastModified(), iosFile.length());
                        result.filesToIos++;
                        dirty[0] = true;
                    }
                } else if (shouldSyncIosToAndroid(state, relKey, doc, iosFile, now)) {
                    if (overwriteDocFromIos(cr, parentDocUri, doc, iosFile, buf)) {
                        long newAndroidTime = queryDocMtime(cr, doc.uri, System.currentTimeMillis());
                        recordSyncState(state, relKey, newAndroidTime, iosFile.lastModified(), iosFile.length());
                        result.filesToAndroid++;
                        dirty[0] = true;
                    }
                }
            }
        }

        // 2. iOS -> Android (files & folders that exist only on iOS)
        for (File iosFile : iosChildren.values()) {
            String name = iosFile.getName();
            if (androidChildren.containsKey(name)) continue;
            String relKey = relPrefix.isEmpty() ? name : (relPrefix + "/" + name);

            if (iosFile.isDirectory()) {
                Uri createdDir = null;
                try {
                    createdDir = DocumentsContract.createDocument(cr, parentDocUri,
                            DocumentsContract.Document.MIME_TYPE_DIR, name);
                } catch (Exception e) {
                    Log.w(TAG, "Cannot create Android dir " + name, e);
                }
                if (createdDir != null) {
                    String newDocId = DocumentsContract.getDocumentId(createdDir);
                    syncDirRecursive(cr, treeUri, newDocId, iosFile, relKey, depth + 1, state, buf, result, dirty);
                }
                continue;
            }

            if (!iosFile.isFile() || iosFile.length() == 0 || (now - iosFile.lastModified()) < STABLE_AGE_MS) continue;
            Uri created = createDocFromIos(cr, parentDocUri, iosFile, buf);
            if (created != null) {
                long newAndroidTime = queryDocMtime(cr, created, System.currentTimeMillis());
                recordSyncState(state, relKey, newAndroidTime, iosFile.lastModified(), iosFile.length());
                result.filesToAndroid++;
                dirty[0] = true;
            }
        }
    }

    private static boolean shouldSyncAndroidToIos(JSONObject state, String relKey, DocEntry doc, File iosFile) {
        JSONObject prev = state.optJSONObject(relKey);
        if (prev != null) {
            long prevA = prev.optLong("a", -1);
            long prevI = prev.optLong("i", -1);
            long prevS = prev.optLong("s", -1);
            boolean aChanged = (doc.mtime > 0 && prevA > 0 && Math.abs(doc.mtime - prevA) > MTIME_SLOP_MS)
                    || (doc.size >= 0 && doc.size != prevS);
            boolean iChanged = Math.abs(iosFile.lastModified() - prevI) > MTIME_SLOP_MS
                    || iosFile.length() != prevS;
            if (!aChanged) return false;
            if (!iChanged) return true;
        }
        return doc.size != iosFile.length() && doc.mtime > iosFile.lastModified() + MTIME_SLOP_MS;
    }

    private static boolean shouldSyncIosToAndroid(JSONObject state, String relKey, DocEntry doc, File iosFile, long now) {
        if ((now - iosFile.lastModified()) < STABLE_AGE_MS) return false;
        JSONObject prev = state.optJSONObject(relKey);
        if (prev != null) {
            long prevI = prev.optLong("i", -1);
            long prevS = prev.optLong("s", -1);
            boolean iChanged = Math.abs(iosFile.lastModified() - prevI) > MTIME_SLOP_MS
                    || iosFile.length() != prevS;
            if (!iChanged) return false;
            return true;
        }
        return iosFile.length() != doc.size && iosFile.lastModified() > doc.mtime + MTIME_SLOP_MS;
    }

    private static boolean copyDocToIos(ContentResolver cr, DocEntry doc, File dst, byte[] buf) {
        File tmp = new File(dst.getPath() + ".idroidtmp");
        try (InputStream in = cr.openInputStream(doc.uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) return false;
            copyStream(in, out, buf);
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            Log.w(TAG, "Copy Android -> iOS failed for " + doc.name, e);
            return false;
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            return false;
        }
        try { Os.chmod(dst.getPath(), 0644); } catch (ErrnoException ignored) { }
        return true;
    }

    private static Uri createDocFromIos(ContentResolver cr, Uri parentDocUri, File src, byte[] buf) {
        Uri dst = null;
        try {
            dst = DocumentsContract.createDocument(cr, parentDocUri, mimeTypeForName(src.getName()), src.getName());
            if (dst == null) return null;
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = cr.openOutputStream(dst, "wt")) {
                if (out == null) throw new IOException("Cannot open destination stream");
                copyStream(in, out, buf);
            }
            return dst;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Copy iOS -> Android failed for " + src.getName(), e);
            if (dst != null) {
                try { DocumentsContract.deleteDocument(cr, dst); } catch (Exception ignored) { }
            }
            return null;
        }
    }

    private static boolean overwriteDocFromIos(ContentResolver cr, Uri parentDocUri, DocEntry doc, File src, byte[] buf) {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = cr.openOutputStream(doc.uri, "wt")) {
            if (out == null) return false;
            copyStream(in, out, buf);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Overwrite iOS -> Android failed for " + src.getName(), e);
            return false;
        }
    }

    // ---- iOS Files container resolution ----

    /**
     * Resolves the {@code Android} folder inside iOS's local FileProvider container
     * ({@code Files -> On My iPhone -> Android}), falling back to {@code Media/AndroidShared}
     * before the Files app creates its container.
     */
    static File resolveIosSharedDir(File root) {
        if (root == null) return null;
        File appGroups = new File(root, "private/var/mobile/Containers/Shared/AppGroup");
        File[] groups = appGroups.listFiles();
        if (groups != null) {
            for (File g : groups) {
                if (!g.isDirectory()) continue;
                File meta = new File(g, ".com.apple.mobile_container_manager.metadata.plist");
                if (!meta.isFile()) continue;
                String text = readSmallAscii(meta);
                if (text != null && text.contains(FILE_PROVIDER_ID)) {
                    File storage = new File(g, "File Provider Storage");
                    if (storage.isDirectory() || storage.mkdirs()) {
                        return new File(storage, IOS_SHARED_NAME);
                    }
                }
            }
        }
        return new File(root, "private/var/mobile/Media/AndroidShared");
    }

    // ---- helpers ----

    static String mediaLedgerKey(String relPath, long size, long mtime) {
        return relPath + "|" + size + "|" + (mtime / 1000L);
    }

    static boolean isSupportedMediaFile(String name) {
        String l = name.toLowerCase(Locale.ROOT);
        return isImageExt(l) || isVideoExt(l);
    }

    static boolean isImageExt(String lowerName) {
        return lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
                || lowerName.endsWith(".png") || lowerName.endsWith(".heic")
                || lowerName.endsWith(".heif") || lowerName.endsWith(".webp")
                || lowerName.endsWith(".gif") || lowerName.endsWith(".dng");
    }

    static boolean isVideoExt(String lowerName) {
        return lowerName.endsWith(".mov") || lowerName.endsWith(".mp4")
                || lowerName.endsWith(".m4v") || lowerName.endsWith(".3gp");
    }

    static String mimeTypeForName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".heic")) return "image/heic";
        if (lower.endsWith(".heif")) return "image/heif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".dng")) return "image/x-adobe-dng";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".3gp")) return "video/3gpp";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain";
        int dot = lower.lastIndexOf('.');
        if (dot > 0 && dot + 1 < lower.length()) {
            String fromMap = MimeTypeMap.getSingleton().getMimeTypeFromExtension(lower.substring(dot + 1));
            if (fromMap != null && !fromMap.isEmpty()) return fromMap;
        }
        return "application/octet-stream";
    }

    static String sanitizeFileName(String raw) {
        if (raw == null) return "file";
        String name = raw.replace('/', '_').replace('\\', '_').replace('\0', '_').trim();
        while (name.startsWith(".")) name = name.substring(1);
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) return "file";
        return name;
    }

    private static boolean shouldIgnoreSharedName(String name) {
        return name == null || name.isEmpty() || name.startsWith(".")
                || name.endsWith(".idroidtmp") || name.endsWith(".part")
                || "Thumbs.db".equalsIgnoreCase(name);
    }

    private static File uniqueFile(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            candidate = new File(dir, stem + " (" + i + ")" + ext);
            if (!candidate.exists()) return candidate;
        }
        return new File(dir, stem + "_" + System.currentTimeMillis() + ext);
    }

    private static Map<String, DocEntry> listDocChildren(ContentResolver cr, Uri treeUri, String parentDocId) {
        Map<String, DocEntry> out = new HashMap<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        try (Cursor cur = cr.query(childrenUri, cols, null, null, null)) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                String docId = cur.getString(0);
                String name = cur.getString(1);
                String mime = cur.getString(2);
                long size = cur.isNull(3) ? -1 : cur.getLong(3);
                long mtime = cur.isNull(4) ? 0 : cur.getLong(4);
                if (docId == null || name == null) continue;
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                out.put(name, new DocEntry(docId, name, docUri, isDir, size, mtime));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot list SAF children", e);
        }
        return out;
    }

    private static long queryDocMtime(ContentResolver cr, Uri docUri, long fallback) {
        try (Cursor cur = cr.query(docUri, new String[] {DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getLong(0);
        } catch (RuntimeException ignored) { }
        return fallback;
    }

    private static String queryDisplayName(ContentResolver cr, Uri uri) {
        try (Cursor cur = cr.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getString(0);
        } catch (RuntimeException ignored) { }
        return null;
    }

    private static String resolveTreeDisplayName(Context c, Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            try (Cursor cur = c.getContentResolver().query(docUri,
                    new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cur != null && cur.moveToFirst() && !cur.isNull(0)) {
                    String n = cur.getString(0);
                    if (n != null && !n.trim().isEmpty()) return n.trim();
                }
            }
            if (docId != null) {
                int colon = docId.indexOf(':');
                if (colon >= 0 && colon + 1 < docId.length()) return docId.substring(colon + 1);
                return docId;
            }
        } catch (RuntimeException ignored) { }
        return treeUri.getLastPathSegment();
    }

    private static JSONObject loadFolderState(Context c) {
        String raw = prefs(c).getString(KEY_FOLDER_STATE, null);
        if (raw == null || raw.isEmpty()) return new JSONObject();
        try { return new JSONObject(raw); }
        catch (JSONException e) { return new JSONObject(); }
    }

    private static void saveFolderState(Context c, JSONObject state) {
        prefs(c).edit().putString(KEY_FOLDER_STATE, state.toString()).apply();
    }

    private static void recordSyncState(JSONObject state, String key, long androidMtime, long iosMtime, long size) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("a", androidMtime);
            obj.put("i", iosMtime);
            obj.put("s", size);
            state.put(key, obj);
        } catch (JSONException ignored) { }
    }

    private static String readSmallAscii(File f) {
        if (f.length() > 32768) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isSymlink(File f) {
        try {
            return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
        } catch (ErrnoException e) {
            return false;
        }
    }

    private static void copyStream(InputStream in, OutputStream out, byte[] buf) throws IOException {
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void toast(Context c, String msg) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, msg, Toast.LENGTH_LONG).show());
    }
}
