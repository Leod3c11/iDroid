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
import android.graphics.PorterDuffColorFilter;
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
 * Clean-room unified icon theme engine for Glass Home:
 * - Procedurally draws cohesive vector icons in Canvas for common system apps (Phone, Messages,
 *   Browser, Camera, Gallery, Live Calendar, Live Analog Clock, Mail, Notes, Maps, Music,
 *   Weather, Calculator, Files, Contacts, Settings, Health, Wallet, Store, Recorder) when
 *   the Icon Theme pack is enabled.
 * - Supports 4 icon finish modes across ALL apps (system + third-party):
 *   DEFAULT (vibrant themed), DARK (charcoal backdrop with glowing accents),
 *   CLEAR_GLASS (translucent liquid glass monochrome), and TINTED (accent-tinted glass).
 * - Never embeds external artwork; every icon is drawn mathematically via Android Canvas/Path.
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
        SETTINGS, HEALTH, WALLET, STORE, VIDEO, COMPASS, RECORDER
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
        if (has(p, "compass", "bússola"))
            return Role.COMPASS;
        if (has(p, "soundrecorder", "recorder", "gravador"))
            return Role.RECORDER;
        return Role.NONE;
    }

    static boolean isLiveIcon(Role role) {
        return role == Role.CLOCK || role == Role.CALENDAR;
    }

    /** Renders the final squircle icon with theme pack + icon style finish + specular rim. */
    static Bitmap render(String pkg, String labelLower, Drawable original, int sizePx,
                         boolean themeEnabled, int iconStyle, int tintAccent) {
        Role role = themeEnabled ? detectRole(pkg, labelLower) : Role.NONE;
        if (VIRTUAL_SETTINGS_PKG.equals(pkg)) role = Role.SETTINGS;

        Bitmap content = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(content);

        if (role != Role.NONE) {
            drawThemedRole(cc, role, sizePx, iconStyle == ICON_STYLE_DARK);
        } else {
            drawOriginalFullBleed(cc, original, sizePx, iconStyle == ICON_STYLE_DARK);
        }

        // Apply icon finish style (Clear Glass / Tinted / Dark tint).
        Bitmap styled = applyIconStyle(content, sizePx, iconStyle, tintAccent, role != Role.NONE);
        if (styled != content) content.recycle();

        // Mask into smooth continuous squircle + liquid-glass bevel rim.
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        Path squircle = GlassTheme.buildSquirclePath(sizePx, sizePx);

        Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        imgPaint.setShader(new BitmapShader(styled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, imgPaint);

        // Luminous glass rim around the squircle edge.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.3f, sizePx * (iconStyle == ICON_STYLE_CLEAR_GLASS ? 0.028f : 0.018f)));
        int rimTop = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0xB0FFFFFF : 0x6EFFFFFF;
        int rimMid = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0x38FFFFFF : 0x14FFFFFF;
        int rimBot = iconStyle == ICON_STYLE_CLEAR_GLASS ? 0x80FFFFFF : 0x34FFFFFF;
        rim.setShader(new LinearGradient(0, 0, sizePx * 0.25f, sizePx,
                new int[] {rimTop, rimMid, rimBot}, new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        oc.drawPath(squircle, rim);

        styled.recycle();
        return out;
    }

    private static void drawOriginalFullBleed(Canvas c, Drawable raw, int s, boolean darkStyle) {
        c.drawColor(darkStyle ? 0xFF1A1D26 : Color.WHITE);
        if (raw == null) return;
        if (Build.VERSION.SDK_INT >= 26 && raw instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) raw;
            int bleed = s / 4;
            Drawable bg = adaptive.getBackground();
            if (bg != null) {
                bg.setBounds(-bleed, -bleed, s + bleed, s + bleed);
                bg.draw(c);
            }
            Drawable fg = adaptive.getForeground();
            if (fg != null) {
                fg.setBounds(-bleed, -bleed, s + bleed, s + bleed);
                fg.draw(c);
            }
        } else {
            int inset = Math.max(1, s / 18);
            raw.setBounds(inset, inset, s - inset, s - inset);
            raw.draw(c);
        }
    }

    private static Bitmap applyIconStyle(Bitmap src, int s, int iconStyle, int tintAccent, boolean isThemed) {
        if (iconStyle == ICON_STYLE_DEFAULT) return src;
        if (iconStyle == ICON_STYLE_DARK && isThemed) return src;

        Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (iconStyle == ICON_STYLE_DARK) {
            // Subtle moody dark-mode grade for third-party icons.
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix cm = new ColorMatrix(new float[] {
                    0.82f, 0, 0, 0, -10,
                    0, 0.82f, 0, 0, -10,
                    0, 0, 0.86f, 0, -6,
                    0, 0, 0, 1, 0
            });
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);
            return out;
        }
        if (iconStyle == ICON_STYLE_CLEAR_GLASS) {
            // Translucent liquid-crystal monochrome glass finish!
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setShader(new LinearGradient(0, 0, 0, s, 0x56FFFFFF, 0x26C8D6F0, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, bg);

            Paint mono = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            ColorMatrix boost = new ColorMatrix(new float[] {
                    1.15f, 0, 0, 0, 28,
                    0, 1.15f, 0, 0, 28,
                    0, 0, 1.22f, 0, 34,
                    0, 0, 0, 0.78f, 0
            });
            cm.postConcat(boost);
            mono.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, mono);
            return out;
        }
        // ICON_STYLE_TINTED: dark glass tinted with accent color.
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, 0, s, 0xFF1A1E2A, 0xFF0E1018, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, bg);

        Paint tinted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        ColorMatrix gray = new ColorMatrix();
        gray.setSaturation(0f);
        tinted.setColorFilter(new ColorMatrixColorFilter(gray));
        tinted.setAlpha(210);
        c.drawBitmap(src, 0, 0, tinted);

        Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG);
        overlay.setColorFilter(new PorterDuffColorFilter((0xB8 << 24) | (tintAccent & 0x00FFFFFF), PorterDuff.Mode.SRC_ATOP));
        c.drawRect(0, 0, s, s, overlay);
        return out;
    }

    // ---- Clean-room procedural vector icon art ----

    private static void drawThemedRole(Canvas c, Role role, int s, boolean dark) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        switch (role) {
            case PHONE:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFF53F278, dark ? 0xFF111318 : 0xFF1FC647);
                drawHandset(c, s, dark ? 0xFF34E862 : 0xFFFFFFFF);
                break;

            case MESSAGES:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFF54F077, dark ? 0xFF111318 : 0xFF21C849);
                drawSpeechBubble(c, s, dark ? 0xFF34E862 : 0xFFFFFFFF);
                break;

            case BROWSER:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFFFDFEFE, dark ? 0xFF111318 : 0xFFECEFF4);
                drawCompassDial(c, s, 0xFF32B5FF, 0xFF0A6BFF);
                break;

            case CAMERA:
                fillGrad(c, s, dark ? 0xFF252830 : 0xFFE6E8ED, dark ? 0xFF15171C : 0xFFBCC1CA);
                drawCameraLens(c, s);
                break;

            case PHOTOS:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFFFFFFFF, dark ? 0xFF12141A : 0xFFF3F5F8);
                drawPrismFlower(c, s);
                break;

            case CALENDAR:
                drawLiveCalendar(c, s, dark);
                break;

            case CLOCK:
                drawLiveClock(c, s, dark);
                break;

            case MAIL:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFF2DA8FF, dark ? 0xFF111318 : 0xFF0A6BFF);
                drawEnvelope(c, s, dark ? 0xFF32A8FF : 0xFFFFFFFF);
                break;

            case NOTES:
                drawNotesIcon(c, s, dark);
                break;

            case MAPS:
                drawMapsIcon(c, s);
                break;

            case MUSIC:
                fillGrad(c, s, dark ? 0xFF1C1C22 : 0xFFFE6278, dark ? 0xFF111116 : 0xFFFA243C);
                drawMusicNotes(c, s, dark ? 0xFFFF375F : 0xFFFFFFFF);
                break;

            case WEATHER:
                fillGrad(c, s, dark ? 0xFF182438 : 0xFF38BDF8, dark ? 0xFF0F172A : 0xFF1D6CE5);
                drawWeatherArt(c, s);
                break;

            case CALCULATOR:
                fillGrad(c, s, 0xFF2C2E35, 0xFF17181C);
                drawCalculatorArt(c, s);
                break;

            case FILES:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFFFFFFFF, dark ? 0xFF12141A : 0xFFEDF1F7);
                drawFolderArt(c, s);
                break;

            case CONTACTS:
                drawContactsArt(c, s, dark);
                break;

            case SETTINGS:
                fillGrad(c, s, dark ? 0xFF26282E : 0xFF9EA2AA, dark ? 0xFF15161B : 0xFF6B6F77);
                drawGearsArt(c, s);
                break;

            case HEALTH:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFFFFFFFF, dark ? 0xFF12141A : 0xFFF4F6FA);
                drawHeartArt(c, s);
                break;

            case WALLET:
                fillGrad(c, s, 0xFF23252C, 0xFF131419);
                drawWalletArt(c, s);
                break;

            case STORE:
                fillGrad(c, s, dark ? 0xFF1A1D24 : 0xFF27A4FF, dark ? 0xFF111318 : 0xFF0064E0);
                drawStoreArt(c, s, dark ? 0xFF32A8FF : 0xFFFFFFFF);
                break;

            case VIDEO:
                fillGrad(c, s, 0xFF24262E, 0xFF101116);
                drawPlayArt(c, s);
                break;

            case COMPASS:
                fillGrad(c, s, 0xFF24262E, 0xFF111217);
                drawCompassDial(c, s, 0xFF2F333D, 0xFF1A1C22);
                break;

            case RECORDER:
                fillGrad(c, s, 0xFF24262E, 0xFF111217);
                drawWaveformArt(c, s);
                break;

            default:
                fillGrad(c, s, 0xFF2E3648, 0xFF181D28);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(s * 0.5f, s * 0.5f, s * 0.22f, p);
                break;
        }
    }

    private static void fillGrad(Canvas c, int s, int top, int bot) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s, top, bot, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);
    }

    private static void drawHandset(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.145f);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.save();
        c.rotate(42, s * 0.5f, s * 0.5f);
        RectF arc = new RectF(s * 0.26f, s * 0.22f, s * 0.74f, s * 0.88f);
        c.drawArc(arc, 200, 140, false, p);
        p.setStyle(Paint.Style.FILL);
        c.drawRoundRect(new RectF(s * 0.19f, s * 0.34f, s * 0.38f, s * 0.56f), s * 0.06f, s * 0.06f, p);
        c.drawRoundRect(new RectF(s * 0.62f, s * 0.34f, s * 0.81f, s * 0.56f), s * 0.06f, s * 0.06f, p);
        c.restore();
    }

    private static void drawSpeechBubble(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        c.drawOval(new RectF(s * 0.18f, s * 0.20f, s * 0.82f, s * 0.74f), p);
        Path tail = new Path();
        tail.moveTo(s * 0.30f, s * 0.66f);
        tail.lineTo(s * 0.22f, s * 0.82f);
        tail.lineTo(s * 0.44f, s * 0.72f);
        tail.close();
        c.drawPath(tail, p);
    }

    private static void drawCompassDial(Canvas c, int s, int top, int bot) {
        float cx = s * 0.5f, cy = s * 0.5f, r = s * 0.40f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(cx, cy - r, cx, cy + r, top, bot, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);

        Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        tick.setColor(0xCCFFFFFF);
        tick.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 24; i++) {
            double a = i * Math.PI / 12.0;
            boolean major = (i % 6 == 0);
            tick.setStrokeWidth(s * (major ? 0.022f : 0.012f));
            float r1 = r * (major ? 0.74f : 0.82f);
            float r2 = r * 0.92f;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, tick);
        }

        // Angled compass needle (coral north + white south).
        c.save();
        c.rotate(42, cx, cy);
        Path north = new Path();
        north.moveTo(cx, cy - r * 0.72f);
        north.lineTo(cx + r * 0.16f, cy);
        north.lineTo(cx - r * 0.16f, cy);
        north.close();
        Paint np = new Paint(Paint.ANTI_ALIAS_FLAG);
        np.setColor(0xFFFF3B30);
        c.drawPath(north, np);

        Path south = new Path();
        south.moveTo(cx, cy + r * 0.72f);
        south.lineTo(cx + r * 0.16f, cy);
        south.lineTo(cx - r * 0.16f, cy);
        south.close();
        np.setColor(0xFFFFFFFF);
        c.drawPath(south, np);
        c.restore();
    }

    private static void drawCameraLens(Canvas c, int s) {
        float cx = s * 0.5f, cy = s * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, s, s, 0xFF424652, 0xFF14161D, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.36f, p);
        p.setShader(null);
        p.setColor(0xFF0C0E14);
        c.drawCircle(cx, cy, s * 0.28f, p);
        p.setShader(new RadialGradient(cx - s * 0.05f, cy - s * 0.05f, s * 0.24f,
                new int[] {0xFF54B6FF, 0xFF193C7A, 0xFF0B1328}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, s * 0.21f, p);
        p.setShader(null);
        p.setColor(0xCCFFFFFF);
        c.drawCircle(cx - s * 0.08f, cy - s * 0.08f, s * 0.055f, p);
        p.setColor(0x66A5F3FC);
        c.drawCircle(cx + s * 0.07f, cy + s * 0.07f, s * 0.032f, p);
    }

    private static void drawPrismFlower(Canvas c, int s) {
        int[] cols = {
                0xCCFF9500, 0xCCFFCC00, 0xCC34C759, 0xCC00C7BE,
                0xCC007AFF, 0xCC5856D6, 0xCCAF52DE, 0xCCFF2D55
        };
        float cx = s * 0.5f, cy = s * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < 8; i++) {
            c.save();
            c.rotate(i * 45f, cx, cy);
            p.setColor(cols[i]);
            c.drawRoundRect(new RectF(cx - s * 0.095f, cy - s * 0.37f, cx + s * 0.095f, cy - s * 0.04f),
                    s * 0.095f, s * 0.095f, p);
            c.restore();
        }
    }

    /** Dynamic live Calendar icon displaying today's localized weekday + date number. */
    private static void drawLiveCalendar(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFFFFFFFF, dark ? 0xFF12141B : 0xFFF3F4F8);
        Locale loc = Locale.getDefault();
        Date now = new Date();
        String dow = new SimpleDateFormat("EEE", loc).format(now).replace(".", "");
        if (!dow.isEmpty()) dow = dow.substring(0, 1).toUpperCase(loc) + dow.substring(1);
        String day = new SimpleDateFormat("d", loc).format(now);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFFFF3B30);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(s * 0.21f);
        c.drawText(dow, s * 0.5f, s * 0.32f, p);

        p.setColor(dark ? 0xFFFFFFFF : 0xFF111318);
        p.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        p.setTextSize(s * 0.52f);
        c.drawText(day, s * 0.5f, s * 0.80f, p);
    }

    /** Dynamic live Analog Clock icon showing real hour, minute, and orange accent second hands. */
    private static void drawLiveClock(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1C1E26 : 0xFFFDFEFE, dark ? 0xFF111218 : 0xFFECEFF4);
        float cx = s * 0.5f, cy = s * 0.5f, r = s * 0.41f;

        Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        tick.setColor(dark ? 0x88FFFFFF : 0xFF22252D);
        tick.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 12; i++) {
            double a = i * Math.PI / 6.0;
            boolean q = (i % 3 == 0);
            tick.setStrokeWidth(s * (q ? 0.026f : 0.015f));
            float r1 = r * (q ? 0.78f : 0.84f);
            float r2 = r * 0.96f;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, tick);
        }

        Calendar cal = Calendar.getInstance();
        int hr = cal.get(Calendar.HOUR);
        int min = cal.get(Calendar.MINUTE);
        int sec = cal.get(Calendar.SECOND);

        double hrAng = Math.toRadians((hr + min / 60.0) * 30.0 - 90.0);
        double minAng = Math.toRadians(min * 6.0 - 90.0);
        double secAng = Math.toRadians(sec * 6.0 - 90.0);

        Paint hand = new Paint(Paint.ANTI_ALIAS_FLAG);
        hand.setStrokeCap(Paint.Cap.ROUND);
        hand.setColor(dark ? 0xFFFFFFFF : 0xFF111318);
        hand.setStrokeWidth(s * 0.044f);
        c.drawLine(cx, cy, cx + (float) Math.cos(hrAng) * r * 0.48f, cy + (float) Math.sin(hrAng) * r * 0.48f, hand);

        hand.setStrokeWidth(s * 0.032f);
        c.drawLine(cx, cy, cx + (float) Math.cos(minAng) * r * 0.72f, cy + (float) Math.sin(minAng) * r * 0.72f, hand);

        hand.setColor(0xFFFF9500);
        hand.setStrokeWidth(s * 0.018f);
        c.drawLine(cx - (float) Math.cos(secAng) * r * 0.14f, cy - (float) Math.sin(secAng) * r * 0.14f,
                cx + (float) Math.cos(secAng) * r * 0.78f, cy + (float) Math.sin(secAng) * r * 0.78f, hand);
        c.drawCircle(cx, cy, s * 0.038f, hand);
    }

    private static void drawEnvelope(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        RectF env = new RectF(s * 0.16f, s * 0.27f, s * 0.84f, s * 0.73f);
        c.drawRoundRect(env, s * 0.07f, s * 0.07f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFF0A6BFF);
        p.setStrokeWidth(s * 0.032f);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path flap = new Path();
        flap.moveTo(s * 0.18f, s * 0.30f);
        flap.lineTo(s * 0.50f, s * 0.54f);
        flap.lineTo(s * 0.82f, s * 0.30f);
        c.drawPath(flap, p);
    }

    private static void drawNotesIcon(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF1C1E24 : 0xFFFFFFFF, dark ? 0xFF14161B : 0xFFF2F4F8);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, s * 0.30f, 0xFFFFD60A, 0xFFF5B800, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s * 0.28f, p);
        p.setShader(null);
        p.setColor(dark ? 0x33FFFFFF : 0xFFD1D5DB);
        p.setStrokeWidth(s * 0.022f);
        for (int i = 0; i < 3; i++) {
            float y = s * (0.46f + i * 0.17f);
            c.drawLine(s * 0.14f, y, s * 0.86f, y, p);
        }
    }

    private static void drawMapsIcon(Canvas c, int s) {
        fillGrad(c, s, 0xFFE8F5E9, 0xFFC8E6C9);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF66BB6A);
        c.drawRect(s * 0.55f, 0, s, s * 0.45f, p);
        p.setColor(0xFFFFCA28);
        c.drawRect(0, s * 0.62f, s, s * 0.78f, p);
        p.setColor(0xFF2979FF);
        c.drawRect(s * 0.32f, 0, s * 0.50f, s, p);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(s * 0.41f, s * 0.56f, s * 0.21f, p);
        p.setColor(0xFF0A84FF);
        c.drawCircle(s * 0.41f, s * 0.56f, s * 0.16f, p);
        Path nav = new Path();
        nav.moveTo(s * 0.41f, s * 0.45f);
        nav.lineTo(s * 0.49f, s * 0.64f);
        nav.lineTo(s * 0.41f, s * 0.60f);
        nav.lineTo(s * 0.33f, s * 0.64f);
        nav.close();
        p.setColor(0xFFFFFFFF);
        c.drawPath(nav, p);
    }

    private static void drawMusicNotes(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStrokeWidth(s * 0.07f);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(s * 0.38f, s * 0.30f, s * 0.72f, s * 0.22f, p);
        p.setStrokeWidth(s * 0.055f);
        c.drawLine(s * 0.38f, s * 0.30f, s * 0.38f, s * 0.68f, p);
        c.drawLine(s * 0.72f, s * 0.22f, s * 0.72f, s * 0.60f, p);
        c.drawOval(new RectF(s * 0.22f, s * 0.61f, s * 0.41f, s * 0.76f), p);
        c.drawOval(new RectF(s * 0.56f, s * 0.53f, s * 0.75f, s * 0.68f), p);
    }

    private static void drawWeatherArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(s * 0.65f, s * 0.34f, s * 0.20f,
                0xFFFFE55C, 0xFFFFB800, Shader.TileMode.CLAMP));
        c.drawCircle(s * 0.65f, s * 0.34f, s * 0.18f, p);
        p.setShader(new LinearGradient(0, s * 0.42f, 0, s * 0.78f, 0xFAFFFFFF, 0xD4D8EEFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(s * 0.16f, s * 0.50f, s * 0.80f, s * 0.76f), s * 0.13f, s * 0.13f, p);
        c.drawCircle(s * 0.40f, s * 0.50f, s * 0.16f, p);
        c.drawCircle(s * 0.58f, s * 0.53f, s * 0.12f, p);
    }

    private static void drawCalculatorArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF3E414A);
        c.drawRoundRect(new RectF(s * 0.16f, s * 0.16f, s * 0.84f, s * 0.34f), s * 0.06f, s * 0.06f, p);
        for (int r = 0; r < 3; r++) {
            for (int col = 0; col < 3; col++) {
                p.setColor(col == 2 ? 0xFFFF9F0A : 0xFF6E717C);
                float cx = s * (0.26f + col * 0.24f);
                float cy = s * (0.48f + r * 0.16f);
                c.drawCircle(cx, cy, s * 0.065f, p);
            }
        }
    }

    private static void drawFolderArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, s * 0.24f, 0, s * 0.78f, 0xFF42B4FF, 0xFF007AFF, Shader.TileMode.CLAMP));
        Path tab = new Path();
        tab.moveTo(s * 0.16f, s * 0.34f);
        tab.lineTo(s * 0.16f, s * 0.25f);
        tab.lineTo(s * 0.43f, s * 0.25f);
        tab.lineTo(s * 0.50f, s * 0.34f);
        tab.close();
        c.drawPath(tab, p);
        c.drawRoundRect(new RectF(s * 0.16f, s * 0.32f, s * 0.84f, s * 0.77f), s * 0.08f, s * 0.08f, p);
    }

    private static void drawContactsArt(Canvas c, int s, boolean dark) {
        fillGrad(c, s, dark ? 0xFF2B2E36 : 0xFFDADCD6, dark ? 0xFF1A1C22 : 0xFFC2C4BE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] tabs = {0xFF5AC8FA, 0xFFFF9500, 0xFF34C759, 0xFF8E8E93};
        for (int i = 0; i < 4; i++) {
            p.setColor(tabs[i]);
            c.drawRect(s * 0.84f, s * (i * 0.25f), s, s * ((i + 1) * 0.25f), p);
        }
        p.setColor(dark ? 0xFF3E424D : 0xFF9E9FA4);
        c.drawCircle(s * 0.44f, s * 0.50f, s * 0.27f, p);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(s * 0.44f, s * 0.41f, s * 0.095f, p);
        c.drawArc(new RectF(s * 0.27f, s * 0.53f, s * 0.61f, s * 0.82f), 180, 180, true, p);
    }

    private static void drawGearsArt(Canvas c, int s) {
        float cx = s * 0.5f, cy = s * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF2C2E34);
        c.drawCircle(cx, cy, s * 0.37f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFFE5E7EB);
        p.setStrokeWidth(s * 0.055f);
        c.drawCircle(cx, cy, s * 0.28f, p);
        p.setStrokeWidth(s * 0.032f);
        c.drawCircle(cx, cy, s * 0.11f, p);
        for (int i = 0; i < 16; i++) {
            double a = i * Math.PI / 8.0;
            c.drawLine(cx + (float) Math.cos(a) * s * 0.30f, cy + (float) Math.sin(a) * s * 0.30f,
                    cx + (float) Math.cos(a) * s * 0.38f, cy + (float) Math.sin(a) * s * 0.38f, p);
        }
        for (int i = 0; i < 3; i++) {
            double a = i * 2.0 * Math.PI / 3.0 - Math.PI / 2.0;
            c.drawLine(cx + (float) Math.cos(a) * s * 0.11f, cy + (float) Math.sin(a) * s * 0.11f,
                    cx + (float) Math.cos(a) * s * 0.26f, cy + (float) Math.sin(a) * s * 0.26f, p);
        }
    }

    private static void drawHeartArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(s * 0.4f, s * 0.2f, s * 0.8f, s * 0.6f,
                0xFFFF5E7E, 0xFFFF2D55, Shader.TileMode.CLAMP));
        Path heart = new Path();
        float x = s * 0.58f, y = s * 0.44f, r = s * 0.18f;
        heart.moveTo(x, y + r * 0.95f);
        heart.cubicTo(x - r * 1.4f, y + r * 0.1f, x - r * 1.1f, y - r * 1.15f, x, y - r * 0.35f);
        heart.cubicTo(x + r * 1.1f, y - r * 1.15f, x + r * 1.4f, y + r * 0.1f, x, y + r * 0.95f);
        heart.close();
        c.drawPath(heart, p);
    }

    private static void drawWalletArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] cards = {0xFF38BDF8, 0xFFFFCC00, 0xFF34C759, 0xFFFF6B4A};
        for (int i = 0; i < 4; i++) {
            p.setColor(cards[i]);
            float top = s * (0.24f + i * 0.065f);
            c.drawRoundRect(new RectF(s * 0.17f, top, s * 0.83f, s * 0.62f), s * 0.06f, s * 0.06f, p);
        }
        p.setColor(0xFFD6C7B8);
        c.drawRoundRect(new RectF(s * 0.15f, s * 0.48f, s * 0.85f, s * 0.78f), s * 0.08f, s * 0.08f, p);
        p.setColor(0xFF1C1E26);
        c.drawArc(new RectF(s * 0.40f, s * 0.42f, s * 0.60f, s * 0.56f), 0, 180, true, p);
    }

    private static void drawStoreArt(Canvas c, int s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.075f);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(s * 0.50f, s * 0.22f, s * 0.25f, s * 0.76f, p);
        c.drawLine(s * 0.50f, s * 0.22f, s * 0.75f, s * 0.76f, p);
        c.drawLine(s * 0.22f, s * 0.62f, s * 0.78f, s * 0.62f, p);
    }

    private static void drawPlayArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(s * 0.3f, s * 0.2f, s * 0.8f, s * 0.8f,
                0xFF38BDF8, 0xFFA855F7, Shader.TileMode.CLAMP));
        Path tri = new Path();
        tri.moveTo(s * 0.36f, s * 0.26f);
        tri.lineTo(s * 0.76f, s * 0.50f);
        tri.lineTo(s * 0.36f, s * 0.74f);
        tri.close();
        c.drawPath(tri, p);
    }

    private static void drawWaveformArt(Canvas c, int s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFF3B30);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(s * 0.042f);
        float[] heights = {0.10f, 0.24f, 0.42f, 0.20f, 0.52f, 0.28f, 0.14f};
        for (int i = 0; i < heights.length; i++) {
            float x = s * (0.20f + i * 0.10f);
            float h = s * heights[i] * 0.5f;
            c.drawLine(x, s * 0.5f - h, x, s * 0.5f + h, p);
        }
    }

    private static boolean has(String hay, String... keys) {
        for (String k : keys) if (hay.contains(k)) return true;
        return false;
    }
}
