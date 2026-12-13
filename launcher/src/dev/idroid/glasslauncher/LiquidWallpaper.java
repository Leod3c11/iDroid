// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * Procedural high-definition Liquid Waves wallpaper generator + fast Gaussian-approximated
 * frosted blur backdrop cache. Having the rendered backdrop in memory enables true per-card
 * frosted glass refraction across the Dock, Search pill, App Library cards, folders, and
 * widgets at 120 Hz without relying on restricted system wallpaper read permissions.
 */
final class LiquidWallpaper {
    static final int WP_MIDNIGHT = 0;
    static final int WP_OCEAN = 1;
    static final int WP_AURORA = 2;
    static final int WP_OBSIDIAN = 3;
    static final int WP_SILVER = 4;
    static final int WP_SYSTEM = 5;

    private static int cachedPreset = -1;
    private static int cachedW, cachedH;
    private static Bitmap sharpBitmap;
    private static Bitmap blurredBitmap;
    private static Bitmap heavyBlurBitmap;

    private LiquidWallpaper() { }

    static boolean usesSystemWallpaper(int preset) {
        return preset == WP_SYSTEM;
    }

    static synchronized void ensureRendered(int preset, int screenW, int screenH) {
        if (preset == WP_SYSTEM || screenW <= 0 || screenH <= 0) {
            clear();
            return;
        }
        // Render at half screen resolution (super crisp for smooth gradients/ribbons, fast & low RAM).
        int w = Math.max(360, Math.min(720, screenW / 2));
        int h = Math.max(640, Math.min(1560, Math.round((float) w * screenH / screenW)));
        if (preset == cachedPreset && sharpBitmap != null && !sharpBitmap.isRecycled()
                && cachedW == w && cachedH == h) {
            return;
        }
        clear();
        cachedPreset = preset;
        cachedW = w;
        cachedH = h;
        sharpBitmap = renderWaves(preset, w, h);
        blurredBitmap = fastBlur(sharpBitmap, 4, 3);
        heavyBlurBitmap = fastBlur(sharpBitmap, 8, 4);
    }

    static Bitmap sharp() { return sharpBitmap; }
    static Bitmap blurred() { return blurredBitmap; }
    static Bitmap heavyBlurred() { return heavyBlurBitmap; }

    static synchronized void clear() {
        cachedPreset = -1;
        if (sharpBitmap != null) { sharpBitmap.recycle(); sharpBitmap = null; }
        if (blurredBitmap != null) { blurredBitmap.recycle(); blurredBitmap = null; }
        if (heavyBlurBitmap != null) { heavyBlurBitmap.recycle(); heavyBlurBitmap = null; }
    }

    /** Small preview bitmap for the wallpaper picker inside Settings. */
    static Bitmap renderPreview(int preset, int w, int h) {
        return renderWaves(preset, w, h);
    }

    private static Bitmap renderWaves(int preset, int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bgTop, bgMid, bgBot;
        int ribbon1A, ribbon1B, ribbon2A, ribbon2B, rimColor, glowColor;
        switch (preset) {
            case WP_OCEAN:
                bgTop = 0xFF071726; bgMid = 0xFF0E2F4F; bgBot = 0xFF081B2C;
                ribbon1A = 0xCC1E6091; ribbon1B = 0x880B2545;
                ribbon2A = 0xBB38BDF8; ribbon2B = 0x77164E63;
                rimColor = 0x99BAE6FD; glowColor = 0x5538BDF8;
                break;
            case WP_AURORA:
                bgTop = 0xFF150B24; bgMid = 0xFF281845; bgBot = 0xFF120C1F;
                ribbon1A = 0xCC6D28D9; ribbon1B = 0x881E1B4B;
                ribbon2A = 0xBBA855F7; ribbon2B = 0x774C1D95;
                rimColor = 0x99E9D5FF; glowColor = 0x55C084FC;
                break;
            case WP_OBSIDIAN:
                bgTop = 0xFF14110E; bgMid = 0xFF261F18; bgBot = 0xFF0E0C0A;
                ribbon1A = 0xCC785633; ribbon1B = 0x881F1914;
                ribbon2A = 0xBBD4A373; ribbon2B = 0x773D2B1F;
                rimColor = 0x99FDE68A; glowColor = 0x44F59E0B;
                break;
            case WP_SILVER:
                bgTop = 0xFF2C3444; bgMid = 0xFF566278; bgBot = 0xFF31394A;
                ribbon1A = 0xCC94A3B8; ribbon1B = 0x99475569;
                ribbon2A = 0xCCD8E2F0; ribbon2B = 0x8864748B;
                rimColor = 0xCCFFFFFF; glowColor = 0x55E2E8F0;
                break;
            case WP_MIDNIGHT:
            default:
                // Deep satin indigo-graphite fluid folds inspired by modern dark glass aesthetics.
                bgTop = 0xFF121524; bgMid = 0xFF252A40; bgBot = 0xFF141828;
                ribbon1A = 0xDD4C5473; ribbon1B = 0xBB191E30;
                ribbon2A = 0xCC6F789E; ribbon2B = 0xAA23283E;
                rimColor = 0xB8DDE3F7; glowColor = 0x557B84AE;
                break;
        }

        // Base ambient vertical gradient.
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w * 0.4f, h,
                new int[] {bgTop, bgMid, bgBot}, new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        // Ambient soft depth blooms.
        p.setShader(new RadialGradient(w * 0.18f, h * 0.22f, w * 0.85f,
                glowColor, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.85f, h * 0.72f, w * 0.90f,
                glowColor, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        // Sculpted sweeping silk ribbon #1 (upper left swoop across center).
        Path fold1 = new Path();
        fold1.moveTo(-w * 0.15f, h * 0.04f);
        fold1.cubicTo(w * 0.45f, -h * 0.04f, w * 0.65f, h * 0.22f, w * 0.24f, h * 0.42f);
        fold1.cubicTo(-w * 0.08f, h * 0.58f, -w * 0.05f, h * 0.78f, w * 0.35f, h * 1.06f);
        fold1.lineTo(-w * 0.2f, h * 1.06f);
        fold1.close();
        p.setShader(new LinearGradient(0, 0, w * 0.75f, h * 0.85f,
                ribbon1A, ribbon1B, Shader.TileMode.CLAMP));
        c.drawPath(fold1, p);

        // Sculpted sweeping silk ribbon #2 (right crest sweeping diagonally to bottom-left).
        Path fold2 = new Path();
        fold2.moveTo(w * 1.18f, h * 0.08f);
        fold2.cubicTo(w * 0.88f, h * 0.28f, w * 0.44f, h * 0.34f, w * 0.22f, h * 0.56f);
        fold2.cubicTo(w * 0.02f, h * 0.75f, w * 0.12f, h * 0.95f, w * 0.55f, h * 1.08f);
        fold2.lineTo(w * 1.2f, h * 1.08f);
        fold2.close();
        p.setShader(new LinearGradient(w, h * 0.12f, w * 0.15f, h * 0.92f,
                ribbon2A, ribbon2B, Shader.TileMode.CLAMP));
        c.drawPath(fold2, p);

        // Deep inner shadow crescent to create crisp 3D sculptural depth.
        Path fold3 = new Path();
        fold3.moveTo(w * 1.15f, h * 0.28f);
        fold3.cubicTo(w * 0.72f, h * 0.42f, w * 0.62f, h * 0.68f, w * 0.16f, h * 1.05f);
        fold3.lineTo(w * 1.18f, h * 1.05f);
        fold3.close();
        p.setShader(new LinearGradient(w * 0.4f, h * 0.45f, w, h,
                0x990A0D18, ribbon2A, Shader.TileMode.CLAMP));
        c.drawPath(fold3, p);

        // Fine luminous satin specular ridges along the fold edges (signature look).
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeCap(Paint.Cap.ROUND);

        Path ridge1 = new Path();
        ridge1.moveTo(w * 0.42f, -h * 0.02f);
        ridge1.cubicTo(w * 0.62f, h * 0.16f, w * 0.46f, h * 0.32f, w * 0.06f, h * 0.48f);
        ridge1.cubicTo(-w * 0.06f, h * 0.54f, -w * 0.04f, h * 0.68f, w * 0.08f, h * 0.80f);
        drawGlowingRidge(c, ridge1, w, rimColor, rim);

        Path ridge2 = new Path();
        ridge2.moveTo(w * 1.08f, h * 0.20f);
        ridge2.cubicTo(w * 0.72f, h * 0.36f, w * 0.38f, h * 0.46f, w * 0.12f, h * 0.72f);
        ridge2.cubicTo(w * 0.02f, h * 0.83f, w * 0.04f, h * 0.96f, w * 0.22f, h * 1.04f);
        drawGlowingRidge(c, ridge2, w, rimColor, rim);

        Path ridge3 = new Path();
        ridge3.moveTo(w * 1.05f, h * 0.38f);
        ridge3.cubicTo(w * 0.78f, h * 0.56f, w * 0.62f, h * 0.72f, w * 0.42f, h * 1.04f);
        drawGlowingRidge(c, ridge3, w, rimColor, rim);

        return bmp;
    }

    private static void drawGlowingRidge(Canvas c, Path path, int w, int color, Paint rim) {
        int rgb = color & 0x00FFFFFF;
        rim.setStrokeWidth(w * 0.018f);
        rim.setColor((0x1E << 24) | rgb);
        c.drawPath(path, rim);

        rim.setStrokeWidth(w * 0.0065f);
        rim.setColor((0x58 << 24) | rgb);
        c.drawPath(path, rim);

        rim.setStrokeWidth(w * 0.0024f);
        rim.setColor((0xAA << 24) | rgb);
        c.drawPath(path, rim);
    }

    /** Multi-pass downsample + box blur producing smooth frosted-glass bokeh in <15 ms. */
    private static Bitmap fastBlur(Bitmap src, int downScale, int passes) {
        int sw = Math.max(24, src.getWidth() / downScale);
        int sh = Math.max(42, src.getHeight() / downScale);
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        int[] pix = new int[sw * sh];
        int[] tmp = new int[sw * sh];
        small.getPixels(pix, 0, sw, 0, 0, sw, sh);
        int radius = 4;
        for (int p = 0; p < passes; p++) {
            boxBlurH(pix, tmp, sw, sh, radius);
            boxBlurV(tmp, pix, sw, sh, radius);
        }
        // Subtle luminance/vibrancy lift so frosted glass cards glow naturally over dark waves.
        for (int i = 0; i < pix.length; i++) {
            int col = pix[i];
            int r = Math.min(255, ((col >> 16) & 0xFF) + 12);
            int g = Math.min(255, ((col >> 8) & 0xFF) + 13);
            int b = Math.min(255, (col & 0xFF) + 18);
            pix[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        small.setPixels(pix, 0, sw, 0, 0, sw, sh);
        return small;
    }

    private static void boxBlurH(int[] src, int[] dst, int w, int h, int r) {
        int span = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sr = 0, sg = 0, sb = 0;
            for (int dx = -r; dx <= r; dx++) {
                int c = src[row + Math.max(0, Math.min(w - 1, dx))];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[row + x] = 0xFF000000 | ((sr / span) << 16) | ((sg / span) << 8) | (sb / span);
                int cOut = src[row + Math.max(0, x - r)];
                int cIn = src[row + Math.min(w - 1, x + r + 1)];
                sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                sb += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }

    private static void boxBlurV(int[] src, int[] dst, int w, int h, int r) {
        int span = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int dy = -r; dy <= r; dy++) {
                int c = src[Math.max(0, Math.min(h - 1, dy)) * w + x];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000 | ((sr / span) << 16) | ((sg / span) << 8) | (sb / span);
                int cOut = src[Math.max(0, y - r) * w + x];
                int cIn = src[Math.min(h - 1, y + r + 1) * w + x];
                sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                sb += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }
}
