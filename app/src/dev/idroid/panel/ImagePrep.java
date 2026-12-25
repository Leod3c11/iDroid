// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Imports and prepares guest OS disk images (`.img`, `.qcow2`, `.iso`, `.gz`, `.zip`, and Android
 * `boot.img`) into a VM's private directory:
 * <ul>
 *   <li>Detects and unsparses Android sparse images ({@code 0xED26FF3A}) into raw ext4 images.</li>
 *   <li>Parses Android {@code boot.img} ({@code ANDROID!} v0–v4) to extract kernel and ramdisk.</li>
 *   <li>Extracts {@code system.img} / {@code boot.img} from ROM {@code .zip} archives.</li>
 *   <li>Inspects resulting disk magic (QCOW2, ISO 9660, GPT, MBR, ext4) for smart VM defaults.</li>
 * </ul>
 */
final class ImagePrep {
    private static final int SPARSE_MAGIC = 0xED26FF3A;
    private static final int CHUNK_RAW = 0xCAC1;
    private static final int CHUNK_FILL = 0xCAC2;
    private static final int CHUNK_DONT_CARE = 0xCAC3;
    private static final int CHUNK_CRC32 = 0xCAC4;
    private static final int BUF_SIZE = 256 * 1024;

    interface Progress {
        void onProgress(String stage, long doneBytes, long totalBytes);
    }

    static final class ImportResult {
        File diskFile;
        File isoFile;
        File kernelFile;
        File initrdFile;
        String diskFormat = "raw";
        String detectedKind = "Raw image";
        boolean suggestDirectKernel;
        String displayName;
    }

    private ImagePrep() { }

    static String queryName(Context c, Uri uri) {
        ContentResolver cr = c.getContentResolver();
        try (Cursor cur = cr.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) {
                return cur.getString(0);
            }
        } catch (RuntimeException ignored) { }
        String last = uri.getLastPathSegment();
        return last != null ? last : "image.img";
    }

    static long querySize(Context c, Uri uri) {
        ContentResolver cr = c.getContentResolver();
        try (Cursor cur = cr.query(uri, new String[] {OpenableColumns.SIZE}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) {
                return cur.getLong(0);
            }
        } catch (RuntimeException ignored) { }
        return -1;
    }

    /** Imports a user-selected OS/ROM file into {@code vmDir}, unsparsing/unpacking as needed. */
    static ImportResult importImage(Context c, Uri uri, File vmDir, Progress progress) throws IOException {
        vmDir.mkdirs();
        String rawName = queryName(c, uri);
        long total = querySize(c, uri);
        String lower = rawName.toLowerCase(Locale.ROOT);
        ImportResult res = new ImportResult();
        res.displayName = stripExtensions(rawName);

        ContentResolver cr = c.getContentResolver();
        if (lower.endsWith(".zip")) {
            importZip(cr, uri, vmDir, total, res, progress);
            if (res.diskFile != null) inspectAndFinalizeDisk(res.diskFile, vmDir, res, progress);
            return res;
        }

        if (lower.endsWith(".iso")) {
            File iso = new File(vmDir, "installer.iso");
            copyStream(cr, uri, iso, total, c.getString(R.string.vm_import_copying), progress);
            res.isoFile = iso;
            res.detectedKind = "ISO 9660";
            res.diskFormat = "raw";
            return res;
        }

        File staged = new File(vmDir, lower.endsWith(".qcow2") ? "disk.qcow2" : "disk.staged");
        if (lower.endsWith(".gz")) {
            try (InputStream in = cr.openInputStream(uri)) {
                if (in == null) throw new IOException("Cannot open input stream");
                try (GZIPInputStream gz = new GZIPInputStream(new BufferedInputStream(in, BUF_SIZE));
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(staged), BUF_SIZE)) {
                    pipe(gz, out, total, c.getString(R.string.vm_import_decompressing), progress);
                }
            }
        } else {
            copyStream(cr, uri, staged, total, c.getString(R.string.vm_import_copying), progress);
        }

        // Check if the user directly picked an Android boot.img.
        if (isAndroidBootImage(staged)) {
            extractAndroidBootImage(staged, vmDir, res);
            staged.delete();
            res.detectedKind = "Android boot.img";
            res.suggestDirectKernel = true;
            return res;
        }

        res.diskFile = staged;
        inspectAndFinalizeDisk(staged, vmDir, res, progress);
        return res;
    }

    /** Imports a separate boot.img or raw ARM64 kernel into {@code vmDir}. */
    static void importKernelOrBoot(Context c, Uri uri, File vmDir, ImportResult out, Progress progress) throws IOException {
        vmDir.mkdirs();
        long total = querySize(c, uri);
        File tmp = new File(vmDir, "boot.staged");
        copyStream(c.getContentResolver(), uri, tmp, total, c.getString(R.string.vm_import_copying), progress);
        if (isAndroidBootImage(tmp)) {
            extractAndroidBootImage(tmp, vmDir, out);
            tmp.delete();
        } else {
            File kernel = new File(vmDir, "kernel");
            if (kernel.exists()) kernel.delete();
            if (!tmp.renameTo(kernel)) throw new IOException("Cannot rename kernel file");
            out.kernelFile = kernel;
        }
    }

    /** Imports a separate initrd / ramdisk file into {@code vmDir}. */
    static File importInitrd(Context c, Uri uri, File vmDir, Progress progress) throws IOException {
        vmDir.mkdirs();
        long total = querySize(c, uri);
        File dst = new File(vmDir, "initrd.img");
        copyStream(c.getContentResolver(), uri, dst, total, c.getString(R.string.vm_import_copying), progress);
        return dst;
    }

    /** Creates an empty sparse raw disk image (e.g. userdata.img or blank VM disk). */
    static File createSparseRawDisk(File dst, long sizeBytes) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        try (RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
            raf.setLength(sizeBytes);
        }
        return dst;
    }

    private static void importZip(ContentResolver cr, Uri uri, File vmDir, long total,
                                  ImportResult res, Progress progress) throws IOException {
        try (InputStream raw = cr.openInputStream(uri)) {
            if (raw == null) throw new IOException("Cannot open ZIP");
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw, BUF_SIZE))) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String name = new File(e.getName()).getName().toLowerCase(Locale.ROOT);
                    if (name.equals("boot.img") || name.equals("init_boot.img")) {
                        File tmp = new File(vmDir, "boot.staged");
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), BUF_SIZE)) {
                            pipe(zis, out, e.getSize(), name, progress);
                        }
                        if (isAndroidBootImage(tmp)) {
                            extractAndroidBootImage(tmp, vmDir, res);
                        }
                        tmp.delete();
                    } else if (name.endsWith(".img") || name.endsWith(".qcow2")) {
                        if (res.diskFile == null || name.contains("system") || name.contains("super")) {
                            File dst = new File(vmDir, name.endsWith(".qcow2") ? "disk.qcow2" : "disk.staged");
                            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), BUF_SIZE)) {
                                pipe(zis, out, e.getSize() > 0 ? e.getSize() : total, name, progress);
                            }
                            res.diskFile = dst;
                        }
                    } else if (name.endsWith(".iso") && res.isoFile == null) {
                        File dst = new File(vmDir, "installer.iso");
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), BUF_SIZE)) {
                            pipe(zis, out, e.getSize() > 0 ? e.getSize() : total, name, progress);
                        }
                        res.isoFile = dst;
                    }
                }
            }
        }
        if (res.diskFile == null && res.isoFile == null && res.kernelFile == null) {
            throw new IOException("No .img, .qcow2, .iso, or boot.img found inside ZIP");
        }
    }

    private static void inspectAndFinalizeDisk(File staged, File vmDir, ImportResult res, Progress progress)
            throws IOException {
        byte[] head = readHead(staged, 2048);
        if (head.length >= 28 && le32(head, 0) == SPARSE_MAGIC) {
            File rawOut = new File(vmDir, "system.img");
            unsparse(staged, rawOut, progress);
            staged.delete();
            res.diskFile = rawOut;
            res.diskFormat = "raw";
            head = readHead(rawOut, 2048);
        } else if (head.length >= 4 && head[0] == 'Q' && head[1] == 'F' && head[2] == 'I' && (head[3] & 0xFF) == 0xFB) {
            File qcow = new File(vmDir, "disk.qcow2");
            if (!staged.equals(qcow)) {
                if (qcow.exists()) qcow.delete();
                staged.renameTo(qcow);
            }
            res.diskFile = qcow;
            res.diskFormat = "qcow2";
            res.detectedKind = "QCOW2";
            return;
        } else {
            File rawImg = new File(vmDir, "system.img");
            if (!staged.equals(rawImg)) {
                if (rawImg.exists()) rawImg.delete();
                staged.renameTo(rawImg);
            }
            res.diskFile = rawImg;
            res.diskFormat = "raw";
        }

        // Identify raw disk layout: GPT, MBR, ext4 partition, or raw.
        boolean hasGpt = head.length >= 520
                && head[512] == 'E' && head[513] == 'F' && head[514] == 'I' && head[515] == ' '
                && head[516] == 'P' && head[517] == 'A' && head[518] == 'R' && head[519] == 'T';
        boolean hasMbr = head.length >= 512 && (head[510] & 0xFF) == 0x55 && (head[511] & 0xFF) == 0xAA;
        boolean hasExt4 = head.length >= 0x43A && (head[0x438] & 0xFF) == 0x53 && (head[0x439] & 0xFF) == 0xEF;

        if (hasGpt) {
            res.detectedKind = "GPT disk (UEFI)";
        } else if (hasExt4) {
            res.detectedKind = "Android / Linux ext4 partition";
            res.suggestDirectKernel = true;
        } else if (hasMbr) {
            res.detectedKind = "MBR disk";
        } else {
            res.detectedKind = "Raw disk (.img)";
        }
    }

    /** Decodes an Android sparse image (magic 0xED26FF3A) into a sparse raw file on disk. */
    static void unsparse(File sparseFile, File rawOut, Progress progress) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(sparseFile), BUF_SIZE));
             RandomAccessFile out = new RandomAccessFile(rawOut, "rw")) {
            byte[] hdr = new byte[28];
            in.readFully(hdr);
            int magic = le32(hdr, 0);
            if (magic != SPARSE_MAGIC) throw new IOException("Invalid Android sparse header");
            int fileHdrSz = le16(hdr, 8);
            int chunkHdrSz = le16(hdr, 10);
            long blkSz = le32(hdr, 12) & 0xFFFFFFFFL;
            long totalBlks = le32(hdr, 16) & 0xFFFFFFFFL;
            int totalChunks = le32(hdr, 20);
            if (fileHdrSz > 28) skipExact(in, fileHdrSz - 28);
            if (blkSz == 0 || blkSz > (64L << 20)) throw new IOException("Invalid sparse block size: " + blkSz);

            long outTotal = blkSz * totalBlks;
            out.setLength(outTotal);
            byte[] buf = new byte[BUF_SIZE];
            byte[] chHdr = new byte[12];
            long outPos = 0;

            for (int c = 0; c < totalChunks; c++) {
                in.readFully(chHdr);
                if (chunkHdrSz > 12) skipExact(in, chunkHdrSz - 12);
                int chunkType = le16(chHdr, 0);
                long chunkBlks = le32(chHdr, 4) & 0xFFFFFFFFL;
                long totalSz = le32(chHdr, 8) & 0xFFFFFFFFL;
                long dataSz = totalSz - chunkHdrSz;
                long outBytes = chunkBlks * blkSz;

                if (chunkType == CHUNK_RAW) {
                    out.seek(outPos);
                    long rem = outBytes;
                    while (rem > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (n < 0) throw new EOFException("Unexpected EOF in sparse RAW chunk");
                        out.write(buf, 0, n);
                        rem -= n;
                        outPos += n;
                    }
                    if (dataSz > outBytes) skipExact(in, dataSz - outBytes);
                } else if (chunkType == CHUNK_FILL) {
                    byte[] fillWord = new byte[4];
                    in.readFully(fillWord);
                    if (dataSz > 4) skipExact(in, dataSz - 4);
                    if (fillWord[0] == 0 && fillWord[1] == 0 && fillWord[2] == 0 && fillWord[3] == 0) {
                        outPos += outBytes; // Sparse file is already zero-filled.
                    } else {
                        for (int i = 0; i < buf.length; i += 4) {
                            buf[i] = fillWord[0];
                            buf[i + 1] = fillWord[1];
                            buf[i + 2] = fillWord[2];
                            buf[i + 3] = fillWord[3];
                        }
                        out.seek(outPos);
                        long rem = outBytes;
                        while (rem > 0) {
                            int n = (int) Math.min(buf.length, rem);
                            out.write(buf, 0, n);
                            rem -= n;
                            outPos += n;
                        }
                    }
                } else if (chunkType == CHUNK_DONT_CARE) {
                    if (dataSz > 0) skipExact(in, dataSz);
                    outPos += outBytes;
                } else if (chunkType == CHUNK_CRC32) {
                    if (dataSz > 0) skipExact(in, dataSz);
                } else {
                    throw new IOException("Unknown Android sparse chunk type: 0x" + Integer.toHexString(chunkType));
                }
                if (progress != null && (c & 15) == 0) {
                    progress.onProgress("Unsparse", outPos, outTotal);
                }
            }
            if (progress != null) progress.onProgress("Unsparse", outTotal, outTotal);
        }
    }

    static boolean isAndroidBootImage(File f) throws IOException {
        byte[] head = readHead(f, 8);
        return head.length == 8
                && head[0] == 'A' && head[1] == 'N' && head[2] == 'D' && head[3] == 'R'
                && head[4] == 'O' && head[5] == 'I' && head[6] == 'D' && head[7] == '!';
    }

    /** Extracts kernel and ramdisk from an Android boot.img (header versions 0–4). */
    static void extractAndroidBootImage(File bootImg, File vmDir, ImportResult out) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(bootImg, "r")) {
            byte[] hdr = new byte[64];
            raf.readFully(hdr);
            int kernelSize = le32(hdr, 8);
            int ramdiskSize = le32(hdr, 16);
            int headerVersion;
            int pageSize;
            int v3Check = le32(hdr, 40);
            if (v3Check >= 3 && v3Check <= 4 && le32(hdr, 36) == 0) {
                // boot_img_hdr_v3 / v4: page size is fixed at 4096, kernel at offset 4096.
                headerVersion = v3Check;
                pageSize = 4096;
            } else {
                headerVersion = le32(hdr, 40);
                pageSize = le32(hdr, 36);
                if (pageSize <= 0 || pageSize > (1 << 20)) pageSize = 4096;
            }
            long kernelOff = pageSize;
            long ramdiskOff = alignUp(kernelOff + (kernelSize & 0xFFFFFFFFL), pageSize);

            if (kernelSize > 0 && kernelOff + kernelSize <= raf.length()) {
                File k = new File(vmDir, "kernel");
                copyRange(raf, kernelOff, kernelSize, k);
                out.kernelFile = k;
            }
            if (ramdiskSize > 0 && ramdiskOff + ramdiskSize <= raf.length()) {
                File r = new File(vmDir, "initrd.img");
                copyRange(raf, ramdiskOff, ramdiskSize, r);
                out.initrdFile = r;
            }
            if (out.kernelFile == null && headerVersion >= 3 && out.initrdFile == null) {
                throw new IOException("No kernel or ramdisk found in boot.img");
            }
        }
    }

    private static void copyRange(RandomAccessFile raf, long offset, int size, File dst) throws IOException {
        raf.seek(offset);
        byte[] buf = new byte[BUF_SIZE];
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), BUF_SIZE)) {
            int rem = size;
            while (rem > 0) {
                int n = raf.read(buf, 0, Math.min(buf.length, rem));
                if (n < 0) throw new EOFException("Truncated boot.img");
                out.write(buf, 0, n);
                rem -= n;
            }
        }
    }

    private static void copyStream(ContentResolver cr, Uri uri, File dst, long total,
                                   String stage, Progress progress) throws IOException {
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open selected file");
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), BUF_SIZE)) {
                pipe(in, out, total, stage, progress);
            }
        }
    }

    private static void pipe(InputStream in, OutputStream out, long total,
                             String stage, Progress progress) throws IOException {
        byte[] buf = new byte[BUF_SIZE];
        long done = 0;
        long lastReport = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            done += n;
            long now = System.currentTimeMillis();
            if (progress != null && now - lastReport >= 150) {
                lastReport = now;
                progress.onProgress(stage, done, total);
            }
        }
        out.flush();
        if (progress != null) progress.onProgress(stage, done, total);
    }

    private static byte[] readHead(File f, int max) throws IOException {
        int len = (int) Math.min(max, f.length());
        byte[] b = new byte[Math.max(0, len)];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return b;
    }

    private static void skipExact(InputStream in, long n) throws IOException {
        long rem = n;
        while (rem > 0) {
            long skipped = in.skip(rem);
            if (skipped <= 0) {
                if (in.read() < 0) throw new EOFException("Unexpected EOF skipping bytes");
                rem--;
            } else {
                rem -= skipped;
            }
        }
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static long alignUp(long v, long align) {
        return ((v + align - 1) / align) * align;
    }

    private static String stripExtensions(String name) {
        String s = name;
        for (String ext : new String[] {".zip", ".gz", ".xz", ".img", ".qcow2", ".iso"}) {
            if (s.toLowerCase(Locale.ROOT).endsWith(ext)) {
                s = s.substring(0, s.length() - ext.length());
            }
        }
        return s.isEmpty() ? "VM" : s;
    }
}
