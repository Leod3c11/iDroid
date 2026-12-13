// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Clean-room studio-grade vector icon theme engine:
 * - Procedurally renders rich multi-layered icons with calibrated gradients, ambient shadows,
 *   multi-coated lens reflections, Multiply-blended rainbow petals, 60-tick live Analog Clock
 *   with numerals & ticking second hand, live localized Calendar, and 24-tooth metallic Settings.
 * - Supports 4 live finish modes across every app: Default, Dark, Clear Glass (transparent
 *   frosted glyph composited over live GPU {@link LiquidGlassShader} refraction!), and Tinted.
 */
final class GlassIconPack {
    static final int ICON_STYLE_DEFAULT = 0;
    static final int ICON_STYLE_DARK = 1;
    static final int ICON_STYLE_CLEAR_GLASS = 2;
    static final int ICON_STYLE_TINTED = 3;

    static final String VIRTUAL_SETTINGS_PKG = "dev.idroid.glasslauncher.settings";

    enum Role {
        NONE, PHONE, MESSAGES, BROWSER, CAMERA, PHOTOS, CALENDAR, CLOCK,
        MAIL, NOTES, MAPS, MUSIC, WEATHER, CALCULATOR, FILES, CONTACTS,
        SETTINGS, HEALTH, WALLET, STORE, VIDEO, GAMES, BOOKS, REMINDERS,
        COMPASS, RECORDER
    }

    private GlassIconPack() { }

    static Role detectRole(String pkg, String labelLower) {
        if (VIRTUAL_SETTINGS_PKG.equals(pkg)) return Role.SETTINGS;
        String p = (pkg + " " + labelLower).toLowerCase(Locale.ROOT);
        if (has(p, "dialer", "incallui", "telecom", "com.android.phone", "google.android.dialer", "telefone"))
            return Role.PHONE;
        if (has(p, "com.android.mms", "messaging", "google.android.apps.messaging", "mensagens"))
            return Role.MESSAGES;
        if (has(p, "chrome", "mi.globalbrowser", "sec.android.app.sbrowser", "firefox", "brave", "opera", "navegador", "browser"))
            return Role.BROWSER;
        if (has(p, "camera", "câmera", "opencamera", "gcam") && !has(p, "scanner"))
            return Role.CAMERA;
        if (has(p, "gallery", "photos", "galeria", "fotos") && !has(p, "editor", "photoedit"))
            return Role.PHOTOS;
        if (has(p, "calendar", "calendário", "agenda"))
            return Role.CALENDAR;
        if (has(p, "deskclock", "clock", "relógio", "alarm"))
            return Role.CLOCK;
        if (has(p, "gmail", "email", "mail", "outlook", "thunderbird"))
            return Role.MAIL;
        if (has(p, "notes", "keep", "notas", "notepad", "miui.notes"))
            return Role.NOTES;
        if (has(p, "maps", "mapas", "waze"))
            return Role.MAPS;
        if (has(p, "miui.player", "music", "música", "ytmusic", "applemusic"))
            return Role.MUSIC;
        if (has(p, "weather", "clima", "tempo", "miui.weather"))
            return Role.WEATHER;
        if (has(p, "calculator", "calculadora", "calc2"))
            return Role.CALCULATOR;
        if (has(p, "filemanager", "documentsui", "files", "arquivos", "meus arquivos"))
            return Role.FILES;
        if (has(p, "contacts", "contatos"))
            return Role.CONTACTS;
        if (has(p, "com.android.settings", "configurações", "ajustes"))
            return Role.SETTINGS;
        if (has(p, "health", "fitness", "saúde", "mi.health", "strava"))
            return Role.HEALTH;
        if (has(p, "wallet", "carteira", "mipay", "pay"))
            return Role.WALLET;
        if (has(p, "vending", "play store", "getapps", "mipicks"))
            return Role.STORE;
        if (has(p, "miui.video", "videos", "google.android.videos", "tv"))
            return Role.VIDEO;
        if (has(p, "playgames", "gamecenter", "games", "jogos"))
            return Role.GAMES;
        if (has(p, "books", "kindle", "livros", "reader"))
            return Role.BOOKS;
        if (has(p, "tasks", "todo", "reminders", "lembretes"))
            return Role.REMINDERS;
        if (has(p, "compass", "bússola"))
            return Role.COMPASS;
        if (has(p, "soundrecorder", "recorder", "gravador"))
            return Role.RECORDER;
        return Role.NONE;
    }

    static boolean isLiveIcon(Role role) {
        return role == Role.CLOCK || role == Role.CALENDAR;
    }

    static Bitmap render(String pkg, String labelLower, Drawable original, int sizePx,
                         boolean themeEnabled, int iconStyle, int tintAccent) {
        Role role = themeEnabled ? detectRole(pkg, labelLower) : Role.NONE;
        if (VIRTUAL_SETTINGS_PKG.equals(pkg)) role = Role.SETTINGS;

        // Render at 2x internal supersampling when small for ultra-crisp edges, else native px.
        int workSize = sizePx < 120 ? sizePx * 2 : sizePx;
        Bitmap content = Bitmap.createBitmap(workSize, workSize, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(content);

        boolean darkBase = iconStyle == ICON_STYLE_DARK
                || iconStyle == ICON_STYLE_CLEAR_GLASS
                || iconStyle == ICON_STYLE_TINTED;
        boolean adaptiveFgExtracted = false;
        if (role != Role.NONE) {
            drawStudioRole(cc, role, workSize, darkBase);
        } else {
            adaptiveFgExtracted = drawOriginalFullBleed(cc, original, workSize, iconStyle);
        }

        Bitmap styled = applyIconStyle(content, workSize, iconStyle, tintAccent,
                role != Role.NONE, adaptiveFgExtracted);
        if (styled != content) content.recycle();

        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        Path squircle = GlassTheme.buildSquirclePath(sizePx, sizePx);

        Bitmap finalSrc = (workSize == sizePx)
                ? styled
                : Bitmap.createScaledBitmap(styled, sizePx, sizePx, true);
        if (finalSrc != styled) styled.recycle();

        Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        imgPaint.setShader(new BitmapShader(finalSrc, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, imgPaint);

        // Top-to-bottom ultra-subtle liquid glass lens sheen over every icon.
        Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        sheen.setShader(new LinearGradient(0, 0, 0, sizePx * 0.48f,
                iconStyle == ICON_STYLE_CLEAR_GLASS ? 0x2CFFFFFF : 0x16FFFFFF,
                0x00FFFFFF, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, sheen);

        // Crisp specular liquid bevel rim around every squircle.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.3f, sizePx * (iconStyle == ICON_STYLE_CLEAR_GLASS ? 0.026f : 0.017f)));
        int rimTop = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0xC6FFFFFF : 0x6EFFFFFF;
        int rimMid = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0x3AFFFFFF : 0x12FFFFFF;
        int rimBot = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0x8EFFFFFF : 0x38FFFFFF;
        rim.setShader(new LinearGradient(0, 0, sizePx * 0.28f, sizePx,
                new int[] {rimTop, rimMid, rimBot}, new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, rim);

        finalSrc.recycle();
        return out;
    }

    /** Returns true if only an AdaptiveIconDrawable foreground layer was drawn on transparent canvas. */
    private static boolean drawOriginalFullBleed(Canvas c, Drawable raw, int s, int iconStyle) {
        boolean extractFg = (iconStyle == ICON_STYLE_CLEAR_GLASS || iconStyle == ICON_STYLE_TINTED);
        if (raw != null && Build.VERSION.SDK_INT >= 26 && raw instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) raw;
            Drawable fg = adaptive.getForeground();
            int bleed = s / 4;
            if (extractFg && fg != null) {
                fg.setBounds(-bleed, -bleed, s + bleed, s + bleed);
                fg.draw(c);
                return true;
            }
            c.drawColor(iconStyle == ICON_STYLE_DARK ? 0xFF1A1C24 : Color.WHITE);
            Drawable bg = adaptive.getBackground();
            if (bg != null) {
                bg.setBounds(-bleed, -bleed, s + bleed, s + bleed);
                bg.draw(c);
            }
            if (fg != null) {
                fg.setBounds(-bleed, -bleed, s + bleed, s + bleed);
                fg.draw(c);
            }
            return false;
        }
        c.drawColor(iconStyle == ICON_STYLE_DARK ? 0xFF1A1C24 : Color.WHITE);
        if (raw == null) return false;
        int inset = Math.max(2, s / 16);
        raw.setBounds(inset, inset, s - inset, s - inset);
        raw.draw(c);
        return false;
    }

    private static Bitmap applyIconStyle(Bitmap src, int s, int iconStyle, int tintAccent,
                                         boolean isThemed, boolean adaptiveFgOnly) {
        if (iconStyle == ICON_STYLE_DEFAULT) return src;
        if (iconStyle == ICON_STYLE_DARK && isThemed) return src;

        Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (iconStyle == ICON_STYLE_DARK) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix cm = new ColorMatrix(new float[] {
                    0.82f, 0, 0, 0, -14,
                    0, 0.82f, 0, 0, -14,
                    0, 0, 0.86f, 0, -10,
                    0, 0, 0, 1, 0
            });
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);
            return out;
        }
        if (iconStyle == ICON_STYLE_CLEAR_GLASS) {
            // Etched frosted crystal glyph over the live GPU-refracting clearIconPlate!
            Paint mono = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix crystal;
            if (adaptiveFgOnly) {
                // Transparent adaptive background stays crystal clear; foreground turns silver-white ice.
                crystal = new ColorMatrix(new float[] {
                        0.12f, 0.14f, 0.06f, 0, 198,
                        0.12f, 0.14f, 0.06f, 0, 204,
                        0.12f, 0.14f, 0.08f, 0, 220,
                        0, 0, 0, 0.90f, 0
                });
            } else if (isThemed) {
                // Dark studio tile dissolves to clear glass; luminous foreground glyph gleams like ice.
                crystal = new ColorMatrix(new float[] {
                        0.08f, 0.08f, 0.08f, 0, 222,
                        0.08f, 0.08f, 0.08f, 0, 230,
                        0.08f, 0.08f, 0.10f, 0, 245,
                        0.44f, 0.56f, 0.22f, 0, -28
                });
            } else {
                // Legacy non-adaptive icons: luminous frosted monochrome silhouette.
                crystal = new ColorMatrix(new float[] {
                        0.28f, 0.34f, 0.14f, 0, 96,
                        0.28f, 0.34f, 0.14f, 0, 102,
                        0.28f, 0.34f, 0.18f, 0, 114,
                        0.24f, 0.32f, 0.14f, 0.26f, 0
                });
            }
            mono.setColorFilter(new ColorMatrixColorFilter(crystal));
            c.drawBitmap(src, 0, 0, mono);
            return out;
        }
        // ICON_STYLE_TINTED: deep obsidian glass tile with vivid Multiply-tinted monochrome glyph.
        if (adaptiveFgOnly) {
            fillGrad(c, s, 0xFF202430, 0xFF10131C);
            Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            fg.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(new float[] {
                    0.16f, 0.18f, 0.08f, 0, 168,
                    0.16f, 0.18f, 0.08f, 0, 174,
                    0.16f, 0.18f, 0.08f, 0, 186,
                    0, 0, 0, 0.96f, 0
            })));
            c.drawBitmap(src, 0, 0, fg);
        } else {
            Paint tinted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix gray = new ColorMatrix();
            gray.setSaturation(0f);
            ColorMatrix contrast = new ColorMatrix(new float[] {
                    1.25f, 0, 0, 0, -8,
                    0, 1.25f, 0, 0, -8,
                    0, 0, 1.25f, 0, -8,
                    0, 0, 0, 1f, 0
            });
            gray.postConcat(contrast);
            tinted.setColorFilter(new ColorMatrixColorFilter(gray));
            c.drawBitmap(src, 0, 0, tinted);
        }

        int r = Math.min(255, Math.round(Color.red(tintAccent) * 1.15f + 22));
        int g = Math.min(255, Math.round(Color.green(tintAccent) * 1.15f + 22));
        int b = Math.min(255, Math.round(Color.blue(tintAccent) * 1.15f + 22));
        Paint mul = new Paint(Paint.ANTI_ALIAS_FLAG);
        mul.setColor(Color.rgb(r, g, b));
        mul.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY));
        c.drawRect(0, 0, s, s, mul);
        return out;
    }

    // ---- Studio-grade procedural vector artwork ----

    private static void drawStudioRole(Canvas c, Role role, int s, boolean dark) {
        switch (role) {
            case PHONE:
                fillGrad(c, s, dark ? 0xFF1D2028 : 0xFF68F785, dark ? 0xFF0F1117 : 0xFF18C947);
                drawHandset(c, s, dark ? 0xFF39EC68 : 0xFFFFFFFF);
                break;
            case MESSAGES:
                fillGrad(c, s, dark ? 0xFF1D2028 : 0xFF68F785, dark ? 0xFF0F1117 : 0xFF18C947);
                drawSpeechBubble(c, s, dark ? 0xFF39EC68 : 0xFFFFFFFF);
                break;
            case BROWSER:
                fillGrad(c, s, dark ? 0xFF1D2028 : 0xFFFFFFFF, dark ? 0xFF101218 : 0xFFEBEFF5);
                drawStudioCompass(c, s, 0xFF42C3FF, 0xFF0968F6);
                break;
            case CAMERA:
                fillGrad(c, s, dark ? 0xFF282B34 : 0xFFECEEF3, dark ? 0xFF14161C : 0xFFAEB3BC);
                drawStudioCamera(c, s);
                break;
            case PHOTOS:
                fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFFFFFFFF, dark ? 0xFF101218 : 0xFFF3F5F9);
                drawStudioPhotos(c, s);
                break;
            case CALENDAR:
                drawLiveCalendar(c, s, dark);
                break;
            case CLOCK:
                drawLiveClock(c, s, dark);
                break;
            case MAIL:
                fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFF34B5FF, dark ? 0xFF101218 : 0xFF0B67F5);
                drawStudioMail(c, s, dark);
                break;
            case NOTES:
                drawStudioNotes(c, s, dark);
                break;
            case MAPS:
                drawStudioMaps(c, s);
                break;
            case MUSIC:
                // Crisp pearlescent white base with glossy dark double eighth-note (matching Dock ref!).
                fillGrad(c, s, dark ? 0xFF1E1F26 : 0xFFFFFFFF, dark ? 0xFF101116 : 0xFFECEFF4);
                drawStudioMusic(c, s, dark);
                break;
            case WEATHER:
                fillGrad(c, s, dark ? 0xFF162238 : 0xFF44AEFF, dark ? 0xFF0D1426 : 0xFF1A64DB);
                drawStudioWeather(c, s);
                break;
            case CALCULATOR:
                fillGrad(c, s, 0xFF2E3038, 0xFF15161B);
                drawStudioCalculator(c, s);
                break;
            case FILES:
                fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFFFFFFFF, dark ? 0xFF101218 : 0xFFEDF1F7);
                drawStudioFiles(c, s);
                break;
            case CONTACTS:
                drawStudioContacts(c, s, dark);
                break;
            case SETTINGS:
                fillGrad(c, s, dark ? 0xFF282B32 : 0xFFA6AAB3, dark ? 0xFF131419 : 0xFF6B6F78);
                drawStudioGears(c, s);
                break;
            case HEALTH:
                fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFFFFFFFF, dark ? 0xFF101218 : 0xFFF4F6FA);
                drawStudioHeart(c, s);
                break;
            case WALLET:
                fillGrad(c, s, 0xFF272930, 0xFF121317);
                drawStudioWallet(c, s);
                break;
            case STORE:
                fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFF2FA9FF, dark ? 0xFF101218 : 0xFF0064E5);
                drawStudioStore(c, s, dark ? 0xFF32AEFF : 0xFFFFFFFF);
                break;
            case VIDEO:
                fillGrad(c, s, 0xFF252830, 0xFF0E1015);
                drawStudioPlay(c, s);
                break;
            case GAMES:
                fillGrad(c, s, dark ? 0xFF221A1C : 0xFFFF5242, dark ? 0xFF120D0E : 0xFFE62020);
                drawStudioRocket(c, s);
                break;
            case BOOKS:
                fillGrad(c, s, dark ? 0xFF241D14 : 0xFFFFAA1D, dark ? 0xFF130F0A : 0xFFFF6D00);
                drawStudioBook(c, s);
                break;
            case REMINDERS:
                drawStudioReminders(c, s, dark);
                break;
            case COMPASS:
                fillGrad(c, s, 0xFF24262E, 0xFF101116);
                drawStudioCompass(c, s, 0xFF2E323C, 0xFF171920);
                break;
            case RECORDER:
                fillGrad(c, s, 0xFF24262E, 0xFF101116);
                drawStudioWaveform(c, s);
                break;
            default:
                fillGrad(c, s, 0xFF2D3548, 0xFF161B26);
                break;
        }
    }

    private static void fillGrad(Canvas c, int s, int top, int bot) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s, top, bot, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);
    }

    /** Organic curved Bézier telephone handset with soft ambient drop shadow. */
    private static void drawHandset(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, s * 0.18f, 0, s * 0.84f,
                color, blendColor(color, 0xFFDCECE2, 0.14f), Shader.TileMode.CLAMP));
        p.setShadowLayer(s * 0.045f, 0, s * 0.025f, 0x38000000);

        Path h = new Path();
        h.moveTo(s * 0.34f, s * 0.20f);
        h.cubicTo(s * 0.38f, s * 0.19f, s * 0.43f, s * 0.24f, s * 0.45f, s * 0.31f);
        h.cubicTo(s * 0.47f, s * 0.36f, s * 0.44f, s * 0.40f, s * 0.41f, s * 0.43f);
        h.cubicTo(s * 0.45f, s * 0.50f, s * 0.50f, s * 0.55f, s * 0.57f, s * 0.59f);
        h.cubicTo(s * 0.60f, s * 0.56f, s * 0.64f, s * 0.53f, s * 0.69f, s * 0.55f);
        h.cubicTo(s * 0.76f, s * 0.57f, s * 0.81f, s * 0.62f, s * 0.80f, s * 0.66f);
        h.cubicTo(s * 0.79f, s * 0.76f, s * 0.71f, s * 0.82f, s * 0.62f, s * 0.80f);
        h.cubicTo(s * 0.42f, s * 0.76f, s * 0.24f, s * 0.58f, s * 0.20f, s * 0.38f);
        h.cubicTo(s * 0.18f, s * 0.29f, s * 0.24f, s * 0.21f, s * 0.34f, s * 0.20f);
        h.close();
        c.drawPath(h, p);
    }

    private static void drawSpeechBubble(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, s * 0.18f, 0, s * 0.82f,
                color, blendColor(color, 0xFFDCEEE2, 0.14f), Shader.TileMode.CLAMP));
        p.setShadowLayer(s * 0.045f, 0, s * 0.025f, 0x35000000);
        c.drawOval(new RectF(s * 0.17f, s * 0.21f, s * 0.83f, s * 0.74f), p);
        p.clearShadowLayer();
        Path tail = new Path();
        tail.moveTo(s * 0.30f, s * 0.66f);
        tail.cubicTo(s * 0.29f, s * 0.74f, s * 0.24f, s * 0.80f, s * 0.20f, s * 0.81f);
        tail.cubicTo(s * 0.29f, s * 0.81f, s * 0.39f, s * 0.76f, s * 0.44f, s * 0.71f);
        tail.close();
        c.drawPath(tail, p);
    }

    /** 48-tick radial compass dial with 3D two-facet shadowed needle. */
    private static void drawStudioCompass(Canvas c, int s, int top, int bot) {
        float cx = s * 0.5f, cy = s * 0.5f, r = s * 0.415f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(s * 0.03f, 0, s * 0.015f, 0x2A000000);
        p.setShader(new RadialGradient(cx, cy - r * 0.25f, r * 1.25f, top, bot, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
        p.clearShadowLayer();
        p.setShader(null);

        Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        tick.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 48; i++) {
            double a = i * Math.PI / 24.0;
            boolean major = (i % 4 == 0);
            tick.setColor(major ? 0xE6FFFFFF : 0x80FFFFFF);
            tick.setStrokeWidth(s * (major ? 0.016f : 0.009f));
            float r1 = r * (major ? 0.75f : 0.83f);
            float r2 = r * 0.92f;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, tick);
        }

        // 3D two-tone faceted needle rotated 43 deg.
        c.save();
        c.rotate(43f, cx, cy);
        Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
        sh.setColor(0x45000000);
        Path fullShadow = new Path();
        fullShadow.moveTo(cx, cy - r * 0.74f + s * 0.02f);
        fullShadow.lineTo(cx + r * 0.145f, cy + s * 0.02f);
        fullShadow.lineTo(cx, cy + r * 0.74f + s * 0.02f);
        fullShadow.lineTo(cx - r * 0.145f, cy + s * 0.02f);
        fullShadow.close();
        c.drawPath(fullShadow, sh);

        // North red half (left brighter, right deeper).
        drawTriangle(c, cx, cy - r * 0.74f, cx, cy, cx - r * 0.14f, cy, 0xFFFF4D40);
        drawTriangle(c, cx, cy - r * 0.74f, cx + r * 0.14f, cy, cx, cy, 0xFFD92B20);
        // South white half (left crisp white, right cool silver).
        drawTriangle(c, cx, cy + r * 0.74f, cx - r * 0.14f, cy, cx, cy, 0xFFFFFFFF);
        drawTriangle(c, cx, cy + r * 0.74f, cx, cy, cx + r * 0.14f, cy, 0xFFD0D8E6);
        c.restore();
    }

    private static void drawTriangle(Canvas c, float x1, float y1, float x2, float y2, float x3, float y3, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        path.lineTo(x3, y3);
        path.close();
        c.drawPath(path, p);
    }

    /** Multi-coated anodized studio Camera lens with concentric specular optical reflections. */
    private static void drawStudioCamera(Canvas c, int s) {
        float cx = s * 0.5f, cy = s * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Outer metallic housing bevel ring.
        p.setShadowLayer(s * 0.04f, 0, s * 0.02f, 0x50000000);
        p.setShader(new LinearGradient(0, s * 0.12f, 0, s * 0.88f, 0xFF4B505C, 0xFF14161C, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.375f, p);
        p.clearShadowLayer();

        // Recessed dark metallic lens barrel.
        p.setShader(new RadialGradient(cx, cy, s * 0.33f,
                new int[] {0xFF0A0C12, 0xFF1B1E28, 0xFF0A0B10}, new float[] {0f, 0.80f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.315f, p);

        // Delicate specular chrome inner ring.
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(s * 0.012f);
        ring.setShader(new LinearGradient(0, cy - s * 0.31f, 0, cy + s * 0.31f, 0x66FFFFFF, 0x18FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.31f, ring);

        // Multi-coated optical glass dome.
        p.setShader(new RadialGradient(cx - s * 0.04f, cy - s * 0.05f, s * 0.25f,
                new int[] {0xFF285D96, 0xFF182C5C, 0xFF0B1124, 0xFF05070E},
                new float[] {0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.235f, p);

        // Teal/cyan lens coating crescent at lower-right.
        p.setShader(new RadialGradient(cx + s * 0.07f, cy + s * 0.07f, s * 0.14f,
                0xAA22D3EE, 0x0022D3EE, Shader.TileMode.CLAMP));
        c.drawCircle(cx + s * 0.05f, cy + s * 0.05f, s * 0.13f, p);

        // Soft sapphire optical sheen upper-left.
        p.setShader(new RadialGradient(cx - s * 0.07f, cy - s * 0.07f, s * 0.13f,
                0xCC7DD3FC, 0x007DD3FC, Shader.TileMode.CLAMP));
        c.drawCircle(cx - s * 0.05f, cy - s * 0.05f, s * 0.11f, p);

        // Deep central pupil + crisp white specular glints.
        p.setShader(null);
        p.setColor(0xDD06080F);
        c.drawCircle(cx, cy, s * 0.085f, p);
        p.setColor(0xE6FFFFFF);
        c.drawCircle(cx - s * 0.078f, cy - s * 0.078f, s * 0.042f, p);
        p.setColor(0x99BAE6FD);
        c.drawCircle(cx + s * 0.055f, cy + s * 0.055f, s * 0.022f, p);
    }

    /** 8 translucent overlapping jewel petals blended with PorterDuff.Mode.MULTIPLY. */
    private static void drawStudioPhotos(Canvas c, int s) {
        int[] cols = {
                0xFFFF9800, 0xFFFFD600, 0xFF4CD964, 0xFF2AC7DC,
                0xFF1F8CFF, 0xFF6B5CE7, 0xFFD946EF, 0xFFFF3B6B
        };
        float cx = s * 0.5f, cy = s * 0.5f;
        int layer = c.saveLayer(0, 0, s, s, null);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY));
        for (int i = 0; i < 8; i++) {
            c.save();
            c.rotate(i * 45f, cx, cy);
            p.setColor((0xE0 << 24) | (cols[i] & 0x00FFFFFF));
            c.drawRoundRect(new RectF(cx - s * 0.105f, cy - s * 0.375f, cx + s * 0.105f, cy - s * 0.035f),
                    s * 0.105f, s * 0.105f, p);
            c.restore();
        }
        c.restoreToCount(layer);
    }

    private static void drawLiveCalendar(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1D1F27 : 0xFFFFFFFF, dark ? 0xFF12141B : 0xFFF2F4F8);
        Locale loc = Locale.getDefault();
        Date now = new Date();
        String dow = new SimpleDateFormat("EEE", loc).format(now).replace(".", "");
        if (!dow.isEmpty()) dow = dow.substring(0, 1).toUpperCase(loc) + dow.substring(1);
        String day = new SimpleDateFormat("d", loc).format(now);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFFFF3B30);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        p.setTextSize(s * 0.205f);
        c.drawText(dow, s * 0.5f, s * 0.31f, p);

        p.setColor(dark ? 0xFFFFFFFF : 0xFF111318);
        p.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        p.setTextSize(s * 0.54f);
        c.drawText(day, s * 0.5f, s * 0.815f, p);
    }

    /** Precision 60-tick live Analog Clock with 12/3/6/9 numerals, shadowed hands & live second hand. */
    private static void drawLiveClock(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1E2028 : 0xFFFCFDFF, dark ? 0xFF111319 : 0xFFEAECEF);
        float cx = s * 0.5f, cy = s * 0.5f, r = s * 0.435f;

        Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        tick.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 60; i++) {
            double a = i * Math.PI / 30.0;
            boolean hour = (i % 5 == 0);
            boolean quad = (i % 15 == 0);
            tick.setColor(dark
                    ? (hour ? 0xE6FFFFFF : 0x44FFFFFF)
                    : (hour ? 0xFF1F222A : 0x5522252D));
            tick.setStrokeWidth(s * (quad ? 0.020f : hour ? 0.015f : 0.008f));
            float r1 = r * (quad ? 0.78f : hour ? 0.82f : 0.87f);
            float r2 = r * 0.96f;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, tick);
        }

        // Crisp 12, 3, 6, 9 numerals matching screenshot 1 Clock icon.
        Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        num.setColor(dark ? 0xEBFFFFFF : 0xFF16181F);
        num.setTextAlign(Paint.Align.CENTER);
        num.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        num.setTextSize(s * 0.135f);
        float numR = r * 0.61f;
        float textOff = -(num.descent() + num.ascent()) * 0.5f;
        c.drawText("12", cx, cy - numR + textOff, num);
        c.drawText("3", cx + numR, cy + textOff, num);
        c.drawText("6", cx, cy + numR + textOff, num);
        c.drawText("9", cx - numR, cy + textOff, num);

        Calendar cal = Calendar.getInstance();
        int hr = cal.get(Calendar.HOUR);
        int min = cal.get(Calendar.MINUTE);
        int sec = cal.get(Calendar.SECOND);

        double hrAng = Math.toRadians((hr + min / 60.0) * 30.0 - 90.0);
        double minAng = Math.toRadians((min + sec / 60.0) * 6.0 - 90.0);
        double secAng = Math.toRadians(sec * 6.0 - 90.0);

        Paint hand = new Paint(Paint.ANTI_ALIAS_FLAG);
        hand.setStrokeCap(Paint.Cap.ROUND);
        hand.setShadowLayer(s * 0.025f, 0, s * 0.012f, 0x3A000000);
        hand.setColor(dark ? 0xFFFFFFFF : 0xFF14161C);
        hand.setStrokeWidth(s * 0.044f);
        c.drawLine(cx, cy, cx + (float) Math.cos(hrAng) * r * 0.46f, cy + (float) Math.sin(hrAng) * r * 0.46f, hand);

        hand.setStrokeWidth(s * 0.031f);
        c.drawLine(cx, cy, cx + (float) Math.cos(minAng) * r * 0.72f, cy + (float) Math.sin(minAng) * r * 0.72f, hand);

        hand.clearShadowLayer();
        hand.setColor(0xFFFF9500);
        hand.setStrokeWidth(s * 0.017f);
        c.drawLine(cx - (float) Math.cos(secAng) * r * 0.16f, cy - (float) Math.sin(secAng) * r * 0.16f,
                cx + (float) Math.cos(secAng) * r * 0.80f, cy + (float) Math.sin(secAng) * r * 0.80f, hand);
        c.drawCircle(cx, cy, s * 0.036f, hand);
        hand.setColor(dark ? 0xFF14161C : 0xFFFFFFFF);
        c.drawCircle(cx, cy, s * 0.014f, hand);
    }

    private static void drawStudioMail(Canvas c, int s, boolean dark) {
        RectF env = new RectF(s * 0.15f, s * 0.27f, s * 0.85f, s * 0.73f);
        Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        body.setShadowLayer(s * 0.045f, 0, s * 0.025f, 0x3A000000);
        body.setShader(new LinearGradient(0, env.top, 0, env.bottom,
                dark ? 0xFF2B8DFF : 0xFFF2F7FF, dark ? 0xFF0A66F5 : 0xFFD2E4FF, Shader.TileMode.CLAMP));
        c.drawRoundRect(env, s * 0.075f, s * 0.075f, body);
        body.clearShadowLayer();

        Path flap = new Path();
        flap.moveTo(env.left + s * 0.01f, env.top + s * 0.02f);
        flap.lineTo(s * 0.50f, s * 0.55f);
        flap.lineTo(env.right - s * 0.01f, env.top + s * 0.02f);
        flap.close();

        Paint flapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        flapPaint.setShadowLayer(s * 0.025f, 0, s * 0.015f, 0x26003A88);
        flapPaint.setShader(new LinearGradient(0, env.top, 0, s * 0.55f,
                dark ? 0xFF66C2FF : 0xFFFFFFFF, dark ? 0xFF33A1FF : 0xFFE9F2FF, Shader.TileMode.CLAMP));
        c.drawPath(flap, flapPaint);
    }

    private static void drawStudioNotes(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1E2026 : 0xFFFEFEFC, dark ? 0xFF14161C : 0xFFF1F1EC);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s * 0.27f, 0xFFFFE042, 0xFFF4B800, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s * 0.27f, p);
        p.setShader(null);
        // Subtle perforation dots right below header.
        p.setColor(dark ? 0x3AFFFFFF : 0x559CA3AF);
        for (int i = 0; i < 11; i++) {
            float x = s * (0.09f + i * 0.082f);
            c.drawCircle(x, s * 0.315f, s * 0.012f, p);
        }
        p.setColor(dark ? 0x28FFFFFF : 0xFFD4D7DE);
        p.setStrokeWidth(s * 0.018f);
        for (int i = 0; i < 3; i++) {
            float y = s * (0.48f + i * 0.165f);
            c.drawLine(s * 0.11f, y, s * 0.89f, y, p);
        }
    }

    private static void drawStudioMaps(Canvas c, int s) {
        fillGrad(c, s, 0xFFF2F4EF, 0xFFE3E7DE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Lush park top-right.
        p.setColor(0xFF7BE07E);
        c.drawRect(s * 0.50f, 0, s, s * 0.56f, p);
        // Pink corner block bottom-left.
        p.setColor(0xFFF398C8);
        c.drawRect(0, s * 0.62f, s * 0.34f, s, p);
        // Curved park path.
        Paint pathP = new Paint(Paint.ANTI_ALIAS_FLAG);
        pathP.setStyle(Paint.Style.STROKE);
        pathP.setColor(0x88FFFFFF);
        pathP.setStrokeWidth(s * 0.045f);
        c.drawCircle(s * 0.92f, s * 0.12f, s * 0.28f, pathP);
        // Diagonal golden highway.
        p.setColor(0xFFFFD426);
        Path hwy = new Path();
        hwy.moveTo(0, s * 0.58f);
        hwy.lineTo(s, s * 0.72f);
        hwy.lineTo(s, s * 0.88f);
        hwy.lineTo(0, s * 0.74f);
        hwy.close();
        c.drawPath(hwy, p);
        // Vertical interstate blue ribbon.
        p.setShader(new LinearGradient(s * 0.26f, 0, s * 0.46f, 0, 0xFF3DA2FF, 0xFF1A6BFF, Shader.TileMode.CLAMP));
        c.drawRect(s * 0.27f, 0, s * 0.46f, s, p);
        p.setShader(null);
        // White-ringed navigation puck with shadow.
        p.setShadowLayer(s * 0.045f, 0, s * 0.025f, 0x45000000);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(s * 0.37f, s * 0.58f, s * 0.21f, p);
        p.clearShadowLayer();
        p.setShader(new LinearGradient(0, s * 0.40f, 0, s * 0.76f, 0xFF39A7FF, 0xFF0A66F5, Shader.TileMode.CLAMP));
        c.drawCircle(s * 0.37f, s * 0.58f, s * 0.165f, p);
        p.setShader(null);
        p.setColor(0xFFFFFFFF);
        Path arrow = new Path();
        arrow.moveTo(s * 0.37f, s * 0.465f);
        arrow.lineTo(s * 0.455f, s * 0.665f);
        arrow.lineTo(s * 0.37f, s * 0.620f);
        arrow.lineTo(s * 0.285f, s * 0.665f);
        arrow.close();
        c.drawPath(arrow, p);
    }

    private static void drawStudioMusic(Canvas c, int s, boolean dark) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, s * 0.18f, 0, s * 0.82f,
                dark ? 0xFFFF5C77 : 0xFF282B33, dark ? 0xFFFA243C : 0xFF0A0B0F, Shader.TileMode.CLAMP));
        p.setShadowLayer(s * 0.03f, 0, s * 0.015f, 0x26000000);

        Path beam = new Path();
        beam.moveTo(s * 0.39f, s * 0.27f);
        beam.lineTo(s * 0.77f, s * 0.19f);
        beam.lineTo(s * 0.77f, s * 0.31f);
        beam.lineTo(s * 0.39f, s * 0.39f);
        beam.close();
        c.drawPath(beam, p);

        c.drawRect(s * 0.39f, s * 0.28f, s * 0.465f, s * 0.69f, p);
        c.drawRect(s * 0.695f, s * 0.21f, s * 0.77f, s * 0.61f, p);

        c.save();
        c.rotate(-14f, s * 0.34f, s * 0.70f);
        c.drawOval(new RectF(s * 0.22f, s * 0.625f, s * 0.465f, s * 0.775f), p);
        c.restore();

        c.save();
        c.rotate(-14f, s * 0.645f, s * 0.62f);
        c.drawOval(new RectF(s * 0.525f, s * 0.545f, s * 0.77f, s * 0.695f), p);
        c.restore();
    }

    private static void drawStudioWeather(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Sun ambient aura.
        p.setShader(new RadialGradient(s * 0.64f, s * 0.35f, s * 0.30f,
                0x66FFE566, 0x00FFE566, Shader.TileMode.CLAMP));
        c.drawCircle(s * 0.64f, s * 0.35f, s * 0.30f, p);
        // Radiant sun disk.
        p.setShader(new LinearGradient(0, s * 0.16f, 0, s * 0.54f, 0xFFFFF176, 0xFFFFA800, Shader.TileMode.CLAMP));
        c.drawCircle(s * 0.64f, s * 0.35f, s * 0.185f, p);

        // Multi-lobe frosted volumetric cloud.
        Paint cloud = new Paint(Paint.ANTI_ALIAS_FLAG);
        cloud.setShadowLayer(s * 0.045f, 0, s * 0.025f, 0x350B2E6B);
        cloud.setShader(new LinearGradient(0, s * 0.36f, 0, s * 0.79f,
                0xFCFFFFFF, 0xDCC4E1FA, Shader.TileMode.CLAMP));
        Path cp = new Path();
        cp.addCircle(s * 0.41f, s * 0.51f, s * 0.175f, Path.Direction.CW);
        cp.addCircle(s * 0.59f, s * 0.55f, s * 0.135f, Path.Direction.CW);
        cp.addRoundRect(new RectF(s * 0.16f, s * 0.51f, s * 0.78f, s * 0.77f), s * 0.13f, s * 0.13f, Path.Direction.CW);
        c.drawPath(cp, cloud);
    }

    private static void drawStudioCalculator(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF3C3F48);
        c.drawRoundRect(new RectF(s * 0.15f, s * 0.15f, s * 0.85f, s * 0.33f), s * 0.06f, s * 0.06f, p);
        for (int r = 0; r < 3; r++) {
            for (int col = 0; col < 3; col++) {
                int colVal = (col == 2) ? 0xFFFF9F0A : (r == 0 ? 0xFF9EA2AC : 0xFF565963);
                p.setColor(colVal);
                float cx = s * (0.25f + col * 0.25f);
                float cy = s * (0.48f + r * 0.165f);
                c.drawCircle(cx, cy, s * 0.068f, p);
            }
        }
    }

    private static void drawStudioFiles(Canvas c, int s) {
        Paint back = new Paint(Paint.ANTI_ALIAS_FLAG);
        back.setShader(new LinearGradient(0, s * 0.22f, 0, s * 0.45f, 0xFF1F8CFF, 0xFF0064E0, Shader.TileMode.CLAMP));
        Path tab = new Path();
        tab.moveTo(s * 0.15f, s * 0.36f);
        tab.lineTo(s * 0.15f, s * 0.26f);
        tab.quadTo(s * 0.15f, s * 0.22f, s * 0.20f, s * 0.22f);
        tab.lineTo(s * 0.40f, s * 0.22f);
        tab.quadTo(s * 0.44f, s * 0.22f, s * 0.47f, s * 0.27f);
        tab.lineTo(s * 0.51f, s * 0.33f);
        tab.lineTo(s * 0.85f, s * 0.33f);
        tab.lineTo(s * 0.85f, s * 0.46f);
        tab.lineTo(s * 0.15f, s * 0.46f);
        tab.close();
        c.drawPath(tab, back);

        Paint front = new Paint(Paint.ANTI_ALIAS_FLAG);
        front.setShadowLayer(s * 0.035f, 0, s * 0.02f, 0x33004299);
        front.setShader(new LinearGradient(0, s * 0.32f, 0, s * 0.78f, 0xFF58C8FF, 0xFF0A7BFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(s * 0.15f, s * 0.32f, s * 0.85f, s * 0.78f), s * 0.085f, s * 0.085f, front);
    }

    private static void drawStudioContacts(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF2B2E36 : 0xFFE3E4DE, dark ? 0xFF191B22 : 0xFFC5C6C0);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] tabs = {0xFF5AC8FA, 0xFFFF9500, 0xFF34C759, 0xFF8E8E93};
        for (int i = 0; i < 4; i++) {
            p.setColor(tabs[i]);
            c.drawRect(s * 0.84f, s * (i * 0.25f), s, s * ((i + 1) * 0.25f), p);
        }
        p.setShadowLayer(s * 0.03f, 0, s * 0.015f, 0x28000000);
        p.setShader(new LinearGradient(0, s * 0.22f, 0, s * 0.78f,
                dark ? 0xFF474C59 : 0xFFAFAFB4, dark ? 0xFF2E323C : 0xFF8C8D92, Shader.TileMode.CLAMP));
        c.drawCircle(s * 0.44f, s * 0.50f, s * 0.275f, p);
        p.clearShadowLayer();
        p.setShader(null);
        p.setColor(0xF8FFFFFF);
        c.drawCircle(s * 0.44f, s * 0.415f, s * 0.092f, p);
        c.drawArc(new RectF(s * 0.265f, s * 0.535f, s * 0.615f, s * 0.82f), 180, 180, true, p);
    }

    /** Intricate 24-tooth brushed-metallic mechanical gears matching Settings aesthetic. */
    private static void drawStudioGears(Canvas c, int s) {
        float cx = s * 0.5f, cy = s * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Recessed obsidian well.
        p.setShader(new RadialGradient(cx, cy, s * 0.40f, 0xFF1A1C21, 0xFF2C2F36, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.39f, p);
        p.setShader(null);

        // 24 precision outer metallic teeth.
        Paint metal = new Paint(Paint.ANTI_ALIAS_FLAG);
        metal.setStyle(Paint.Style.STROKE);
        metal.setStrokeCap(Paint.Cap.ROUND);
        metal.setShader(new LinearGradient(0, s * 0.12f, 0, s * 0.88f, 0xFFF3F4F6, 0xFF9EA3AD, Shader.TileMode.CLAMP));
        metal.setStrokeWidth(s * 0.028f);
        for (int i = 0; i < 24; i++) {
            double a = i * Math.PI / 12.0;
            c.drawLine(cx + (float) Math.cos(a) * s * 0.295f, cy + (float) Math.sin(a) * s * 0.295f,
                    cx + (float) Math.cos(a) * s * 0.375f, cy + (float) Math.sin(a) * s * 0.375f, metal);
        }

        // Outer metallic ring with shadow.
        metal.setShadowLayer(s * 0.03f, 0, s * 0.015f, 0x55000000);
        metal.setStrokeWidth(s * 0.056f);
        c.drawCircle(cx, cy, s * 0.275f, metal);
        metal.clearShadowLayer();

        // 3 radial Y-spokes.
        metal.setStrokeWidth(s * 0.044f);
        for (int i = 0; i < 3; i++) {
            double a = i * 2.0 * Math.PI / 3.0 - Math.PI / 2.0;
            c.drawLine(cx + (float) Math.cos(a) * s * 0.105f, cy + (float) Math.sin(a) * s * 0.105f,
                    cx + (float) Math.cos(a) * s * 0.255f, cy + (float) Math.sin(a) * s * 0.255f, metal);
        }

        // Inner precision hub ring.
        metal.setStrokeWidth(s * 0.036f);
        c.drawCircle(cx, cy, s * 0.11f, metal);
    }

    private static void drawStudioHeart(Canvas c, int s) {
        float x = s * 0.60f, y = s * 0.43f, r = s * 0.185f;
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(x, y, r * 1.9f, 0x38FF375F, 0x00FF375F, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r * 1.9f, glow);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(s * 0.04f, 0, s * 0.02f, 0x35FF2D55);
        p.setShader(new LinearGradient(x, y - r, x, y + r, 0xFFFF6E8C, 0xFFFF244E, Shader.TileMode.CLAMP));
        Path heart = new Path();
        heart.moveTo(x, y + r * 0.96f);
        heart.cubicTo(x - r * 1.45f, y + r * 0.08f, x - r * 1.15f, y - r * 1.18f, x, y - r * 0.34f);
        heart.cubicTo(x + r * 1.15f, y - r * 1.18f, x + r * 1.45f, y + r * 0.08f, x, y + r * 0.96f);
        heart.close();
        c.drawPath(heart, p);
    }

    private static void drawStudioWallet(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] cards = {0xFF38BDF8, 0xFFFFCC00, 0xFF34C759, 0xFFFF6B4A};
        for (int i = 0; i < 4; i++) {
            p.setShadowLayer(s * 0.022f, 0, -s * 0.008f, 0x45000000);
            p.setColor(cards[i]);
            float top = s * (0.23f + i * 0.068f);
            c.drawRoundRect(new RectF(s * 0.16f, top, s * 0.84f, s * 0.62f), s * 0.065f, s * 0.065f, p);
        }
        p.setShadowLayer(s * 0.03f, 0, -s * 0.01f, 0x55000000);
        p.setShader(new LinearGradient(0, s * 0.46f, 0, s * 0.80f, 0xFFE3D6C8, 0xFFB8A898, Shader.TileMode.CLAMP));
        Path pocket = new Path();
        float r = s * 0.09f;
        pocket.moveTo(s * 0.14f, s * 0.50f);
        pocket.lineTo(s * 0.38f, s * 0.50f);
        pocket.arcTo(new RectF(s * 0.38f, s * 0.41f, s * 0.62f, s * 0.59f), 180, -180, false);
        pocket.lineTo(s * 0.86f, s * 0.50f);
        pocket.lineTo(s * 0.86f, s * 0.78f - r);
        pocket.quadTo(s * 0.86f, s * 0.78f, s * 0.86f - r, s * 0.78f);
        pocket.lineTo(s * 0.14f + r, s * 0.78f);
        pocket.quadTo(s * 0.14f, s * 0.78f, s * 0.14f, s * 0.78f - r);
        pocket.close();
        c.drawPath(pocket, p);
    }

    private static void drawStudioStore(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.078f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setShadowLayer(s * 0.035f, 0, s * 0.018f, 0x35000000);
        c.drawLine(s * 0.50f, s * 0.22f, s * 0.25f, s * 0.76f, p);
        c.drawLine(s * 0.50f, s * 0.22f, s * 0.75f, s * 0.76f, p);
        c.drawLine(s * 0.21f, s * 0.62f, s * 0.79f, s * 0.62f, p);
    }

    private static void drawStudioPlay(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(s * 0.045f, 0, s * 0.02f, 0x55000000);
        p.setShader(new LinearGradient(s * 0.30f, s * 0.22f, s * 0.80f, s * 0.78f,
                0xFF60D5FF, 0xFFA855F7, Shader.TileMode.CLAMP));
        Path tri = new Path();
        tri.moveTo(s * 0.36f, s * 0.25f);
        tri.lineTo(s * 0.78f, s * 0.50f);
        tri.lineTo(s * 0.36f, s * 0.75f);
        tri.close();
        c.drawPath(tri, p);
    }

    private static void drawStudioRocket(Canvas c, int s) {
        c.save();
        c.rotate(42f, s * 0.5f, s * 0.5f);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(s * 0.04f, 0, s * 0.02f, 0x38000000);
        p.setColor(0xFFFFD54F);
        c.drawOval(new RectF(s * 0.43f, s * 0.70f, s * 0.57f, s * 0.87f), p);
        p.setShader(new LinearGradient(s * 0.36f, 0, s * 0.64f, 0, 0xFFFFFFFF, 0xFFDCE4F2, Shader.TileMode.CLAMP));
        Path body = new Path();
        body.moveTo(s * 0.50f, s * 0.15f);
        body.cubicTo(s * 0.65f, s * 0.30f, s * 0.64f, s * 0.56f, s * 0.58f, s * 0.72f);
        body.lineTo(s * 0.42f, s * 0.72f);
        body.cubicTo(s * 0.36f, s * 0.56f, s * 0.35f, s * 0.30f, s * 0.50f, s * 0.15f);
        body.close();
        c.drawPath(body, p);
        p.setShader(null);
        p.setColor(0xFF38BDF8);
        c.drawCircle(s * 0.50f, s * 0.44f, s * 0.072f, p);
        c.restore();
    }

    private static void drawStudioBook(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(s * 0.04f, 0, s * 0.02f, 0x35000000);
        p.setShader(new LinearGradient(0, s * 0.25f, 0, s * 0.76f, 0xFFFFFFFF, 0xFFEFE6D5, Shader.TileMode.CLAMP));
        Path left = new Path();
        left.moveTo(s * 0.49f, s * 0.30f);
        left.quadTo(s * 0.34f, s * 0.24f, s * 0.18f, s * 0.29f);
        left.lineTo(s * 0.18f, s * 0.73f);
        left.quadTo(s * 0.34f, s * 0.68f, s * 0.49f, s * 0.75f);
        left.close();
        c.drawPath(left, p);

        Path right = new Path();
        right.moveTo(s * 0.51f, s * 0.30f);
        right.quadTo(s * 0.66f, s * 0.24f, s * 0.82f, s * 0.29f);
        right.lineTo(s * 0.82f, s * 0.73f);
        right.quadTo(s * 0.66f, s * 0.68f, s * 0.51f, s * 0.75f);
        right.close();
        c.drawPath(right, p);
    }

    private static void drawStudioReminders(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1E2026 : 0xFFFFFFFF, dark ? 0xFF13151B : 0xFFF2F4F8);
        int[] dots = {0xFF0A84FF, 0xFFFF3B30, 0xFFFF9500};
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < 3; i++) {
            float y = s * (0.28f + i * 0.22f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s * 0.036f);
            p.setColor(dots[i]);
            c.drawCircle(s * 0.24f, y, s * 0.062f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s * 0.022f);
            p.setColor(dark ? 0x3AFFFFFF : 0xFFD1D5DB);
            c.drawLine(s * 0.39f, y, s * 0.83f, y, p);
        }
    }

    private static void drawStudioWaveform(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFF3B30);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(s * 0.040f);
        float[] heights = {0.10f, 0.26f, 0.44f, 0.20f, 0.56f, 0.30f, 0.14f};
        for (int i = 0; i < heights.length; i++) {
            float x = s * (0.20f + i * 0.10f);
            float h = s * heights[i] * 0.5f;
            c.drawLine(x, s * 0.5f - h, x, s * 0.5f + h, p);
        }
    }

    private static int blendColor(int a, int b, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(((a >> 16) & 0xFF) * inv + ((b >> 16) & 0xFF) * ratio);
        int g = Math.round(((a >> 8) & 0xFF) * inv + ((b >> 8) & 0xFF) * ratio);
        int bl = Math.round((a & 0xFF) * inv + (b & 0xFF) * ratio);
        return (a & 0xFF000000) | (r << 16) | (g << 8) | bl;
    }

    private static boolean has(String hay, String... keys) {
        for (String k : keys) if (hay.contains(k)) return true;
        return false;
    }
}
