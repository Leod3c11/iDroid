// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * Crisp geometric vector Drawables drawn with Android Canvas/Path so every search bar,
 * settings badge, quick control button, and context menu item renders with sharp
 * monochromatic line art at 520+ dpi instead of mismatched system emojis.
 */
final class GlassGlyphs {
    enum Glyph {
        SEARCH, WIFI, BLUETOOTH, BATTERY, SETTINGS, TORCH,
        APPEARANCE, WALLPAPER, GRID, WIDGETS, WEATHER, LABELS,
        HOME, DISPLAY, SOUND, APPS, RESET,
        PIN, UNPIN, FOLDER, HIDE, INFO, TRASH, PLUS, CHECK, CHEVRON,
        ARROW_LEFT, ARROW_RIGHT, CUSTOMIZE, PHONE_RING
    }

    private GlassGlyphs() { }

    static Drawable icon(Glyph glyph, int color, int sizePx) {
        return new GlyphDrawable(glyph, color, sizePx);
    }

    static Drawable inlineSearch(Context c, int color, float sizeDp) {
        int px = GlassTheme.dp(c, sizeDp);
        Drawable d = new GlyphDrawable(Glyph.SEARCH, color, px);
        d.setBounds(0, 0, px, px);
        return d;
    }

    private static final class GlyphDrawable extends Drawable {
        private final Glyph glyph;
        private final int sizePx;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        GlyphDrawable(Glyph glyph, int color, int sizePx) {
            this.glyph = glyph;
            this.sizePx = sizePx;
            stroke.setColor(color);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setColor(color);
            fill.setStyle(Paint.Style.FILL);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0) return;
            float ox = b.left + (b.width() - s) * 0.5f;
            float oy = b.top + (b.height() - s) * 0.5f;
            c.save();
            c.translate(ox, oy);
            stroke.setStrokeWidth(Math.max(1.5f, s * 0.095f));
            drawGlyph(c, s);
            c.restore();
        }

        private void drawGlyph(Canvas c, float s) {
            switch (glyph) {
                case SEARCH: {
                    float r = s * 0.28f;
                    float cx = s * 0.43f, cy = s * 0.43f;
                    c.drawCircle(cx, cy, r, stroke);
                    c.drawLine(cx + r * 0.72f, cy + r * 0.72f, s * 0.84f, s * 0.84f, stroke);
                    break;
                }
                case WIFI: {
                    float cx = s * 0.5f, cy = s * 0.76f;
                    c.drawCircle(cx, cy, s * 0.065f, fill);
                    for (int i = 1; i <= 3; i++) {
                        float r = s * (0.17f * i);
                        RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);
                        c.drawArc(oval, -135, 90, false, stroke);
                    }
                    break;
                }
                case BLUETOOTH: {
                    Path p = new Path();
                    p.moveTo(s * 0.30f, s * 0.32f);
                    p.lineTo(s * 0.70f, s * 0.68f);
                    p.lineTo(s * 0.50f, s * 0.86f);
                    p.lineTo(s * 0.50f, s * 0.14f);
                    p.lineTo(s * 0.70f, s * 0.32f);
                    p.lineTo(s * 0.30f, s * 0.68f);
                    c.drawPath(p, stroke);
                    break;
                }
                case BATTERY: {
                    RectF body = new RectF(s * 0.12f, s * 0.30f, s * 0.80f, s * 0.70f);
                    c.drawRoundRect(body, s * 0.10f, s * 0.10f, stroke);
                    RectF core = new RectF(s * 0.19f, s * 0.37f, s * 0.65f, s * 0.63f);
                    c.drawRoundRect(core, s * 0.05f, s * 0.05f, fill);
                    RectF tip = new RectF(s * 0.83f, s * 0.41f, s * 0.91f, s * 0.59f);
                    c.drawRoundRect(tip, s * 0.03f, s * 0.03f, fill);
                    break;
                }
                case SETTINGS: {
                    float cx = s * 0.5f, cy = s * 0.5f;
                    c.drawCircle(cx, cy, s * 0.16f, stroke);
                    c.drawCircle(cx, cy, s * 0.30f, stroke);
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4.0;
                        float x1 = cx + (float) Math.cos(a) * s * 0.32f;
                        float y1 = cy + (float) Math.sin(a) * s * 0.32f;
                        float x2 = cx + (float) Math.cos(a) * s * 0.42f;
                        float y2 = cy + (float) Math.sin(a) * s * 0.42f;
                        c.drawLine(x1, y1, x2, y2, stroke);
                    }
                    break;
                }
                case TORCH: {
                    Path head = new Path();
                    head.moveTo(s * 0.30f, s * 0.16f);
                    head.lineTo(s * 0.70f, s * 0.16f);
                    head.lineTo(s * 0.62f, s * 0.38f);
                    head.lineTo(s * 0.38f, s * 0.38f);
                    head.close();
                    c.drawPath(head, stroke);
                    RectF handle = new RectF(s * 0.40f, s * 0.38f, s * 0.60f, s * 0.86f);
                    c.drawRoundRect(handle, s * 0.06f, s * 0.06f, stroke);
                    c.drawCircle(s * 0.50f, s * 0.54f, s * 0.045f, fill);
                    break;
                }
                case APPEARANCE: {
                    float cx = s * 0.5f, cy = s * 0.5f, r = s * 0.34f;
                    c.drawCircle(cx, cy, r, stroke);
                    RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);
                    c.drawArc(oval, -90, 180, true, fill);
                    break;
                }
                case WALLPAPER: {
                    float cx = s * 0.5f, cy = s * 0.5f;
                    for (int i = 0; i < 6; i++) {
                        double a = i * Math.PI / 3.0;
                        float px = cx + (float) Math.cos(a) * s * 0.19f;
                        float py = cy + (float) Math.sin(a) * s * 0.19f;
                        c.drawCircle(px, py, s * 0.13f, stroke);
                    }
                    break;
                }
                case GRID: {
                    float g = s * 0.16f, w = s * 0.28f;
                    c.drawRoundRect(new RectF(g, g, g + w, g + w), s * 0.07f, s * 0.07f, fill);
                    c.drawRoundRect(new RectF(s - g - w, g, s - g, g + w), s * 0.07f, s * 0.07f, fill);
                    c.drawRoundRect(new RectF(g, s - g - w, g + w, s - g), s * 0.07f, s * 0.07f, fill);
                    c.drawRoundRect(new RectF(s - g - w, s - g - w, s - g, s - g), s * 0.07f, s * 0.07f, fill);
                    break;
                }
                case WIDGETS: {
                    c.drawRoundRect(new RectF(s * 0.14f, s * 0.16f, s * 0.86f, s * 0.48f), s * 0.09f, s * 0.09f, stroke);
                    c.drawRoundRect(new RectF(s * 0.14f, s * 0.58f, s * 0.46f, s * 0.84f), s * 0.08f, s * 0.08f, fill);
                    c.drawRoundRect(new RectF(s * 0.54f, s * 0.58f, s * 0.86f, s * 0.84f), s * 0.08f, s * 0.08f, stroke);
                    break;
                }
                case WEATHER: {
                    c.drawCircle(s * 0.62f, s * 0.34f, s * 0.15f, fill);
                    RectF cloud = new RectF(s * 0.16f, s * 0.48f, s * 0.80f, s * 0.78f);
                    c.drawRoundRect(cloud, s * 0.15f, s * 0.15f, fill);
                    c.drawCircle(s * 0.38f, s * 0.48f, s * 0.15f, fill);
                    break;
                }
                case LABELS: {
                    Path a = new Path();
                    a.moveTo(s * 0.22f, s * 0.76f);
                    a.lineTo(s * 0.50f, s * 0.22f);
                    a.lineTo(s * 0.78f, s * 0.76f);
                    c.drawPath(a, stroke);
                    c.drawLine(s * 0.33f, s * 0.58f, s * 0.67f, s * 0.58f, stroke);
                    break;
                }
                case HOME: {
                    Path roof = new Path();
                    roof.moveTo(s * 0.16f, s * 0.48f);
                    roof.lineTo(s * 0.50f, s * 0.18f);
                    roof.lineTo(s * 0.84f, s * 0.48f);
                    c.drawPath(roof, stroke);
                    RectF base = new RectF(s * 0.26f, s * 0.46f, s * 0.74f, s * 0.82f);
                    c.drawRoundRect(base, s * 0.06f, s * 0.06f, stroke);
                    break;
                }
                case DISPLAY: {
                    float cx = s * 0.5f, cy = s * 0.5f;
                    c.drawCircle(cx, cy, s * 0.18f, fill);
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4.0;
                        c.drawLine(cx + (float) Math.cos(a) * s * 0.28f,
                                cy + (float) Math.sin(a) * s * 0.28f,
                                cx + (float) Math.cos(a) * s * 0.39f,
                                cy + (float) Math.sin(a) * s * 0.39f, stroke);
                    }
                    break;
                }
                case SOUND: {
                    Path sp = new Path();
                    sp.moveTo(s * 0.20f, s * 0.40f);
                    sp.lineTo(s * 0.36f, s * 0.40f);
                    sp.lineTo(s * 0.56f, s * 0.22f);
                    sp.lineTo(s * 0.56f, s * 0.78f);
                    sp.lineTo(s * 0.36f, s * 0.60f);
                    sp.lineTo(s * 0.20f, s * 0.60f);
                    sp.close();
                    c.drawPath(sp, fill);
                    c.drawArc(new RectF(s * 0.54f, s * 0.34f, s * 0.76f, s * 0.66f), -50, 100, false, stroke);
                    c.drawArc(new RectF(s * 0.60f, s * 0.24f, s * 0.88f, s * 0.76f), -50, 100, false, stroke);
                    break;
                }
                case APPS: {
                    for (int r = 0; r < 3; r++) {
                        for (int col = 0; col < 3; col++) {
                            float cx = s * (0.25f + col * 0.25f);
                            float cy = s * (0.25f + r * 0.25f);
                            c.drawCircle(cx, cy, s * 0.065f, fill);
                        }
                    }
                    break;
                }
                case RESET: {
                    RectF oval = new RectF(s * 0.20f, s * 0.20f, s * 0.80f, s * 0.80f);
                    c.drawArc(oval, -60, 290, false, stroke);
                    Path tip = new Path();
                    tip.moveTo(s * 0.64f, s * 0.16f);
                    tip.lineTo(s * 0.80f, s * 0.28f);
                    tip.lineTo(s * 0.62f, s * 0.36f);
                    c.drawPath(tip, stroke);
                    break;
                }
                case PIN:
                case UNPIN: {
                    c.drawCircle(s * 0.50f, s * 0.36f, s * 0.18f, stroke);
                    c.drawLine(s * 0.50f, s * 0.54f, s * 0.50f, s * 0.84f, stroke);
                    if (glyph == Glyph.UNPIN) {
                        c.drawLine(s * 0.22f, s * 0.22f, s * 0.78f, s * 0.78f, stroke);
                    }
                    break;
                }
                case FOLDER: {
                    Path p = new Path();
                    p.moveTo(s * 0.16f, s * 0.30f);
                    p.lineTo(s * 0.42f, s * 0.30f);
                    p.lineTo(s * 0.50f, s * 0.38f);
                    p.lineTo(s * 0.84f, s * 0.38f);
                    p.lineTo(s * 0.84f, s * 0.76f);
                    p.lineTo(s * 0.16f, s * 0.76f);
                    p.close();
                    c.drawPath(p, stroke);
                    break;
                }
                case HIDE: {
                    c.drawCircle(s * 0.5f, s * 0.5f, s * 0.34f, stroke);
                    c.drawLine(s * 0.32f, s * 0.5f, s * 0.68f, s * 0.5f, stroke);
                    break;
                }
                case INFO: {
                    c.drawCircle(s * 0.5f, s * 0.5f, s * 0.35f, stroke);
                    c.drawCircle(s * 0.5f, s * 0.33f, s * 0.045f, fill);
                    c.drawLine(s * 0.5f, s * 0.45f, s * 0.5f, s * 0.68f, stroke);
                    break;
                }
                case TRASH: {
                    c.drawLine(s * 0.22f, s * 0.30f, s * 0.78f, s * 0.30f, stroke);
                    c.drawLine(s * 0.40f, s * 0.20f, s * 0.60f, s * 0.20f, stroke);
                    Path bin = new Path();
                    bin.moveTo(s * 0.28f, s * 0.30f);
                    bin.lineTo(s * 0.33f, s * 0.80f);
                    bin.lineTo(s * 0.67f, s * 0.80f);
                    bin.lineTo(s * 0.72f, s * 0.30f);
                    c.drawPath(bin, stroke);
                    break;
                }
                case PLUS: {
                    c.drawLine(s * 0.50f, s * 0.22f, s * 0.50f, s * 0.78f, stroke);
                    c.drawLine(s * 0.22f, s * 0.50f, s * 0.78f, s * 0.50f, stroke);
                    break;
                }
                case CHECK: {
                    Path p = new Path();
                    p.moveTo(s * 0.22f, s * 0.52f);
                    p.lineTo(s * 0.42f, s * 0.72f);
                    p.lineTo(s * 0.78f, s * 0.30f);
                    c.drawPath(p, stroke);
                    break;
                }
                case CHEVRON: {
                    Path p = new Path();
                    p.moveTo(s * 0.36f, s * 0.24f);
                    p.lineTo(s * 0.64f, s * 0.50f);
                    p.lineTo(s * 0.36f, s * 0.76f);
                    c.drawPath(p, stroke);
                    break;
                }
                case ARROW_LEFT: {
                    Path p = new Path();
                    p.moveTo(s * 0.58f, s * 0.24f);
                    p.lineTo(s * 0.30f, s * 0.50f);
                    p.lineTo(s * 0.58f, s * 0.76f);
                    c.drawPath(p, stroke);
                    break;
                }
                case ARROW_RIGHT: {
                    Path p = new Path();
                    p.moveTo(s * 0.42f, s * 0.24f);
                    p.lineTo(s * 0.70f, s * 0.50f);
                    p.lineTo(s * 0.42f, s * 0.76f);
                    c.drawPath(p, stroke);
                    break;
                }
                case CUSTOMIZE: {
                    Path star = new Path();
                    float cx = s * 0.5f, cy = s * 0.5f;
                    star.moveTo(cx, s * 0.14f);
                    star.quadTo(cx, cy, s * 0.86f, cy);
                    star.quadTo(cx, cy, cx, s * 0.86f);
                    star.quadTo(cx, cy, s * 0.14f, cy);
                    star.quadTo(cx, cy, cx, s * 0.14f);
                    star.close();
                    c.drawPath(star, fill);
                    break;
                }
                case PHONE_RING:
                default:
                    c.drawCircle(s * 0.5f, s * 0.5f, s * 0.32f, stroke);
                    break;
            }
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); fill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
