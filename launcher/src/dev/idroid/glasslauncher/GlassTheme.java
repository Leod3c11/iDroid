// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * High-fidelity Liquid Glass rendering engine:
 * - On Android 13–17 (API 33+), drives {@link LiquidGlassShader} (GPU AGSL) for genuine optical
 *   Snell refraction, chromatic dispersion at curved bezels, and gyroscope-reactive Fresnel rim
 *   highlights on the Dock, Search pill, App Library cards, folders, widgets, and Clear Glass icons.
 * - Tracks live glass views weakly so tilt and horizontal parallax invalidate refraction in sync.
 * - Falls back seamlessly to window-aligned Canvas frosted glass on API 26–32 or system wallpaper.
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
    final boolean iconThemeEnabled;
    final int iconStyle;
    final int iconTint;

    private final float density;
    private final List<WeakReference<View>> liveGlassViews = new ArrayList<>();
    private static final LruCache<String, Bitmap> ICON_CACHE = new LruCache<>(360);

    GlassTheme(Context c, int styleMode, boolean iconThemeEnabled, int iconStyle, int iconTint) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.screenW = dm.widthPixels;
        this.screenH = dm.heightPixels;
        this.iconThemeEnabled = iconThemeEnabled;
        this.iconStyle = iconStyle;
        this.iconTint = iconTint;
        if (styleMode == STYLE_DARK) {
            this.dark = true;
        } else if (styleMode == STYLE_LIGHT) {
            this.dark = false;
        } else {
            int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            this.dark = (night == Configuration.UI_MODE_NIGHT_YES);
        }
        this.textPrimary = dark ? 0xF8FFFFFF : 0xF0111827;
        this.textSecondary = dark ? 0xAAE5E7EB : 0xB3374151;
        this.accentBlue = dark ? 0xFF0A84FF : 0xFF007AFF;
        this.accentGreen = 0xFF30D158;
        this.accentCoral = 0xFFFF453A;
        this.accentAmber = 0xFFFF9F0A;
        this.accentPurple = 0xFFBF5AF2;
        this.scrimColor = dark ? 0x99060912 : 0x8CE8EEF8;
    }

    int dp(float v) { return Math.round(v * density); }
    float dpf(float v) { return v * density; }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** Invalidates all attached Liquid Glass views when tilt or wallpaper parallax shifts. */
    void invalidateGlassSurfaces() {
        Iterator<WeakReference<View>> it = liveGlassViews.iterator();
        while (it.hasNext()) {
            View v = it.next().get();
            if (v == null) {
                it.remove();
            } else if (v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE) {
                v.invalidate();
            }
        }
    }

    private Drawable registerGlass(View host, float radiusDp, GlassKind kind) {
        if (host != null) liveGlassViews.add(new WeakReference<>(host));
        return new LiquidGlassDrawable(host, this, dpf(radiusDp), kind);
    }

    Drawable cardDrawable(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.FROSTED_CARD);
    }

    Drawable dockDrawable(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.DOCK);
    }

    Drawable pillDrawable(View host) {
        return registerGlass(host, 999f, GlassKind.PILL);
    }

    Drawable darkWidgetDrawable(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.DARK_WIDGET);
    }

    Drawable weatherWidgetDrawable(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.WEATHER_WIDGET);
    }

    Drawable modalDrawable(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.MODAL);
    }

    Drawable clearIconPlate(View host, float radiusDp) {
        return registerGlass(host, radiusDp, GlassKind.CLEAR_ICON);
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

    Bitmap renderThemedIcon(AppCatalog.AppItem item, Drawable raw, int sizePx) {
        GlassIconPack.Role role = iconThemeEnabled
                ? GlassIconPack.detectRole(item.pkg, item.labelLower)
                : GlassIconPack.Role.NONE;
        if (GlassIconPack.VIRTUAL_SETTINGS_PKG.equals(item.pkg)) role = GlassIconPack.Role.SETTINGS;
        if (GlassIconPack.isLiveIcon(role)) {
            return GlassIconPack.render(item.pkg, item.labelLower, raw, sizePx,
                    iconThemeEnabled, iconStyle, iconTint);
        }
        String cacheKey = item.id() + "@" + sizePx + ":" + iconThemeEnabled + ":" + iconStyle + ":" + iconTint;
        Bitmap cached = ICON_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap rendered = GlassIconPack.render(item.pkg, item.labelLower, raw, sizePx,
                iconThemeEnabled, iconStyle, iconTint);
        ICON_CACHE.put(cacheKey, rendered);
        return rendered;
    }

    /**
     * Binds a themed icon bitmap to an ImageView and attaches a refractive Liquid Glass plate
     * when Clear Glass finish is active (full AGSL for primary icons, lightweight frosted crystal
     * plate for tiny folder/library mini tiles to stay locked at 120 Hz).
     */
    void bindIconView(ImageView iv, AppCatalog.AppItem item, Drawable raw, int sizePx) {
        iv.setImageBitmap(renderThemedIcon(item, raw, sizePx));
        if (iconStyle == GlassIconPack.ICON_STYLE_CLEAR_GLASS) {
            if (sizePx >= dp(40)) {
                iv.setBackground(clearIconPlate(iv, sizePx * 0.225f / dpf(1f)));
            } else {
                GradientDrawable miniGlass = new GradientDrawable();
                miniGlass.setColor(dark ? 0x3A2E3852 : 0x54FFFFFF);
                miniGlass.setCornerRadius(sizePx * 0.225f);
                miniGlass.setStroke(Math.max(1, dp(0.6f)), 0x7AFFFFFF);
                iv.setBackground(miniGlass);
            }
        } else {
            iv.setBackground(null);
        }
    }

    /** Continuous squircle (superellipse n=4.8) matching organic continuous corner curvature. */
    static Path buildSquirclePath(float w, float h) {
        Path p = new Path();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float rx = w * 0.494f;
        float ry = h * 0.494f;
        final int steps = 84;
        final double exp = 2.0 / 4.8;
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
        final OvershootInterpolator spring = new OvershootInterpolator(2.0f);
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.90f).scaleY(0.90f).setDuration(80).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(spring).start();
                    break;
            }
            return false;
        });
    }

    enum GlassKind { FROSTED_CARD, DOCK, PILL, DARK_WIDGET, WEATHER_WIDGET, MODAL, CLEAR_ICON }

    /**
     * Liquid Glass surface drawable: runs real-time GPU AGSL refraction + chromatic bezel
     * dispersion + Fresnel specular lighting when available, with a crisp Canvas fallback.
     */
    static final class LiquidGlassDrawable extends Drawable {
        private final View host;
        private final GlassTheme theme;
        private final float radius;
        private final GlassKind kind;
        private final LiquidGlassShader.Instance agsl;

        // Canvas fallback resources (API 26-32 or system wallpaper mode).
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

        private int tintTopArgb, tintBotArgb;
        private float refractPx, dispPx, blurMix, rimBoost;
        private boolean useHeavyBlur;

        LiquidGlassDrawable(View host, GlassTheme theme, float radius, GlassKind kind) {
            this.host = host;
            this.theme = theme;
            this.radius = radius;
            this.kind = kind;
            this.agsl = (kind != GlassKind.WEATHER_WIDGET && LiquidGlassShader.isSupported())
                    ? new LiquidGlassShader.Instance() : null;
            rimPaint.setStyle(Paint.Style.STROKE);
            configureParams();
        }

        private void configureParams() {
            switch (kind) {
                case DOCK:
                    tintTopArgb = theme.dark ? 0x26283148 : 0x4EFFFFFF;
                    tintBotArgb = theme.dark ? 0x32161B2A : 0x3AE2E8F0;
                    refractPx = theme.dpf(20f);
                    dispPx = theme.dpf(2.1f);
                    blurMix = 0.52f;
                    rimBoost = 0.72f;
                    useHeavyBlur = false;
                    break;
                case PILL:
                    tintTopArgb = theme.dark ? 0x2A2B354D : 0x56FFFFFF;
                    tintBotArgb = theme.dark ? 0x341B2133 : 0x44DCE4F0;
                    refractPx = theme.dpf(18f);
                    dispPx = theme.dpf(1.9f);
                    blurMix = 0.42f;
                    rimBoost = 0.76f;
                    useHeavyBlur = false;
                    break;
                case CLEAR_ICON:
                    tintTopArgb = theme.dark ? 0x2A323D58 : 0x5CFFFFFF;
                    tintBotArgb = theme.dark ? 0x381D2436 : 0x46E2E8F0;
                    refractPx = theme.dpf(14f);
                    dispPx = theme.dpf(1.6f);
                    blurMix = 0.36f;
                    rimBoost = 0.85f;
                    useHeavyBlur = false;
                    break;
                case DARK_WIDGET:
                    tintTopArgb = 0xD81E2024;
                    tintBotArgb = 0xE6111215;
                    refractPx = theme.dpf(12f);
                    dispPx = theme.dpf(1.1f);
                    blurMix = 0.92f;
                    rimBoost = 0.42f;
                    useHeavyBlur = true;
                    break;
                case WEATHER_WIDGET:
                    tintTopArgb = 0xE84C86C0;
                    tintBotArgb = 0xF03D6FA6;
                    refractPx = 0f;
                    dispPx = 0f;
                    blurMix = 1f;
                    rimBoost = 0.55f;
                    useHeavyBlur = true;
                    break;
                case MODAL:
                    tintTopArgb = theme.dark ? 0xAE1D2335 : 0xC6F4F7FC;
                    tintBotArgb = theme.dark ? 0xC2131724 : 0xB6E4ECF6;
                    refractPx = theme.dpf(16f);
                    dispPx = theme.dpf(1.6f);
                    blurMix = 0.94f;
                    rimBoost = 0.65f;
                    useHeavyBlur = true;
                    break;
                case FROSTED_CARD:
                default:
                    tintTopArgb = theme.dark ? 0x2A2A344D : 0x50FFFFFF;
                    tintBotArgb = theme.dark ? 0x361B2234 : 0x3CE2E8F0;
                    refractPx = theme.dpf(15f);
                    dispPx = theme.dpf(1.5f);
                    blurMix = 0.84f;
                    rimBoost = 0.66f;
                    useHeavyBlur = true;
                    break;
            }
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            rect.set(b);
            float stroke = Math.max(1.5f, theme.dpf(1.0f));
            rimPaint.setStrokeWidth(stroke);
            strokeRect.set(b.left + stroke * 0.5f, b.top + stroke * 0.5f,
                    b.right - stroke * 0.5f, b.bottom - stroke * 0.5f);

            tintPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                    tintTopArgb, tintBotArgb, Shader.TileMode.CLAMP));
            sheenPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                    new int[] {0x28FFFFFF, 0x04FFFFFF, 0x18FFFFFF},
                    new float[] {0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            int rimTop = kind == GlassKind.WEATHER_WIDGET ? 0x86E0F2FE : 0x8CFFFFFF;
            int rimBot = kind == GlassKind.WEATHER_WIDGET ? 0x70BAE6FD : 0x5EFFFFFF;
            rimPaint.setShader(new LinearGradient(b.left, b.top, b.right * 0.2f, b.bottom,
                    new int[] {rimTop, 0x22FFFFFF, rimBot},
                    new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            float w = rect.width();
            float h = rect.height();
            float r = Math.min(radius, Math.min(w, h) * 0.5f);

            // Fast GPU AGSL path with genuine optical refraction + chromatic bezel dispersion!
            if (agsl != null && agsl.draw(canvas, host, w, h, theme.screenW, theme.screenH,
                    r, refractPx, dispPx, blurMix, rimBoost, tintTopArgb, tintBotArgb, useHeavyBlur)) {
                return;
            }

            // Fallback Canvas frosted path (for Weather card, system wallpaper, or API 26-32).
            Bitmap blur = useHeavyBlur ? LiquidWallpaper.heavyBlurred() : LiquidWallpaper.blurred();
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
                shaderMatrix.postTranslate(-loc[0] + LiquidGlassShader.parallaxX(),
                        -loc[1] + LiquidGlassShader.parallaxY());
                bmpShader.setLocalMatrix(shaderMatrix);
                backdropPaint.setAlpha(kind == GlassKind.DARK_WIDGET ? 175 : 235);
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
