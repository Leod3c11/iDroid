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
import android.util.LruCache;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Clean-room Liquid Glass aesthetic primitives: multi-layer translucent cards with specular
 * rim highlights, continuous squircle icon masking, LRU icon caching, and 120 Hz spring touch
 * feedback. Uses Android RenderEffect blur on API 31+ where supported.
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
    final int scrimColor;

    private final float density;
    private static final LruCache<String, Bitmap> ICON_CACHE = new LruCache<>(256);

    GlassTheme(Context c, int styleMode) {
        this.density = c.getResources().getDisplayMetrics().density;
        if (styleMode == STYLE_DARK) {
            this.dark = true;
        } else if (styleMode == STYLE_LIGHT) {
            this.dark = false;
        } else {
            int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            this.dark = (night == Configuration.UI_MODE_NIGHT_YES);
        }
        this.textPrimary = dark ? 0xF5FFFFFF : 0xF0111827;
        this.textSecondary = dark ? 0xB8E5E7EB : 0xB3374151;
        this.accentBlue = dark ? 0xFF38BDF8 : 0xFF007AFF;
        this.accentGreen = dark ? 0xFF34D399 : 0xFF30D158;
        this.accentCoral = 0xFFFF453A;
        this.accentAmber = 0xFFFF9F0A;
        this.scrimColor = dark ? 0xA8090D16 : 0x99EBF0F8;
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    float dpf(float v) {
        return v * density;
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    Drawable cardDrawable(float radiusDp) {
        return new GlassDrawable(dpf(radiusDp), dark, false, 1.0f);
    }

    Drawable dockDrawable(float radiusDp) {
        return new GlassDrawable(dpf(radiusDp), dark, true, 1.15f);
    }

    Drawable pillDrawable() {
        return new GlassDrawable(dpf(999), dark, false, 0.95f);
    }

    Drawable modalDrawable(float radiusDp) {
        return new GlassDrawable(dpf(radiusDp), dark, true, 1.45f);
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

    /**
     * Renders an Android app icon into a crisp continuous squircle bitmap with full-bleed
     * adaptive icon expansion and a subtle specular glass rim.
     */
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
                // 108dp canvas / 72dp safe zone = 1.5x expansion fills the square full-bleed.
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
                int inset = Math.max(2, sizePx / 16);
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

        // Subtle glass specular rim along the top edge of the squircle.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.2f, sizePx * 0.018f));
        rim.setShader(new LinearGradient(0, 0, 0, sizePx,
                0x52FFFFFF, 0x18000000, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, rim);

        src.recycle();
        ICON_CACHE.put(cacheKey, out);
        return out;
    }

    /** Continuous squircle (superellipse n≈4.6) approximating smooth corner curvature. */
    static Path buildSquirclePath(float w, float h) {
        Path p = new Path();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float rx = w * 0.495f;
        float ry = h * 0.495f;
        final int steps = 72;
        final double exp = 2.0 / 4.6;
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

    /** Crisp spring press feedback for icons and glass buttons. */
    static void attachSpringFeedback(View v) {
        final OvershootInterpolator spring = new OvershootInterpolator(2.2f);
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.90f).scaleY(0.90f).setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(spring).start();
                    break;
            }
            return false;
        });
    }

    /** Multi-layer translucent glass panel with vertical sheen and directional specular rim. */
    static final class GlassDrawable extends Drawable {
        private final float radius;
        private final boolean dark;
        private final boolean dense;
        private final float opacityBoost;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF strokeRect = new RectF();

        GlassDrawable(float radius, boolean dark, boolean dense, float opacityBoost) {
            this.radius = radius;
            this.dark = dark;
            this.dense = dense;
            this.opacityBoost = opacityBoost;
            rimPaint.setStyle(Paint.Style.STROKE);
        }

        private int withAlpha(int rgb, float alpha) {
            int a = Math.max(0, Math.min(255, Math.round(alpha * opacityBoost * 255f)));
            return (a << 24) | (rgb & 0x00FFFFFF);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            rect.set(b);
            float stroke = Math.max(1.5f, Math.min(3f, b.height() * 0.01f));
            rimPaint.setStrokeWidth(stroke);
            strokeRect.set(b.left + stroke * 0.5f, b.top + stroke * 0.5f,
                    b.right - stroke * 0.5f, b.bottom - stroke * 0.5f);

            int topFill = dark
                    ? withAlpha(0x1E2636, dense ? 0.64f : 0.48f)
                    : withAlpha(0xF8FAFC, dense ? 0.66f : 0.52f);
            int botFill = dark
                    ? withAlpha(0x111722, dense ? 0.72f : 0.56f)
                    : withAlpha(0xE2E8F0, dense ? 0.60f : 0.44f);
            fillPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                    topFill, botFill, Shader.TileMode.CLAMP));

            int sheenTop = dark ? 0x26FFFFFF : 0x58FFFFFF;
            int sheenMid = dark ? 0x05FFFFFF : 0x10FFFFFF;
            sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.top + b.height() * 0.55f,
                    sheenTop, sheenMid, Shader.TileMode.CLAMP));

            int rimTop = dark ? 0x5AFFFFFF : 0xB8FFFFFF;
            int rimBot = dark ? 0x1EFFFFFF : 0x3AFFFFFF;
            rimPaint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    rimTop, rimBot, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            float r = Math.min(radius, Math.min(rect.width(), rect.height()) * 0.5f);
            canvas.drawRoundRect(rect, r, r, fillPaint);
            canvas.drawRoundRect(rect, r, r, sheenPaint);
            canvas.drawRoundRect(strokeRect, r, r, rimPaint);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter colorFilter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
