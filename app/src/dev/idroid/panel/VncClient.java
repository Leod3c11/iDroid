// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight pure-Java RFB 3.8 (VNC) client connecting to QEMU's loopback VNC display.
 * Supports 32-bit Raw, CopyRect, and DesktopSize (-223) pseudo-encoding for fast zero-compression
 * loopback rendering, plus absolute pointer events and X11 keyboard input.
 */
final class VncClient {
    private static final int ENC_RAW = 0;
    private static final int ENC_COPYRECT = 1;
    private static final int ENC_DESKTOP_SIZE = -223;

    interface Callback {
        void onConnected(int width, int height);
        void onFrameUpdated();
        void onDisconnected(String reason);
    }

    private final int port;
    private final Callback callback;
    private final Object frameLock = new Object();
    private final Object writeLock = new Object();

    private volatile boolean running;
    private Socket socket;
    private DataOutputStream out;
    private Thread thread;

    private int width;
    private int height;
    private int[] pixels;
    private Bitmap bitmap;

    VncClient(int port, Callback callback) {
        this.port = port;
        this.callback = callback;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "vnc-client");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    int width() {
        synchronized (frameLock) { return width; }
    }

    int height() {
        synchronized (frameLock) { return height; }
    }

    /** Copies the current framebuffer into {@code canvas} safely under the frame lock. */
    void drawTo(android.graphics.Canvas canvas, android.graphics.Rect dst, android.graphics.Paint paint) {
        synchronized (frameLock) {
            if (bitmap != null && !bitmap.isRecycled()) {
                canvas.drawBitmap(bitmap, null, dst, paint);
            }
        }
    }

    void sendPointer(int x, int y, int buttonMask) {
        if (!running) return;
        int w = width(), h = height();
        if (w <= 0 || h <= 0) return;
        int cx = Math.max(0, Math.min(w - 1, x));
        int cy = Math.max(0, Math.min(h - 1, y));
        synchronized (writeLock) {
            DataOutputStream o = out;
            if (o == null) return;
            try {
                o.writeByte(5); // PointerEvent
                o.writeByte(buttonMask & 0xFF);
                o.writeShort(cx);
                o.writeShort(cy);
                o.flush();
            } catch (IOException ignored) { }
        }
    }

    void sendKey(int keysym, boolean down) {
        if (!running || keysym == 0) return;
        synchronized (writeLock) {
            DataOutputStream o = out;
            if (o == null) return;
            try {
                o.writeByte(4); // KeyEvent
                o.writeByte(down ? 1 : 0);
                o.writeShort(0);
                o.writeInt(keysym);
                o.flush();
            } catch (IOException ignored) { }
        }
    }

    private void loop() {
        String reason = null;
        try {
            // Retry briefly while QEMU initializes its VNC server.
            Socket s = null;
            IOException lastErr = null;
            for (int attempt = 0; attempt < 50 && running; attempt++) {
                try {
                    s = new Socket();
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress("127.0.0.1", port), 500);
                    break;
                } catch (IOException e) {
                    lastErr = e;
                    try { s.close(); } catch (Exception ignored) { }
                    s = null;
                    try { Thread.sleep(150); } catch (InterruptedException ie) { return; }
                }
            }
            if (s == null) {
                throw lastErr != null ? lastErr : new IOException("VNC connection cancelled");
            }
            socket = s;
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256 * 1024));
            DataOutputStream o = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 16 * 1024));
            synchronized (writeLock) { out = o; }

            // 1. ProtocolVersion handshake.
            byte[] ver = new byte[12];
            in.readFully(ver);
            synchronized (writeLock) {
                o.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                o.flush();
            }

            // 2. Security handshake (SecurityType None = 1).
            int secCount = in.readUnsignedByte();
            if (secCount == 0) {
                int len = in.readInt();
                byte[] msg = new byte[Math.min(len, 1024)];
                in.readFully(msg);
                throw new IOException(new String(msg, StandardCharsets.UTF_8));
            }
            boolean hasNone = false;
            for (int i = 0; i < secCount; i++) {
                if (in.readUnsignedByte() == 1) hasNone = true;
            }
            if (!hasNone) throw new IOException("VNC server does not offer SecurityType None");
            synchronized (writeLock) {
                o.writeByte(1);
                o.flush();
            }
            int secResult = in.readInt();
            if (secResult != 0) throw new IOException("VNC security rejected: " + secResult);

            // 3. ClientInit (shared = 1) & ServerInit.
            synchronized (writeLock) {
                o.writeByte(1);
                o.flush();
            }
            int fbW = in.readUnsignedShort();
            int fbH = in.readUnsignedShort();
            byte[] serverPf = new byte[16];
            in.readFully(serverPf);
            int nameLen = in.readInt();
            if (nameLen > 0) skipFully(in, nameLen);

            resizeBuffer(fbW, fbH);

            // 4. SetPixelFormat: 32bpp little-endian RGBX (R<<16 | G<<8 | B -> directly ARGB_8888 with alpha=0xFF).
            synchronized (writeLock) {
                o.writeByte(0); // SetPixelFormat
                o.writeByte(0); o.writeByte(0); o.writeByte(0);
                o.writeByte(32); // bpp
                o.writeByte(24); // depth
                o.writeByte(0);  // little-endian
                o.writeByte(1);  // true-color
                o.writeShort(255); // red-max
                o.writeShort(255); // green-max
                o.writeShort(255); // blue-max
                o.writeByte(16); // red-shift
                o.writeByte(8);  // green-shift
                o.writeByte(0);  // blue-shift
                o.writeByte(0); o.writeByte(0); o.writeByte(0);

                // SetEncodings: Raw, CopyRect, DesktopSize.
                o.writeByte(2);
                o.writeByte(0);
                o.writeShort(3);
                o.writeInt(ENC_RAW);
                o.writeInt(ENC_COPYRECT);
                o.writeInt(ENC_DESKTOP_SIZE);
                o.flush();
            }

            if (callback != null) callback.onConnected(fbW, fbH);
            requestUpdate(false, fbW, fbH);

            byte[] rowBuf = new byte[0];
            while (running) {
                int msgType = in.readUnsignedByte();
                if (msgType == 0) { // FramebufferUpdate
                    in.readUnsignedByte(); // padding
                    int rects = in.readUnsignedShort();
                    boolean changed = false;
                    for (int r = 0; r < rects; r++) {
                        int rx = in.readUnsignedShort();
                        int ry = in.readUnsignedShort();
                        int rw = in.readUnsignedShort();
                        int rh = in.readUnsignedShort();
                        int enc = in.readInt();

                        if (enc == ENC_DESKTOP_SIZE) {
                            resizeBuffer(rw, rh);
                            if (callback != null) callback.onConnected(rw, rh);
                            changed = true;
                        } else if (enc == ENC_RAW) {
                            int rowBytes = rw * 4;
                            if (rowBuf.length < rowBytes) rowBuf = new byte[rowBytes];
                            synchronized (frameLock) {
                                int fw = width, fh = height;
                                int[] dst = pixels;
                                for (int row = 0; row < rh; row++) {
                                    in.readFully(rowBuf, 0, rowBytes);
                                    int py = ry + row;
                                    if (py < 0 || py >= fh) continue;
                                    int base = py * fw + rx;
                                    int maxX = Math.min(rw, fw - rx);
                                    for (int col = 0; col < maxX; col++) {
                                        int bi = col * 4;
                                        int b = rowBuf[bi] & 0xFF;
                                        int g = rowBuf[bi + 1] & 0xFF;
                                        int red = rowBuf[bi + 2] & 0xFF;
                                        dst[base + col] = 0xFF000000 | (red << 16) | (g << 8) | b;
                                    }
                                }
                                if (bitmap != null && rw > 0 && rh > 0 && rx < fw && ry < fh) {
                                    int cw = Math.min(rw, fw - rx);
                                    int ch = Math.min(rh, fh - ry);
                                    bitmap.setPixels(dst, ry * fw + rx, fw, rx, ry, cw, ch);
                                }
                            }
                            changed = true;
                        } else if (enc == ENC_COPYRECT) {
                            int sx = in.readUnsignedShort();
                            int sy = in.readUnsignedShort();
                            synchronized (frameLock) {
                                copyRectLocked(sx, sy, rx, ry, rw, rh);
                            }
                            changed = true;
                        } else {
                            throw new IOException("Unsupported VNC encoding: " + enc);
                        }
                    }
                    if (changed && callback != null) callback.onFrameUpdated();
                    requestUpdate(true, width(), height());
                } else if (msgType == 1) { // SetColourMapEntries
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                    int n = in.readUnsignedShort();
                    skipFully(in, n * 6L);
                } else if (msgType == 2) { // Bell
                    // Ignore
                } else if (msgType == 3) { // ServerCutText
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                    int len = in.readInt();
                    if (len > 0) skipFully(in, len);
                } else {
                    throw new IOException("Unknown VNC server message: " + msgType);
                }
            }
        } catch (IOException e) {
            if (running) reason = e.getMessage();
        } finally {
            running = false;
            synchronized (writeLock) { out = null; }
            Socket s = socket;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) { }
            }
            if (callback != null) callback.onDisconnected(reason);
        }
    }

    private void resizeBuffer(int w, int h) {
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return;
        synchronized (frameLock) {
            if (w == width && h == height && bitmap != null) return;
            width = w;
            height = h;
            pixels = new int[w * h];
            if (bitmap != null) bitmap.recycle();
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
    }

    private void copyRectLocked(int sx, int sy, int dx, int dy, int rw, int rh) {
        if (pixels == null || bitmap == null) return;
        int fw = width, fh = height;
        int[] tmp = new int[rw * rh];
        for (int row = 0; row < rh; row++) {
            int srcY = sy + row;
            if (srcY < 0 || srcY >= fh) continue;
            int maxW = Math.min(rw, fw - sx);
            if (maxW > 0 && sx >= 0) {
                System.arraycopy(pixels, srcY * fw + sx, tmp, row * rw, maxW);
            }
        }
        for (int row = 0; row < rh; row++) {
            int dstY = dy + row;
            if (dstY < 0 || dstY >= fh) continue;
            int maxW = Math.min(rw, fw - dx);
            if (maxW > 0 && dx >= 0) {
                System.arraycopy(tmp, row * rw, pixels, dstY * fw + dx, maxW);
            }
        }
        int cw = Math.min(rw, fw - dx);
        int ch = Math.min(rh, fh - dy);
        if (cw > 0 && ch > 0 && dx >= 0 && dy >= 0) {
            bitmap.setPixels(pixels, dy * fw + dx, fw, dx, dy, cw, ch);
        }
    }

    private void requestUpdate(boolean incremental, int w, int h) throws IOException {
        synchronized (writeLock) {
            DataOutputStream o = out;
            if (o == null) return;
            o.writeByte(3); // FramebufferUpdateRequest
            o.writeByte(incremental ? 1 : 0);
            o.writeShort(0);
            o.writeShort(0);
            o.writeShort(w);
            o.writeShort(h);
            o.flush();
        }
    }

    private static void skipFully(DataInputStream in, long n) throws IOException {
        long rem = n;
        while (rem > 0) {
            long skipped = in.skip(rem);
            if (skipped <= 0) {
                in.readByte();
                rem--;
            } else {
                rem -= skipped;
            }
        }
    }
}
