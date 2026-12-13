// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * High-fidelity Liquid Glass rendering engine:
 * - True frosted backdrop refraction: each glass surface samples the exact window-aligned
 *   region of {@link LiquidWallpaper#blurred()} behind it (falling back gracefully when the
 *   Android system wallpaper is chosen).
 * - Multi-layer directional specular lens rim (crisp top-left & bottom-right highlights).
 * - Continuous superellipse squircle icon masking with subtle top specular sheen.
 * - Crisp 120 Hz spring press feedback & jiggle edit-mode animation helpers.
 */
final class GlassTheme {
    static final int STYLE_AUTO = 0;
    static final int STYLE_DARK = 1;
    static final int STYLE_LIGHT = 2;

    final boolean dark;
    final int textPrimary;
    final int textSecondary;
    final int accentBlue;
    final int accentGreen;
    final int accentCoral;
    final int accentAmber;
    final int accentPurple;
    final int scrimColor;
    final int screenW;
    final int screenH;

    private final float density;
    private static final LruCache<String, Bitmap> ICON_CACHE = new LruCache<>(320);

    GlassTheme(Context c, int styleMode) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.screenW = dm.widthPixels;
        this.screenH = dm.heightPixels;
        if (styleMode == STYLE_DARK) {
            this.dark = true;
        } else if (styleMode == STYLE_LIGHT) {
            this.dark = false;
        } else {
            int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            this.dark = (night == Configuration.UI_MODE_NIGHT_YES);
        }
        this.textPrimary = dark ? 0xF7FFFFFF : 0xF0111827;
        this.textSecondary = dark ? 0xA8E5E7EB : 0xB3374151;
        this.accentBlue = dark ? 0xFF0A84FF : 0xFF007AFF;
        this.accentGreen = 0xFF30D158;
        this.accentCoral = 0xFFFF453A;
        this.accentAmber = 0xFFFF9F0A;
        this.accentPurple = 0xFFBF5AF2;
        this.scrimColor = dark ? 0x9E080B14 : 0x8CE8EEF8;
    }

    int dp(float v) { return Math.round(v * density); }
    float dpf(float v) { return v * density; }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** Translucent frosted card for App Library folders, widgets, and folders. */
    Drawable cardDrawable(View host, float radiusDp) {
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), GlassKind.FROSTED_CARD);
    }

    /** Ultra-translucent liquid lens dock matching the reference floating dock. */
    Drawable dockDrawable(View host, float radiusDp) {
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), GlassKind.DOCK);
    }

    /** Crisp translucent pill for Search, Edit, and App Library search bar. */
    Drawable pillDrawable(View host) {
        return new LiquidGlassDrawable(host, this, dpf(999), GlassKind.PILL);
    }

    /** Deep charcoal-glass card for dark Calendar & Today overview widgets. */
    Drawable darkWidgetDrawable(View host, float radiusDp) {
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), GlassKind.DARK_WIDGET);
    }

    /** Atmospheric sky-blue glass card for Weather widget. */
    Drawable weatherWidgetDrawable(View host, float radiusDp) {
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), GlassKind.WEATHER_WIDGET);
    }

    /** Denser modal glass card for Context Menu, Spotlight results, and open Folders. */
    Drawable modalDrawable(View host, float radiusDp) {
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), GlassKind.MODAL);
    }

    static void applyBackdropBlur(View target, float radiusPx) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (radiusPx > 0.5f) {
                target.setRenderEffect(RenderEffect.createBlurEffect(
                        radiusPx, radiusPx, Shader.TileMode.CLAMP));
            } else {
                target.setRenderEffect(null);
            }
        }
    }

    static void clearIconCache() {
        ICON_CACHE.evictAll();
    }

    Bitmap renderSquircleIcon(String key, Drawable raw, int sizePx) {
        String cacheKey = key + "@" + sizePx;
        Bitmap cached = ICON_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) return cached;

        Bitmap src = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(src);
        sc.drawColor(Color.WHITE);
        if (raw != null) {
            if (Build.VERSION.SDK_INT >= 26 && raw instanceof AdaptiveIconDrawable) {
                AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) raw;
                int bleed = sizePx / 4;
                Drawable bg = adaptive.getBackground();
                if (bg != null) {
                    bg.setBounds(-bleed, -bleed, sizePx + bleed, sizePx + bleed);
                    bg.draw(sc);
                }
                Drawable fg = adaptive.getForeground();
                if (fg != null) {
                    fg.setBounds(-bleed, -bleed, sizePx + bleed, sizePx + bleed);
                    fg.draw(sc);
                }
            } else {
                int inset = Math.max(1, sizePx / 20);
                raw.setBounds(inset, inset, sizePx - inset, sizePx - inset);
                raw.draw(sc);
            }
        }

        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        Path squircle = buildSquirclePath(sizePx, sizePx);

        Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        imgPaint.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, imgPaint);

        // Crisp subtle liquid-glass specular bevel around the squircle edge.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.2f, sizePx * 0.017f));
        rim.setShader(new LinearGradient(0, 0, sizePx * 0.3f, sizePx,
                new int[] {0x66FFFFFF, 0x10FFFFFF, 0x2AFFFFFF},
                new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, rim);

        src.recycle();
        ICON_CACHE.put(cacheKey, out);
        return out;
    }

    /** Continuous squircle (superellipse n=4.7) with organic continuous corner curvature. */
    static Path buildSquirclePath(float w, float h) {
        Path p = new Path();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float rx = w * 0.494f;
        float ry = h * 0.494f;
        final int steps = 80;
        final double exp = 2.0 / 4.7;
        for (int i = 0; i <= steps; i++) {
            double theta = (2.0 * Math.PI * i) / steps;
            double cos = Math.cos(theta);
            double sin = Math.sin(theta);
            float x = cx + (float) (Math.signum(cos) * Math.pow(Math.abs(cos), exp) * rx);
            float y = cy + (float) (Math.signum(sin) * Math.pow(Math.abs(sin), exp) * ry);
            if (i == 0) p.moveTo(x, y);
            else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    static void attachSpringFeedback(View v) {
        final OvershootInterpolator spring = new OvershootInterpolator(2.1f);
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.91f).scaleY(0.91f).setDuration(85).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(230).setInterpolator(spring).start();
                    break;
            }
            return false;
        });
    }

    enum GlassKind { FROSTED_CARD, DOCK, PILL, DARK_WIDGET, WEATHER_WIDGET, MODAL }

    /**
     * Window-aligned frosted glass drawable: projects the exact blurred region of the wallpaper
     * behind {@code host}, composites a translucent tint + subtle inner lens sheen, and strokes
     * a crisp specular rim that catches light on both top and bottom edges.
     */
    static final class LiquidGlassDrawable extends Drawable {
        private final View host;
        private final GlassTheme theme;
        private final float radius;
        private final GlassKind kind;
        private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF strokeRect = new RectF();
        private final Matrix shaderMatrix = new Matrix();
        private final int[] loc = new int[2];
        private Bitmap boundBmp;
        private BitmapShader bmpShader;

        LiquidGlassDrawable(View host, GlassTheme theme, float radius, GlassKind kind) {
            this.host = host;
            this.theme = theme;
            this.radius = radius;
            this.kind = kind;
            rimPaint.setStyle(Paint.Style.STROKE);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            rect.set(b);
            float stroke = Math.max(1.4f, theme.dpf(0.95f));
            rimPaint.setStrokeWidth(stroke);
            strokeRect.set(b.left + stroke * 0.5f, b.top + stroke * 0.5f,
                    b.right - stroke * 0.5f, b.bottom - stroke * 0.5f);

            switch (kind) {
                case DOCK:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            theme.dark ? 0x302A3044 : 0x62FFFFFF,
                            theme.dark ? 0x3C181C2A : 0x48E2E8F0, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            new int[] {0x2EFFFFFF, 0x04FFFFFF, 0x16FFFFFF},
                            new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.right * 0.15f, b.bottom,
                            new int[] {0x88FFFFFF, 0x24FFFFFF, 0x60FFFFFF},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
                case PILL:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            theme.dark ? 0x42283044 : 0x68FFFFFF,
                            theme.dark ? 0x4E1B2030 : 0x52DCE4F0, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            0x28FFFFFF, 0x06FFFFFF, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            new int[] {0x84FFFFFF, 0x2CFFFFFF, 0x5AFFFFFF},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
                case DARK_WIDGET:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            0xD8202226, 0xE8121316, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.top + b.height() * 0.45f,
                            0x18FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                            new int[] {0x54FFFFFF, 0x18FFFFFF, 0x34FFFFFF},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
                case WEATHER_WIDGET:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            0xE24C86C0, 0xEE3C6FA6, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            new int[] {0x26FFFFFF, 0x04FFFFFF, 0x20BAE6FD},
                            new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            new int[] {0x78E0F2FE, 0x22FFFFFF, 0x68BAE6FD},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
                case MODAL:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            theme.dark ? 0xC61D2232 : 0xD2F4F7FC,
                            theme.dark ? 0xD8131722 : 0xC4E5ECF6, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.top + b.height() * 0.4f,
                            0x26FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                            new int[] {0x7AFFFFFF, 0x22FFFFFF, 0x4EFFFFFF},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
                case FROSTED_CARD:
                default:
                    tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            theme.dark ? 0x46283046 : 0x62FFFFFF,
                            theme.dark ? 0x58191F30 : 0x4CE2E8F0, Shader.TileMode.CLAMP));
                    sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                            new int[] {0x26FFFFFF, 0x04FFFFFF, 0x14FFFFFF},
                            new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    rimPaint.setShader(new LinearGradient(b.left, b.top, b.right * 0.4f, b.bottom,
                            new int[] {0x78FFFFFF, 0x24FFFFFF, 0x52FFFFFF},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    break;
            }
        }

        @Override
        public void draw(Canvas canvas) {
            float r = Math.min(radius, Math.min(rect.width(), rect.height()) * 0.5f);

            // Sample true frosted blurred wallpaper behind this exact view position!
            Bitmap blur = (kind == GlassKind.DOCK || kind == GlassKind.PILL)
                    ? LiquidWallpaper.blurred()
                    : LiquidWallpaper.heavyBlurred();
            if (blur != null && !blur.isRecycled() && host != null
                    && kind != GlassKind.WEATHER_WIDGET && theme.screenW > 0 && theme.screenH > 0) {
                if (boundBmp != blur) {
                    boundBmp = blur;
                    bmpShader = new BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    backdropPaint.setShader(bmpShader);
                }
                host.getLocationInWindow(loc);
                float sx = (float) theme.screenW / blur.getWidth();
                float sy = (float) theme.screenH / blur.getHeight();
                shaderMatrix.reset();
                shaderMatrix.setScale(sx, sy);
                shaderMatrix.postTranslate(-loc[0], -loc[1]);
                bmpShader.setLocalMatrix(shaderMatrix);
                backdropPaint.setAlpha(kind == GlassKind.DARK_WIDGET ? 170 : 235);
                canvas.drawRoundRect(rect, r, r, backdropPaint);
            }

            canvas.drawRoundRect(rect, r, r, tintPaint);
            canvas.drawRoundRect(rect, r, r, sheenPaint);
            canvas.drawRoundRect(strokeRect, r, r, rimPaint);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter colorFilter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
