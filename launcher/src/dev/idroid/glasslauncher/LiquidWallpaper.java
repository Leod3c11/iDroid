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
 * High-definition procedural silk-wave wallpaper renderer with volumetric ribbon shading,
 * crisp luminous satin ridges, triangular micro-dithering (eliminating 8-bit banding on OLED),
 * and multi-radius frosted blur caches for real-time {@link LiquidGlassShader} refraction.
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
        int w = Math.max(420, Math.min(720, screenW / 2));
        int h = Math.max(800, Math.min(1560, Math.round((float) w * screenH / screenW)));
        if (preset == cachedPreset && sharpBitmap != null && !sharpBitmap.isRecycled()
                && cachedW == w && cachedH == h) {
            return;
        }
        clear();
        cachedPreset = preset;
        cachedW = w;
        cachedH = h;
        sharpBitmap = renderSilkWaves(preset, w, h, true);
        blurredBitmap = fastBlur(sharpBitmap, 3, 3, 14);
        heavyBlurBitmap = fastBlur(sharpBitmap, 6, 4, 10);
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

    static Bitmap renderPreview(int preset, int w, int h) {
        return renderSilkWaves(preset, w, h, false);
    }

    private static Bitmap renderSilkWaves(int preset, int w, int h, boolean dither) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bgDeep, bgMid, bgLight;
        int fold1Hi, fold1Mid, fold1Lo;
        int fold2Hi, fold2Mid, fold2Lo;
        int fold3Hi, fold3Lo;
        int rimHi, rimGlow;

        switch (preset) {
            case WP_OCEAN:
                bgDeep = 0xFF06111F; bgMid = 0xFF0E2B47; bgLight = 0xFF164266;
                fold1Hi = 0xFF2874A6; fold1Mid = 0xFF123759; fold1Lo = 0xFF061221;
                fold2Hi = 0xFF42A5E5; fold2Mid = 0xFF184A73; fold2Lo = 0xFF091B2E;
                fold3Hi = 0xFF7DD3FC; fold3Lo = 0xFF0B253F;
                rimHi = 0xFFE0F2FE; rimGlow = 0xFF38BDF8;
                break;
            case WP_AURORA:
                bgDeep = 0xFF0F091B; bgMid = 0xFF22143B; bgLight = 0xFF332058;
                fold1Hi = 0xFF6B42B0; fold1Mid = 0xFF2B1B4D; fold1Lo = 0xFF0E0919;
                fold2Hi = 0xFF9F6BE8; fold2Mid = 0xFF3B2266; fold2Lo = 0xFF140C24;
                fold3Hi = 0xFFD8B4FE; fold3Lo = 0xFF1F1238;
                rimHi = 0xFFF3E8FF; rimGlow = 0xFFA855F7;
                break;
            case WP_OBSIDIAN:
                bgDeep = 0xFF100E0C; bgMid = 0xFF241E18; bgLight = 0xFF382D22;
                fold1Hi = 0xFF7C6244; fold1Mid = 0xFF2E241A; fold1Lo = 0xFF0D0B09;
                fold2Hi = 0xFFB89265; fold2Mid = 0xFF423324; fold2Lo = 0xFF14100C;
                fold3Hi = 0xFFEAD2A8; fold3Lo = 0xFF211A13;
                rimHi = 0xFFFEF3C7; rimGlow = 0xFFD97706;
                break;
            case WP_SILVER:
                bgDeep = 0xFF262D3B; bgMid = 0xFF475369; bgLight = 0xFF6B7994;
                fold1Hi = 0xFF96A5BF; fold1Mid = 0xFF4A566D; fold1Lo = 0xFF222836;
                fold2Hi = 0xFFC5D0E3; fold2Mid = 0xFF5D6A84; fold2Lo = 0xFF2A3142;
                fold3Hi = 0xFFEBF0F8; fold3Lo = 0xFF3B4559;
                rimHi = 0xFFFFFFFF; rimGlow = 0xFFCBD5E1;
                break;
            case WP_MIDNIGHT:
            default:
                // Deep sculptural obsidian-indigo satin folds matching the reference atmosphere.
                bgDeep = 0xFF0B0D18; bgMid = 0xFF1A1E31; bgLight = 0xFF2E3450;
                fold1Hi = 0xFF565E82; fold1Mid = 0xFF252A42; fold1Lo = 0xFF0D101C;
                fold2Hi = 0xFF747DA6; fold2Mid = 0xFF313754; fold2Lo = 0xFF101322;
                fold3Hi = 0xFF98A2CC; fold3Lo = 0xFF191D30;
                rimHi = 0xFFE8EDFF; rimGlow = 0xFF8B95C4;
                break;
        }

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setDither(true);

        // 1. Deep dark ambient base gradient.
        p.setShader(new LinearGradient(0, 0, w * 0.55f, h,
                new int[] {bgDeep, bgMid, bgDeep}, new float[] {0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        // 2. Sculpted upper-left crescent lobe curving around the top widgets.
        Path lobeTop = new Path();
        lobeTop.moveTo(-w * 0.1f, -h * 0.05f);
        lobeTop.lineTo(w * 0.48f, -h * 0.05f);
        lobeTop.cubicTo(w * 0.62f, h * 0.14f, w * 0.50f, h * 0.28f, w * 0.18f, h * 0.38f);
        lobeTop.cubicTo(-w * 0.02f, h * 0.45f, -w * 0.08f, h * 0.56f, -w * 0.1f, h * 0.65f);
        lobeTop.close();
        p.setShader(new LinearGradient(w * 0.52f, h * 0.02f, -w * 0.05f, h * 0.45f,
                new int[] {fold1Hi, fold1Mid, fold1Lo}, new float[] {0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(lobeTop, p);

        // 3. Large sweeping S-wave sweeping from upper-right edge down to lower-left.
        Path waveMain = new Path();
        waveMain.moveTo(w * 1.15f, h * 0.02f);
        waveMain.cubicTo(w * 0.96f, h * 0.22f, w * 0.56f, h * 0.30f, w * 0.20f, h * 0.48f);
        waveMain.cubicTo(-w * 0.12f, h * 0.64f, -w * 0.08f, h * 0.88f, w * 0.12f, h * 1.08f);
        waveMain.lineTo(w * 1.18f, h * 1.08f);
        waveMain.close();
        p.setShader(new LinearGradient(w * 0.98f, h * 0.16f, w * 0.08f, h * 0.85f,
                new int[] {fold2Hi, fold2Mid, fold2Lo}, new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(waveMain, p);

        // 4. Deep sculptural inner valley shadow slicing diagonally across the center.
        Path valley = new Path();
        valley.moveTo(w * 1.14f, h * 0.22f);
        valley.cubicTo(w * 0.72f, h * 0.36f, w * 0.32f, h * 0.46f, w * 0.02f, h * 0.72f);
        valley.cubicTo(-w * 0.08f, h * 0.82f, -w * 0.04f, h * 0.96f, w * 0.12f, h * 1.08f);
        valley.lineTo(w * 0.55f, h * 1.08f);
        valley.cubicTo(w * 0.62f, h * 0.84f, w * 0.76f, h * 0.60f, w * 1.14f, h * 0.38f);
        valley.close();
        p.setShader(new LinearGradient(w * 0.15f, h * 0.60f, w * 0.88f, h * 0.52f,
                new int[] {0xF2080A14, 0xCC15192A, 0x88323A58},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(valley, p);

        // 5. Lower-right glowing silk swell right behind the Search pill & Dock (so glass refracts it!).
        Path waveBottom = new Path();
        waveBottom.moveTo(w * 1.14f, h * 0.36f);
        waveBottom.cubicTo(w * 0.82f, h * 0.56f, w * 0.56f, h * 0.72f, w * 0.44f, h * 1.08f);
        waveBottom.lineTo(w * 1.18f, h * 1.08f);
        waveBottom.close();
        p.setShader(new LinearGradient(w * 0.50f, h * 0.72f, w * 1.05f, h * 0.88f,
                new int[] {fold3Lo, fold2Mid, fold3Hi}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(waveBottom, p);

        // Soft volumetric specular blooms along the curves.
        p.setShader(new RadialGradient(w * 0.92f, h * 0.82f, w * 0.72f,
                (0x5A << 24) | (rimGlow & 0x00FFFFFF), 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.32f, h * 0.16f, w * 0.58f,
                (0x46 << 24) | (rimGlow & 0x00FFFFFF), 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        // 6. Signature razor-sharp glowing satin edge ridges (multi-pass bloom + hairline core).
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeCap(Paint.Cap.ROUND);

        Path ridgeA = new Path();
        ridgeA.moveTo(w * 0.45f, -h * 0.02f);
        ridgeA.cubicTo(w * 0.62f, h * 0.15f, w * 0.48f, h * 0.29f, w * 0.14f, h * 0.40f);
        ridgeA.cubicTo(-w * 0.03f, h * 0.46f, -w * 0.06f, h * 0.56f, w * 0.02f, h * 0.66f);
        drawSatinRidge(c, ridgeA, w, rimHi, rimGlow, rim);

        Path ridgeB = new Path();
        ridgeB.moveTo(w * 1.08f, h * 0.17f);
        ridgeB.cubicTo(w * 0.80f, h * 0.32f, w * 0.38f, h * 0.42f, w * 0.06f, h * 0.68f);
        ridgeB.cubicTo(-w * 0.05f, h * 0.78f, -w * 0.02f, h * 0.94f, w * 0.14f, h * 1.05f);
        drawSatinRidge(c, ridgeB, w, rimHi, rimGlow, rim);

        // Key luminous ribbon passing directly behind the center Search pill & Dock!
        Path ridgeC = new Path();
        ridgeC.moveTo(w * 1.08f, h * 0.35f);
        ridgeC.cubicTo(w * 0.80f, h * 0.56f, w * 0.56f, h * 0.74f, w * 0.43f, h * 1.05f);
        drawSatinRidge(c, ridgeC, w, rimHi, rimGlow, rim);

        Path ridgeD = new Path();
        ridgeD.moveTo(w * 1.06f, h * 0.43f);
        ridgeD.cubicTo(w * 0.86f, h * 0.62f, w * 0.68f, h * 0.80f, w * 0.60f, h * 1.06f);
        drawSatinRidge(c, ridgeD, w, rimGlow, bgLight, rim);

        if (dither) applyMicroDither(bmp);
        return bmp;
    }

    private static void drawSatinRidge(Canvas c, Path path, int w, int coreCol, int haloCol, Paint rim) {
        int hRgb = haloCol & 0x00FFFFFF;
        int cRgb = coreCol & 0x00FFFFFF;
        rim.setStrokeWidth(w * 0.032f);
        rim.setColor((0x18 << 24) | hRgb);
        c.drawPath(path, rim);

        rim.setStrokeWidth(w * 0.011f);
        rim.setColor((0x44 << 24) | hRgb);
        c.drawPath(path, rim);

        rim.setStrokeWidth(w * 0.0042f);
        rim.setColor((0x96 << 24) | cRgb);
        c.drawPath(path, rim);

        rim.setStrokeWidth(Math.max(1.2f, w * 0.0018f));
        rim.setColor((0xD8 << 24) | cRgb);
        c.drawPath(path, rim);
    }

    /** Eliminates 8-bit gradient banding on deep dark OLED displays with ±1 LSB dither. */
    private static void applyMicroDither(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] pix = new int[w * h];
        bmp.getPixels(pix, 0, w, 0, 0, w, h);
        int seed = 0x517CC1B7;
        for (int i = 0; i < pix.length; i++) {
            seed = seed * 1664525 + 1013904223;
            int n = ((seed >>> 29) & 3) - 1; // -1, 0, +1, +2 biased tiny
            if (n == 2) n = 0;
            int c = pix[i];
            int r = Math.max(0, Math.min(255, ((c >> 16) & 0xFF) + n));
            int g = Math.max(0, Math.min(255, ((c >> 8) & 0xFF) + n));
            int b = Math.max(0, Math.min(255, (c & 0xFF) + n));
            pix[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        bmp.setPixels(pix, 0, w, 0, 0, w, h);
    }

    private static Bitmap fastBlur(Bitmap src, int downScale, int passes, int lumaLift) {
        int sw = Math.max(32, src.getWidth() / downScale);
        int sh = Math.max(56, src.getHeight() / downScale);
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        int[] pix = new int[sw * sh];
        int[] tmp = new int[sw * sh];
        small.getPixels(pix, 0, sw, 0, 0, sw, sh);
        int radius = 5;
        for (int p = 0; p < passes; p++) {
            boxBlurH(pix, tmp, sw, sh, radius);
            boxBlurV(tmp, pix, sw, sh, radius);
        }
        for (int i = 0; i < pix.length; i++) {
            int col = pix[i];
            int r = Math.min(255, ((col >> 16) & 0xFF) + lumaLift);
            int g = Math.min(255, ((col >> 8) & 0xFF) + lumaLift);
            int b = Math.min(255, (col & 0xFF) + lumaLift + 5);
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
