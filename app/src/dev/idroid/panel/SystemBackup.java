// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exports and imports the prepared iOS system ({@code files/root/} as a streaming POSIX PAX tar
 * archive preserving symlinks and permissions) and the downloaded Apple firmware members
 * ({@code files/firmware/} to/from a Storage Access Framework folder) so the user never has to
 * re-download 11+ GB of firmware.
 */
final class SystemBackup {
    private static final String TAG = "iDroidBackup";
    private static final String MANIFEST = "idroid-backup.json";
    private static final String FIRMWARE_META = "idroid-firmware.json";
    private static final int IO_BUFFER = 1 << 20; // 1 MiB sequential buffer

    enum Operation { EXPORT_SYSTEM, IMPORT_SYSTEM, EXPORT_FIRMWARE, IMPORT_FIRMWARE }
    enum Phase { IDLE, SCANNING, RUNNING, VERIFYING, DONE, FAILED, CANCELLED }

    static final class Status {
        volatile Operation op;
        volatile Phase phase = Phase.IDLE;
        volatile long doneBytes;
        volatile long totalBytes;
        volatile int doneItems;
        volatile int totalItems;
        volatile double speed;
        volatile String detail;
        volatile String error;
    }

    static final Status status = new Status();

    private SystemBackup() { }

    static String defaultSystemArchiveName(Context c) {
        Device d = Device.current(c);
        String model = d.model.replace(',', '_');
        return "iDroid-" + model + "-" + d.version + "-" + d.build + ".tar";
    }

    private static void resetStatus(Operation op) {
        status.op = op;
        status.phase = Phase.SCANNING;
        status.doneBytes = 0;
        status.totalBytes = 0;
        status.doneItems = 0;
        status.totalItems = 0;
        status.speed = 0;
        status.detail = null;
        status.error = null;
    }

    static boolean exportSystem(Context c, Uri destFileUri, AtomicBoolean cancelled) {
        resetStatus(Operation.EXPORT_SYSTEM);
        Device device = Device.current(c);
        File home = Kernel.home(c);
        File root = new File(home, "root");
        if (!new File(root, "sbin/launchd").exists()) {
            status.error = c.getString(R.string.backup_no_system);
            status.phase = Phase.FAILED;
            return false;
        }
        try {
            // Stop iOS cleanly so SQLite / LaunchServices / Data files are consistent on disk.
            Kernel.shutdown(c);
            List<FileEntry> entries = new ArrayList<>();
            long[] totalBytes = new long[] {0L};
            scanRoot(root, "root", entries, totalBytes, cancelled);
            checkCancelled(cancelled);

            status.totalItems = entries.size();
            status.totalBytes = totalBytes[0];
            status.phase = Phase.RUNNING;

            JSONObject manifest = new JSONObject();
            manifest.put("format", 1);
            manifest.put("kind", "system");
            manifest.put("model", device.model);
            manifest.put("system", device.system);
            manifest.put("version", device.version);
            manifest.put("build", device.build);
            manifest.put("files", entries.size());
            manifest.put("bytes", totalBytes[0]);
            byte[] manifestBytes = manifest.toString(2).getBytes(StandardCharsets.UTF_8);

            try (OutputStream rawOut = c.getContentResolver().openOutputStream(destFileUri, "wt")) {
                if (rawOut == null) throw new IOException("Cannot open destination file for writing");
                try (BufferedOutputStream out = new BufferedOutputStream(rawOut, IO_BUFFER)) {
                    TarWriter tar = new TarWriter(out);
                    tar.writeBytesEntry(MANIFEST, manifestBytes, 0644, System.currentTimeMillis() / 1000L);
                    byte[] buf = new byte[IO_BUFFER];
                    SpeedMeter meter = new SpeedMeter();
                    for (FileEntry e : entries) {
                        checkCancelled(cancelled);
                        status.detail = e.relPath;
                        if (e.type == TarEntry.TYPE_DIR) {
                            tar.writeDirEntry(e.relPath, e.mode, e.mtime);
                        } else if (e.type == TarEntry.TYPE_SYMLINK) {
                            tar.writeSymlinkEntry(e.relPath, e.linkTarget, e.mode, e.mtime);
                        } else {
                            tar.writeFileEntry(e.relPath, e.file, e.size, e.mode, e.mtime, buf, n -> {
                                status.doneBytes += n;
                                status.speed = meter.add(n);
                            }, cancelled);
                        }
                        status.doneItems++;
                    }
                    tar.finish();
                    out.flush();
                }
            }
            status.phase = Phase.DONE;
            Log.i(TAG, "Exported system backup: " + entries.size() + " entries, " + status.doneBytes + " bytes");
            return true;
        } catch (CancelledException e) {
            status.phase = Phase.CANCELLED;
            try { DocumentsContract.deleteDocument(c.getContentResolver(), destFileUri); } catch (Exception ignored) { }
            return false;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.e(TAG, "Export system failed", e);
            status.error = e.getMessage() != null ? e.getMessage() : e.toString();
            status.phase = Phase.FAILED;
            return false;
        }
    }

    static boolean importSystem(Context c, Uri srcFileUri, AtomicBoolean cancelled) {
        resetStatus(Operation.IMPORT_SYSTEM);
        Device device = Device.current(c);
        File home = Kernel.home(c);
        File root = new File(home, "root");
        File staging = new File(home, "root.import");
        File old = new File(home, "root.old");
        try {
            Kernel.shutdown(c);
            deleteTree(staging);
            if (!staging.mkdirs()) throw new IOException("Cannot create staging directory " + staging);

            long srcSize = queryUriSize(c, srcFileUri);
            if (srcSize > 0) status.totalBytes = srcSize;
            status.phase = Phase.RUNNING;

            boolean sawManifest = false;
            boolean checkedSpace = false;
            List<DirMode> dirModes = new ArrayList<>();
            byte[] buf = new byte[IO_BUFFER];
            SpeedMeter meter = new SpeedMeter();

            try (InputStream rawIn = c.getContentResolver().openInputStream(srcFileUri)) {
                if (rawIn == null) throw new IOException("Cannot open backup file");
                try (BufferedInputStream in = new BufferedInputStream(rawIn, IO_BUFFER)) {
                    TarReader tar = new TarReader(in);
                    TarEntry entry;
                    while ((entry = tar.nextEntry()) != null) {
                        checkCancelled(cancelled);
                        String path = entry.name;
                        while (path.startsWith("./")) path = path.substring(2);
                        if (MANIFEST.equals(path) && entry.type == TarEntry.TYPE_FILE) {
                            byte[] raw = tar.readEntryBytes(entry, 256 * 1024);
                            JSONObject m = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                            String kind = m.optString("kind", "");
                            String model = m.optString("model", "");
                            if (!"system".equals(kind)) {
                                throw new IOException("Not an iDroid system backup (kind=" + kind + ")");
                            }
                            if (!model.isEmpty() && !device.model.equals(model)) {
                                throw new IOException(c.getString(R.string.backup_wrong_device, model, device.model));
                            }
                            long mBytes = m.optLong("bytes", 0);
                            int mFiles = m.optInt("files", 0);
                            if (mBytes > 0) {
                                status.totalBytes = mBytes;
                                long free = Setup.freeStorage(c);
                                if (free < mBytes + (256L << 20)) {
                                    throw new IOException(c.getString(R.string.ipa_no_space,
                                            Setup.bytes(mBytes), Setup.bytes(free)));
                                }
                                checkedSpace = true;
                            }
                            if (mFiles > 0) status.totalItems = mFiles;
                            sawManifest = true;
                            continue;
                        }
                        if (!checkedSpace && srcSize > 0) {
                            checkedSpace = true;
                            long free = Setup.freeStorage(c);
                            if (free < srcSize) {
                                throw new IOException(c.getString(R.string.ipa_no_space,
                                        Setup.bytes(srcSize), Setup.bytes(free)));
                            }
                        }
                        if (!path.equals("root") && !path.startsWith("root/")) {
                            tar.skipEntry(entry, buf);
                            continue;
                        }
                        String sub = path.equals("root") ? "" : path.substring(5);
                        if (!isSafeRelativePath(sub)) {
                            throw new IOException("Unsafe path in backup archive: " + path);
                        }
                        File dst = sub.isEmpty() ? staging : new File(staging, sub);
                        status.detail = path;
                        if (entry.type == TarEntry.TYPE_DIR) {
                            if (!dst.exists() && !dst.mkdirs()) {
                                throw new IOException("Cannot create directory " + dst);
                            }
                            dirModes.add(new DirMode(dst, entry.mode));
                        } else if (entry.type == TarEntry.TYPE_SYMLINK) {
                            File parent = dst.getParentFile();
                            if (parent != null && !parent.exists()) parent.mkdirs();
                            if (dst.exists() || isSymlink(dst)) dst.delete();
                            try {
                                Os.symlink(entry.linkName, dst.getPath());
                            } catch (ErrnoException ex) {
                                throw new IOException("Cannot restore symlink " + path + ": " + ex.getMessage(), ex);
                            }
                        } else if (entry.type == TarEntry.TYPE_HARDLINK) {
                            String targetPath = entry.linkName != null ? entry.linkName : "";
                            while (targetPath.startsWith("./")) targetPath = targetPath.substring(2);
                            if (targetPath.startsWith("root/")) {
                                String targetSub = targetPath.substring(5);
                                if (!isSafeRelativePath(targetSub)) {
                                    throw new IOException("Unsafe hardlink target in backup archive: " + targetPath);
                                }
                                File targetFile = new File(staging, targetSub);
                                File parent = dst.getParentFile();
                                if (parent != null && !parent.exists()) parent.mkdirs();
                                if (dst.exists() || isSymlink(dst)) dst.delete();
                                if (targetFile.exists()) {
                                    try {
                                        Os.link(targetFile.getPath(), dst.getPath());
                                    } catch (ErrnoException ex) {
                                        try (InputStream lin = new FileInputStream(targetFile);
                                             OutputStream lout = new FileOutputStream(dst)) {
                                            copyStream(lin, lout, buf, null, cancelled);
                                        }
                                        try { Os.chmod(dst.getPath(), entry.mode & 07777); } catch (ErrnoException ignored) { }
                                    }
                                }
                            }
                            if (entry.size > 0) tar.skipEntry(entry, buf);
                        } else if (entry.type == TarEntry.TYPE_FILE) {
                            File parent = dst.getParentFile();
                            if (parent != null && !parent.exists()) parent.mkdirs();
                            if (dst.exists() || isSymlink(dst)) dst.delete();
                            try (FileOutputStream fout = new FileOutputStream(dst)) {
                                tar.copyEntryTo(entry, fout, buf, n -> {
                                    status.doneBytes += n;
                                    status.speed = meter.add(n);
                                }, cancelled);
                            }
                            try {
                                Os.chmod(dst.getPath(), entry.mode & 07777);
                            } catch (ErrnoException ignored) { }
                        } else {
                            tar.skipEntry(entry, buf);
                        }
                        status.doneItems++;
                    }
                }
            }

            status.phase = Phase.VERIFYING;
            // Apply directory modes deepest-first so read-only directories do not block child writes.
            Collections.reverse(dirModes);
            for (DirMode dm : dirModes) {
                try {
                    // Keep owner rwx on root staging directories if needed, preserve others accurately.
                    int mode = dm.mode & 07777;
                    if (mode != 0) Os.chmod(dm.dir.getPath(), mode);
                } catch (ErrnoException ignored) { }
            }
            if (!new File(staging, "sbin/launchd").exists()) {
                throw new IOException(sawManifest
                        ? c.getString(R.string.backup_incomplete_archive)
                        : c.getString(R.string.backup_invalid_archive));
            }
            deleteTree(old);
            if (root.exists() && !root.renameTo(old)) {
                throw new IOException("Cannot move existing root aside");
            }
            if (!staging.renameTo(root)) {
                if (old.exists()) old.renameTo(root);
                throw new IOException("Cannot activate restored system");
            }
            deleteTree(old);
            Setup.markDone(c);
            status.phase = Phase.DONE;
            Log.i(TAG, "Imported system backup: " + status.doneItems + " entries, " + status.doneBytes + " bytes");
            return true;
        } catch (CancelledException e) {
            deleteTree(staging);
            status.phase = Phase.CANCELLED;
            return false;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.e(TAG, "Import system failed", e);
            deleteTree(staging);
            status.error = e.getMessage() != null ? e.getMessage() : e.toString();
            status.phase = Phase.FAILED;
            return false;
        }
    }

    static boolean exportFirmware(Context c, Uri treeUri, AtomicBoolean cancelled) {
        resetStatus(Operation.EXPORT_FIRMWARE);
        Device device = Device.current(c);
        if (!FirmwareDownload.downloaded(c)) {
            status.error = c.getString(R.string.backup_no_firmware);
            status.phase = Phase.FAILED;
            return false;
        }
        try {
            List<File> files = new ArrayList<>();
            long total = 0;
            for (String member : device.members) {
                File f = FirmwareDownload.file(c, member);
                if (!f.isFile()) throw new IOException("Missing firmware file " + f.getName());
                files.add(f);
                total += f.length();
            }
            status.totalItems = files.size();
            status.totalBytes = total;
            status.phase = Phase.RUNNING;

            ContentResolver cr = c.getContentResolver();
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId);
            Map<String, Uri> existing = listTreeChildren(cr, treeUri, treeDocId);

            byte[] buf = new byte[IO_BUFFER];
            SpeedMeter meter = new SpeedMeter();
            for (File f : files) {
                checkCancelled(cancelled);
                status.detail = f.getName();
                Uri oldDoc = existing.get(f.getName());
                if (oldDoc != null) {
                    try { DocumentsContract.deleteDocument(cr, oldDoc); } catch (Exception ignored) { }
                }
                Uri outUri = DocumentsContract.createDocument(cr, parentDocUri, "application/octet-stream", f.getName());
                if (outUri == null) throw new IOException("Cannot create " + f.getName() + " in destination folder");
                try (InputStream in = new FileInputStream(f);
                     OutputStream out = cr.openOutputStream(outUri, "wt")) {
                    if (out == null) throw new IOException("Cannot write " + f.getName());
                    copyStream(in, out, buf, n -> {
                        status.doneBytes += n;
                        status.speed = meter.add(n);
                    }, cancelled);
                }
                status.doneItems++;
            }

            // Write metadata JSON describing the exported firmware set.
            JSONObject meta = new JSONObject();
            meta.put("format", 1);
            meta.put("kind", "firmware");
            meta.put("model", device.model);
            meta.put("system", device.system);
            meta.put("version", device.version);
            meta.put("build", device.build);
            JSONArray membersArr = new JSONArray();
            for (File f : files) membersArr.put(f.getName());
            meta.put("files", membersArr);
            Uri oldMeta = existing.get(FIRMWARE_META);
            if (oldMeta != null) {
                try { DocumentsContract.deleteDocument(cr, oldMeta); } catch (Exception ignored) { }
            }
            Uri metaUri = DocumentsContract.createDocument(cr, parentDocUri, "application/json", FIRMWARE_META);
            if (metaUri != null) {
                try (OutputStream out = cr.openOutputStream(metaUri, "wt")) {
                    if (out != null) out.write(meta.toString(2).getBytes(StandardCharsets.UTF_8));
                }
            }
            status.phase = Phase.DONE;
            return true;
        } catch (CancelledException e) {
            status.phase = Phase.CANCELLED;
            return false;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.e(TAG, "Export firmware failed", e);
            status.error = e.getMessage() != null ? e.getMessage() : e.toString();
            status.phase = Phase.FAILED;
            return false;
        }
    }

    static boolean importFirmware(Context c, Uri treeUri, AtomicBoolean cancelled) {
        resetStatus(Operation.IMPORT_FIRMWARE);
        Device device = Device.current(c);
        List<File> tempFiles = new ArrayList<>();
        try {
            ContentResolver cr = c.getContentResolver();
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Map<String, ChildDoc> children = listTreeChildrenDetailed(cr, treeUri, treeDocId);

            List<String> missing = new ArrayList<>();
            List<ChildDoc> matched = new ArrayList<>();
            List<String> matchedMembers = new ArrayList<>();
            long total = 0;
            for (String member : device.members) {
                String base = member.substring(member.lastIndexOf('/') + 1);
                ChildDoc doc = children.get(base);
                if (doc == null) {
                    missing.add(base);
                } else {
                    matched.add(doc);
                    matchedMembers.add(member);
                    if (doc.size > 0) total += doc.size;
                }
            }
            if (!missing.isEmpty()) {
                throw new IOException(c.getString(R.string.backup_missing_firmware_files,
                        android.text.TextUtils.join(", ", missing)));
            }
            File fwDir = FirmwareDownload.dir(c);
            if (!fwDir.isDirectory() && !fwDir.mkdirs()) {
                throw new IOException("Cannot create firmware directory " + fwDir);
            }
            long free = Setup.freeStorage(c);
            if (total > 0 && free < total + (256L << 20)) {
                throw new IOException(c.getString(R.string.ipa_no_space, Setup.bytes(total), Setup.bytes(free)));
            }

            status.totalItems = matched.size();
            status.totalBytes = total > 0 ? total : device.downloadTotal();
            status.phase = Phase.RUNNING;

            byte[] buf = new byte[IO_BUFFER];
            SpeedMeter meter = new SpeedMeter();
            for (int i = 0; i < matched.size(); i++) {
                checkCancelled(cancelled);
                ChildDoc doc = matched.get(i);
                File dst = FirmwareDownload.file(c, matchedMembers.get(i));
                File tmp = new File(dst.getPath() + ".import");
                tempFiles.add(tmp);
                status.detail = doc.name;
                try (InputStream in = cr.openInputStream(doc.uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("Cannot read " + doc.name);
                    copyStream(in, out, buf, n -> {
                        status.doneBytes += n;
                        status.speed = meter.add(n);
                    }, cancelled);
                }
                if (!tmp.renameTo(dst)) throw new IOException("Cannot commit " + dst.getName());
                tempFiles.remove(tmp);
                new File(dst.getPath() + ".part").delete();
                new File(dst.getPath() + ".part.chunks").delete();
                status.doneItems++;
            }
            status.phase = Phase.DONE;
            return true;
        } catch (CancelledException e) {
            for (File tmp : tempFiles) tmp.delete();
            status.phase = Phase.CANCELLED;
            return false;
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Import firmware failed", e);
            for (File tmp : tempFiles) tmp.delete();
            status.error = e.getMessage() != null ? e.getMessage() : e.toString();
            status.phase = Phase.FAILED;
            return false;
        }
    }

    // ---- filesystem scan & helpers ----

    private static final class FileEntry {
        final File file;
        final String relPath;
        final byte type;
        final int mode;
        final long size;
        final long mtime;
        final String linkTarget;

        FileEntry(File file, String relPath, byte type, int mode, long size, long mtime, String linkTarget) {
            this.file = file;
            this.relPath = relPath;
            this.type = type;
            this.mode = mode;
            this.size = size;
            this.mtime = mtime;
            this.linkTarget = linkTarget;
        }
    }

    private static final class DirMode {
        final File dir;
        final int mode;
        DirMode(File dir, int mode) { this.dir = dir; this.mode = mode; }
    }

    private static final class ChildDoc {
        final String name;
        final Uri uri;
        final long size;
        ChildDoc(String name, Uri uri, long size) { this.name = name; this.uri = uri; this.size = size; }
    }

    private interface ByteCounter {
        void onBytes(int count);
    }

    private static final class CancelledException extends IOException {
        CancelledException() { super("Cancelled"); }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled != null && cancelled.get()) throw new CancelledException();
    }

    private static boolean shouldSkip(String relPath) {
        return relPath.startsWith("root/private/var/run/")
                || relPath.startsWith("root/private/tmp/")
                || relPath.startsWith("root/tmp/")
                || relPath.equals("root/private/var/mobile/Media/iDroidInbox/.wake");
    }

    private static void scanRoot(File f, String relPath, List<FileEntry> out, long[] totalBytes,
                                 AtomicBoolean cancelled) throws IOException {
        checkCancelled(cancelled);
        if (shouldSkip(relPath)) return;
        StructStat st;
        try {
            st = Os.lstat(f.getPath());
        } catch (ErrnoException e) {
            return; // vanished ephemeral file
        }
        int mode = st.st_mode & 07777;
        long mtime = st.st_mtime;
        if (OsConstants.S_ISLNK(st.st_mode)) {
            try {
                String target = Os.readlink(f.getPath());
                out.add(new FileEntry(f, relPath, TarEntry.TYPE_SYMLINK, mode, 0, mtime, target));
            } catch (ErrnoException ignored) { }
            return;
        }
        if (OsConstants.S_ISDIR(st.st_mode)) {
            out.add(new FileEntry(f, relPath, TarEntry.TYPE_DIR, mode, 0, mtime, null));
            File[] children = f.listFiles();
            if (children == null) return;
            Arrays.sort(children, (a, b) -> a.getName().compareTo(b.getName()));
            for (File child : children) {
                scanRoot(child, relPath + "/" + child.getName(), out, totalBytes, cancelled);
            }
            return;
        }
        if (OsConstants.S_ISREG(st.st_mode)) {
            out.add(new FileEntry(f, relPath, TarEntry.TYPE_FILE, mode, st.st_size, mtime, null));
            totalBytes[0] += st.st_size;
        }
        // Sockets, FIFOs, device nodes are intentionally skipped.
    }

    static boolean isSafeRelativePath(String sub) {
        if (sub.isEmpty()) return true;
        if (sub.startsWith("/") || sub.endsWith("/") || sub.indexOf('\0') >= 0) return false;
        for (String seg : sub.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) return false;
        }
        return true;
    }

    private static boolean isSymlink(File f) {
        try {
            return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
        } catch (ErrnoException e) {
            return false;
        }
    }

    private static void deleteTree(File f) {
        if (f == null || (!f.exists() && !isSymlink(f))) return;
        if (!isSymlink(f) && f.isDirectory()) {
            try { Os.chmod(f.getPath(), 0700); } catch (ErrnoException ignored) { }
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteTree(c);
        }
        f.delete();
    }

    private static void copyStream(InputStream in, OutputStream out, byte[] buf, ByteCounter counter,
                                   AtomicBoolean cancelled) throws IOException {
        for (int n; (n = in.read(buf)) > 0; ) {
            checkCancelled(cancelled);
            out.write(buf, 0, n);
            if (counter != null) counter.onBytes(n);
        }
    }

    private static long queryUriSize(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri,
                new String[] {android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getLong(0);
        } catch (RuntimeException ignored) { }
        return -1;
    }

    private static Map<String, Uri> listTreeChildren(ContentResolver cr, Uri treeUri, String treeDocId) {
        Map<String, Uri> out = new HashMap<>();
        for (Map.Entry<String, ChildDoc> e : listTreeChildrenDetailed(cr, treeUri, treeDocId).entrySet()) {
            out.put(e.getKey(), e.getValue().uri);
        }
        return out;
    }

    private static Map<String, ChildDoc> listTreeChildrenDetailed(ContentResolver cr, Uri treeUri, String treeDocId) {
        Map<String, ChildDoc> out = new HashMap<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor cur = cr.query(childrenUri, cols, null, null, null)) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                String docId = cur.getString(0);
                String name = cur.getString(1);
                long size = cur.isNull(2) ? -1 : cur.getLong(2);
                if (docId != null && name != null) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    out.put(name, new ChildDoc(name, docUri, size));
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot query folder children", e);
        }
        return out;
    }

    private static final class SpeedMeter {
        private long windowStart = System.nanoTime();
        private long windowBytes;
        private double smoothed;

        double add(int n) {
            windowBytes += n;
            long now = System.nanoTime();
            long elapsed = now - windowStart;
            if (elapsed >= 500_000_000L) {
                double rate = windowBytes * 1e9 / elapsed;
                smoothed = smoothed <= 0 ? rate : smoothed * 0.7 + rate * 0.3;
                windowBytes = 0;
                windowStart = now;
            }
            return smoothed;
        }
    }

    // ---- Streaming POSIX USTAR + PAX Tar Codec ----

    static final class TarEntry {
        static final byte TYPE_FILE = '0';
        static final byte TYPE_HARDLINK = '1';
        static final byte TYPE_SYMLINK = '2';
        static final byte TYPE_DIR = '5';
        static final byte TYPE_PAX = 'x';
        static final byte TYPE_PAX_GLOBAL = 'g';

        final String name;
        final String linkName;
        final byte type;
        final int mode;
        final long size;
        final long mtime;

        TarEntry(String name, String linkName, byte type, int mode, long size, long mtime) {
            this.name = name;
            this.linkName = linkName;
            this.type = type;
            this.mode = mode;
            this.size = size;
            this.mtime = mtime;
        }
    }

    static final class TarWriter {
        private static final long MAX_OCTAL_SIZE = 077777777777L; // 8 GiB - 1
        private final OutputStream out;
        private final byte[] zeroPad = new byte[512];

        TarWriter(OutputStream out) { this.out = out; }

        void writeBytesEntry(String name, byte[] data, int mode, long mtime) throws IOException {
            writeHeader(name, null, TarEntry.TYPE_FILE, mode, data.length, mtime);
            out.write(data);
            writePadding(data.length);
        }

        void writeDirEntry(String name, int mode, long mtime) throws IOException {
            String dirName = name.endsWith("/") ? name : name + "/";
            writeHeader(dirName, null, TarEntry.TYPE_DIR, mode, 0, mtime);
        }

        void writeSymlinkEntry(String name, String target, int mode, long mtime) throws IOException {
            writeHeader(name, target, TarEntry.TYPE_SYMLINK, mode, 0, mtime);
        }

        void writeFileEntry(String name, File file, long size, int mode, long mtime, byte[] buf,
                            ByteCounter counter, AtomicBoolean cancelled) throws IOException {
            writeHeader(name, null, TarEntry.TYPE_FILE, mode, size, mtime);
            long remaining = size;
            try (InputStream in = new FileInputStream(file)) {
                while (remaining > 0) {
                    checkCancelled(cancelled);
                    int want = (int) Math.min(buf.length, remaining);
                    int n = in.read(buf, 0, want);
                    if (n <= 0) throw new EOFException("File shrank while archiving: " + file);
                    out.write(buf, 0, n);
                    remaining -= n;
                    if (counter != null) counter.onBytes(n);
                }
            }
            writePadding(size);
        }

        void finish() throws IOException {
            out.write(zeroPad);
            out.write(zeroPad);
        }

        private void writeHeader(String name, String linkName, byte type, int mode, long size, long mtime)
                throws IOException {
            ByteArrayOutputStream pax = new ByteArrayOutputStream();
            if (needsPaxString(name, 100)) appendPax(pax, "path", name);
            if (linkName != null && needsPaxString(linkName, 100)) appendPax(pax, "linkpath", linkName);
            if (size > MAX_OCTAL_SIZE) appendPax(pax, "size", Long.toString(size));
            if (pax.size() > 0) {
                byte[] paxData = pax.toByteArray();
                byte[] paxHdr = buildUstarHeader("PaxHeader", null, TarEntry.TYPE_PAX, 0644, paxData.length, mtime);
                out.write(paxHdr);
                out.write(paxData);
                writePadding(paxData.length);
            }
            long ustarSize = size > MAX_OCTAL_SIZE ? 0L : size;
            byte[] hdr = buildUstarHeader(truncateAscii(name, 100),
                    linkName != null ? truncateAscii(linkName, 100) : null, type, mode, ustarSize, mtime);
            out.write(hdr);
        }

        private void writePadding(long size) throws IOException {
            int rem = (int) (size & 511L);
            if (rem != 0) out.write(zeroPad, 0, 512 - rem);
        }

        private static boolean needsPaxString(String s, int maxBytes) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            if (b.length > maxBytes) return true;
            for (byte c : b) if ((c & 0x80) != 0) return true;
            return false;
        }

        private static String truncateAscii(String s, int max) {
            StringBuilder sb = new StringBuilder(Math.min(s.length(), max));
            for (int i = 0; i < s.length() && sb.length() < max; i++) {
                char c = s.charAt(i);
                sb.append(c >= 0x20 && c < 0x7f ? c : '_');
            }
            return sb.toString();
        }

        private static void appendPax(ByteArrayOutputStream out, String key, String value) throws IOException {
            byte[] body = (" " + key + "=" + value + "\n").getBytes(StandardCharsets.UTF_8);
            int len = body.length + 1;
            while (true) {
                int digits = Integer.toString(len).length();
                if (digits + body.length == len) break;
                len = digits + body.length;
            }
            out.write(Integer.toString(len).getBytes(StandardCharsets.US_ASCII));
            out.write(body);
        }

        private static byte[] buildUstarHeader(String name, String linkName, byte type, int mode, long size, long mtime) {
            byte[] h = new byte[512];
            putAscii(h, 0, 100, name);
            putOctal(h, 100, 8, mode & 07777);
            putOctal(h, 108, 8, 0);
            putOctal(h, 116, 8, 0);
            putOctal(h, 124, 12, Math.max(0, size));
            putOctal(h, 136, 12, Math.max(0, mtime));
            Arrays.fill(h, 148, 156, (byte) ' ');
            h[156] = type;
            if (linkName != null) putAscii(h, 157, 100, linkName);
            putAscii(h, 257, 6, "ustar");
            h[263] = '0';
            h[264] = '0';
            long sum = 0;
            for (byte b : h) sum += (b & 0xFF);
            putOctal(h, 148, 7, sum);
            h[155] = ' ';
            return h;
        }

        private static void putAscii(byte[] dst, int off, int len, String s) {
            byte[] b = s.getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(b, 0, dst, off, Math.min(b.length, len));
        }

        private static void putOctal(byte[] dst, int off, int len, long value) {
            int pos = off + len - 1;
            dst[pos--] = 0;
            long v = value;
            while (pos >= off) {
                dst[pos--] = (byte) ('0' + (v & 7));
                v >>>= 3;
            }
        }
    }

    static final class TarReader {
        private final InputStream in;
        private final byte[] hdr = new byte[512];

        TarReader(InputStream in) { this.in = in; }

        TarEntry nextEntry() throws IOException {
            Map<String, String> pax = null;
            String gnuLongName = null;
            String gnuLongLink = null;
            while (true) {
                int got = readFullyOrEof(hdr, 512);
                if (got == 0 || isAllZero(hdr)) return null;
                if (got < 512) throw new EOFException("Truncated tar header");
                verifyChecksum(hdr);

                byte type = hdr[156];
                if (type == 0) type = TarEntry.TYPE_FILE;
                long size = parseSize(hdr, 124, 12);
                int mode = (int) parseOctal(hdr, 100, 8);
                long mtime = parseOctal(hdr, 136, 12);
                String name = readNullString(hdr, 0, 100);
                String prefix = readNullString(hdr, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                String link = readNullString(hdr, 157, 100);

                if (type == TarEntry.TYPE_PAX) {
                    byte[] raw = readRawAndPad(size, 1 << 20);
                    pax = parsePax(raw);
                    continue;
                }
                if (type == TarEntry.TYPE_PAX_GLOBAL) {
                    skipRawAndPad(size);
                    continue;
                }
                if (type == 'L') {
                    byte[] raw = readRawAndPad(size, 1 << 20);
                    gnuLongName = trimNull(raw);
                    continue;
                }
                if (type == 'K') {
                    byte[] raw = readRawAndPad(size, 1 << 20);
                    gnuLongLink = trimNull(raw);
                    continue;
                }
                if (gnuLongName != null) name = gnuLongName;
                if (gnuLongLink != null) link = gnuLongLink;
                if (pax != null) {
                    if (pax.containsKey("path")) name = pax.get("path");
                    if (pax.containsKey("linkpath")) link = pax.get("linkpath");
                    if (pax.containsKey("size")) size = Long.parseLong(pax.get("size"));
                }
                while (name.endsWith("/") && name.length() > 1) name = name.substring(0, name.length() - 1);
                return new TarEntry(name, link, type, mode, size, mtime);
            }
        }

        private static String trimNull(byte[] raw) {
            int len = raw.length;
            while (len > 0 && raw[len - 1] == 0) len--;
            return new String(raw, 0, len, StandardCharsets.UTF_8);
        }

        byte[] readEntryBytes(TarEntry entry, int maxBytes) throws IOException {
            if (entry.size > maxBytes) throw new IOException("Entry too large: " + entry.name);
            return readRawAndPad(entry.size, maxBytes);
        }

        void copyEntryTo(TarEntry entry, OutputStream out, byte[] buf, ByteCounter counter,
                         AtomicBoolean cancelled) throws IOException {
            long rem = entry.size;
            while (rem > 0) {
                checkCancelled(cancelled);
                int want = (int) Math.min(buf.length, rem);
                int n = in.read(buf, 0, want);
                if (n <= 0) throw new EOFException("Truncated tar entry: " + entry.name);
                out.write(buf, 0, n);
                rem -= n;
                if (counter != null) counter.onBytes(n);
            }
            skipPadding(entry.size);
        }

        void skipEntry(TarEntry entry, byte[] buf) throws IOException {
            skipRawAndPad(entry.size);
        }

        private byte[] readRawAndPad(long size, int maxBytes) throws IOException {
            if (size < 0 || size > maxBytes) throw new IOException("Invalid tar entry size " + size);
            byte[] data = new byte[(int) size];
            int got = readFullyOrEof(data, data.length);
            if (got < data.length) throw new EOFException("Truncated tar payload");
            skipPadding(size);
            return data;
        }

        private void skipRawAndPad(long size) throws IOException {
            long total = size + ((512 - (size & 511L)) & 511L);
            byte[] scratch = new byte[8192];
            while (total > 0) {
                int want = (int) Math.min(scratch.length, total);
                int n = in.read(scratch, 0, want);
                if (n <= 0) throw new EOFException("Unexpected EOF skipping tar entry");
                total -= n;
            }
        }

        private void skipPadding(long size) throws IOException {
            int rem = (int) (size & 511L);
            if (rem == 0) return;
            int pad = 512 - rem;
            byte[] tmp = new byte[pad];
            if (readFullyOrEof(tmp, pad) < pad) throw new EOFException("Truncated tar block padding");
        }

        private int readFullyOrEof(byte[] buf, int len) throws IOException {
            int off = 0;
            while (off < len) {
                int n = in.read(buf, off, len - off);
                if (n <= 0) return off;
                off += n;
            }
            return off;
        }

        private static boolean isAllZero(byte[] b) {
            for (byte x : b) if (x != 0) return false;
            return true;
        }

        private static void verifyChecksum(byte[] h) throws IOException {
            long stored = parseOctal(h, 148, 8);
            long sum = 0;
            for (int i = 0; i < 512; i++) sum += (i >= 148 && i < 156) ? 32 : (h[i] & 0xFF);
            if (sum != stored) throw new IOException("Corrupt tar header checksum");
        }

        private static long parseSize(byte[] h, int off, int len) {
            if ((h[off] & 0x80) != 0) {
                // GNU base-256 size support
                long v = 0;
                for (int i = off + 1; i < off + len; i++) v = (v << 8) | (h[i] & 0xFF);
                return v;
            }
            return parseOctal(h, off, len);
        }

        private static long parseOctal(byte[] h, int off, int len) {
            long v = 0;
            int end = off + len;
            int i = off;
            while (i < end && (h[i] == ' ' || h[i] == 0)) i++;
            while (i < end && h[i] >= '0' && h[i] <= '7') {
                v = (v << 3) | (h[i] - '0');
                i++;
            }
            return v;
        }

        private static String readNullString(byte[] h, int off, int len) {
            int end = off;
            int limit = off + len;
            while (end < limit && h[end] != 0) end++;
            return new String(h, off, end - off, StandardCharsets.UTF_8);
        }

        private static Map<String, String> parsePax(byte[] raw) {
            Map<String, String> map = new HashMap<>();
            int pos = 0;
            while (pos < raw.length) {
                int sp = pos;
                while (sp < raw.length && raw[sp] != ' ') sp++;
                if (sp >= raw.length) break;
                int recLen;
                try {
                    recLen = Integer.parseInt(new String(raw, pos, sp - pos, StandardCharsets.US_ASCII));
                } catch (NumberFormatException e) {
                    break;
                }
                if (recLen <= 0 || pos + recLen > raw.length) break;
                int bodyEnd = pos + recLen;
                if (bodyEnd > sp + 1 && raw[bodyEnd - 1] == '\n') bodyEnd--;
                String kv = new String(raw, sp + 1, bodyEnd - (sp + 1), StandardCharsets.UTF_8);
                int eq = kv.indexOf('=');
                if (eq > 0) map.put(kv.substring(0, eq), kv.substring(eq + 1));
                pos += recLen;
            }
            return map;
        }
    }
}
