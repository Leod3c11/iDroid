// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Clean-room Liquid Glass widgets designed for visual fidelity:
 * - {@link WeatherWidgetView}: atmospheric sky-blue square widget with live Open-Meteo data.
 * - {@link CalendarDayWidgetView}: dark charcoal-glass day card (red weekday + large light day).
 * - {@link TodayOverviewCardView}: tall editorial-style dark glass card for the Today page.
 * - {@link ClockWidgetView} & {@link BatteryWidgetView}: live clock and battery+RAM ring cards.
 */
final class GlassWidgets {
    private static final ExecutorService NET = Executors.newSingleThreadExecutor();
    private static final long WEATHER_TTL_MS = 20 * 60 * 1000L;

    private GlassWidgets() { }

    /** Square sky-blue glass Weather widget with live Open-Meteo lookup (no API key). */
    static final class WeatherWidgetView extends LinearLayout {
        private final AppCatalog catalog;
        private final GlassTheme theme;
        private final TextView cityView;
        private final TextView tempView;
        private final TextView condView;
        private final TextView rangeView;
        private final TextView fallbackView;
        private final LinearLayout dataBox;

        WeatherWidgetView(Context c, GlassTheme theme, AppCatalog catalog) {
            super(c);
            this.catalog = catalog;
            this.theme = theme;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setBackground(theme.weatherWidgetDrawable(this, 26));
            int p = theme.dp(15);
            setPadding(p, p, p, p);

            dataBox = new LinearLayout(c);
            dataBox.setOrientation(VERTICAL);
            dataBox.setLayoutParams(new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            cityView = new TextView(c);
            cityView.setTextSize(14);
            cityView.setTypeface(Typeface.DEFAULT_BOLD);
            cityView.setTextColor(0xFFFFFFFF);
            cityView.setSingleLine(true);
            cityView.setEllipsize(TextUtils.TruncateAt.END);
            dataBox.addView(cityView);

            tempView = new TextView(c);
            tempView.setTextSize(42);
            tempView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            tempView.setTextColor(0xFFFFFFFF);
            tempView.setIncludeFontPadding(false);
            LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tlp.topMargin = theme.dp(2);
            dataBox.addView(tempView, tlp);

            View spacer = new View(c);
            dataBox.addView(spacer, new LayoutParams(1, 0, 1));

            condView = new TextView(c);
            condView.setTextSize(12.5f);
            condView.setTypeface(Typeface.DEFAULT_BOLD);
            condView.setTextColor(0xF0FFFFFF);
            condView.setSingleLine(true);
            condView.setEllipsize(TextUtils.TruncateAt.END);
            dataBox.addView(condView);

            rangeView = new TextView(c);
            rangeView.setTextSize(11.5f);
            rangeView.setTextColor(0xD8E0F2FE);
            LayoutParams rlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(1);
            dataBox.addView(rangeView, rlp);

            fallbackView = new TextView(c);
            fallbackView.setText(R.string.widget_weather_unavailable);
            fallbackView.setTextSize(15);
            fallbackView.setTypeface(Typeface.DEFAULT_BOLD);
            fallbackView.setTextColor(0xCCE0F2FE);
            fallbackView.setGravity(Gravity.CENTER);
            fallbackView.setLineSpacing(0, 1.15f);

            addView(dataBox);
            addView(fallbackView, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                promptCity(c);
            });

            renderSnapshot(catalog.cachedWeather());
            refreshIfStale(false);
        }

        private void promptCity(Context c) {
            EditText input = new EditText(c);
            input.setHint(R.string.widget_weather_city_hint);
            input.setText(catalog.weatherCity());
            input.setSingleLine(true);
            LinearLayout wrap = new LinearLayout(c);
            int pad = theme.dp(20);
            wrap.setPadding(pad, theme.dp(8), pad, 0);
            wrap.addView(input, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            new AlertDialog.Builder(c)
                    .setTitle(R.string.widget_weather_city_prompt)
                    .setView(wrap)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save, (d, which) -> {
                        String city = input.getText().toString().trim();
                        if (!city.isEmpty()) {
                            catalog.setWeatherCity(city);
                            refreshIfStale(true);
                        }
                    })
                    .show();
        }

        private void renderSnapshot(AppCatalog.WeatherSnapshot snap) {
            if (snap == null) {
                dataBox.setVisibility(GONE);
                fallbackView.setVisibility(VISIBLE);
                return;
            }
            fallbackView.setVisibility(GONE);
            dataBox.setVisibility(VISIBLE);
            cityView.setText(snap.city);
            tempView.setText(snap.tempC + "°");
            condView.setText(weatherGlyph(snap.wmoCode) + " " + weatherLabel(snap.wmoCode));
            boolean pt = Locale.getDefault().getLanguage().startsWith("pt");
            rangeView.setText(pt
                    ? "Máx:" + snap.highC + "°  Mín:" + snap.lowC + "°"
                    : "H:" + snap.highC + "°  L:" + snap.lowC + "°");
        }

        void refreshIfStale(boolean force) {
            AppCatalog.WeatherSnapshot cached = catalog.cachedWeather();
            long now = System.currentTimeMillis();
            if (!force && cached != null && now - cached.fetchedAt < WEATHER_TTL_MS) return;
            final String queryCity = catalog.weatherCity();
            if (queryCity == null || queryCity.trim().isEmpty()) return;
            NET.execute(() -> {
                AppCatalog.WeatherSnapshot fresh = fetchOpenMeteo(queryCity.trim());
                if (fresh != null) {
                    catalog.saveWeather(fresh);
                    post(() -> renderSnapshot(fresh));
                }
            });
        }

        private static AppCatalog.WeatherSnapshot fetchOpenMeteo(String city) {
            try {
                String geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name="
                        + URLEncoder.encode(city, "UTF-8") + "&count=1&language=pt&format=json";
                JSONObject geo = new JSONObject(httpGet(geoUrl));
                JSONArray results = geo.optJSONArray("results");
                if (results == null || results.length() == 0) return null;
                JSONObject loc = results.getJSONObject(0);
                double lat = loc.getDouble("latitude");
                double lon = loc.getDouble("longitude");
                String resolvedName = loc.optString("name", city);

                String wxUrl = String.format(Locale.ROOT,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                                + "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min"
                                + "&timezone=auto&forecast_days=1", lat, lon);
                JSONObject wx = new JSONObject(httpGet(wxUrl));
                JSONObject cur = wx.getJSONObject("current");
                JSONObject daily = wx.getJSONObject("daily");
                int temp = (int) Math.round(cur.getDouble("temperature_2m"));
                int code = cur.optInt("weather_code", 0);
                int hi = (int) Math.round(daily.getJSONArray("temperature_2m_max").getDouble(0));
                int lo = (int) Math.round(daily.getJSONArray("temperature_2m_min").getDouble(0));
                return new AppCatalog.WeatherSnapshot(resolvedName, temp, hi, lo, code, System.currentTimeMillis());
            } catch (Exception ignored) {
                return null;
            }
        }

        private static String httpGet(String urlStr) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                for (String line; (line = r.readLine()) != null; ) sb.append(line);
                return sb.toString();
            } finally {
                conn.disconnect();
            }
        }

        private static String weatherGlyph(int code) {
            if (code == 0) return "☀";
            if (code <= 2) return "⛅";
            if (code == 3 || code == 45 || code == 48) return "☁";
            if (code >= 95) return "⛈";
            if (code >= 71 && code <= 77) return "❄";
            return "🌧";
        }

        private static String weatherLabel(int code) {
            boolean pt = Locale.getDefault().getLanguage().startsWith("pt");
            if (code == 0) return pt ? "Céu Limpo" : "Clear";
            if (code <= 2) return pt ? "Parc. Nublado" : "Partly Cloudy";
            if (code == 3) return pt ? "Nublado" : "Cloudy";
            if (code == 45 || code == 48) return pt ? "Neblina" : "Fog";
            if (code >= 95) return pt ? "Tempestade" : "Storm";
            if (code >= 71 && code <= 77) return pt ? "Neve" : "Snow";
            return pt ? "Chuva" : "Rain";
        }
    }

    /** Square dark-glass Calendar card matching the reference: coral weekday + big light day + status. */
    static final class CalendarDayWidgetView extends LinearLayout {
        private final TextView weekdayView;
        private final TextView dayNumView;
        private final TextView eventsView;

        CalendarDayWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(theme.darkWidgetDrawable(this, 26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            weekdayView = new TextView(c);
            weekdayView.setTextSize(11.5f);
            weekdayView.setTypeface(Typeface.DEFAULT_BOLD);
            weekdayView.setTextColor(theme.accentCoral);
            weekdayView.setAllCaps(true);
            weekdayView.setLetterSpacing(0.06f);
            addView(weekdayView);

            dayNumView = new TextView(c);
            dayNumView.setTextSize(40);
            dayNumView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            dayNumView.setTextColor(0xF7FFFFFF);
            dayNumView.setIncludeFontPadding(false);
            LayoutParams dlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dlp.topMargin = theme.dp(2);
            addView(dayNumView, dlp);

            View spacer = new View(c);
            addView(spacer, new LayoutParams(1, 0, 1));

            eventsView = new TextView(c);
            eventsView.setText(R.string.widget_no_events);
            eventsView.setTextSize(13.5f);
            eventsView.setTextColor(0x88FFFFFF);
            eventsView.setMaxLines(2);
            eventsView.setEllipsize(TextUtils.TruncateAt.END);
            addView(eventsView);

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                try {
                    Intent i = new Intent(Intent.ACTION_MAIN);
                    i.addCategory(Intent.CATEGORY_APP_CALENDAR);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                } catch (ActivityNotFoundException ignored) { }
            });
            refresh();
        }

        void refresh() {
            Locale loc = Locale.getDefault();
            Date now = new Date();
            weekdayView.setText(new SimpleDateFormat("EEEE", loc).format(now));
            dayNumView.setText(new SimpleDateFormat("d", loc).format(now));
        }
    }

    /** Large dark editorial glass card for the Today page (Device, Controls, Pinned Note). */
    static final class TodayOverviewCardView extends LinearLayout {
        private final BatteryWidgetView.RingView batRing;
        private final TextView batHeadline;
        private final TextView memDetail;
        private final TextView clockLine;
        private boolean torchOn;
        private String torchCameraId;

        TodayOverviewCardView(Context c, GlassTheme theme, AppCatalog catalog) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(theme.darkWidgetDrawable(this, 28));
            int p = theme.dp(18);
            setPadding(p, p, p, p);

            // Section 1: Today Overview (Coral heading).
            addSectionHeading(c, theme, R.string.widget_today_overview, theme.accentCoral, 0);
            clockLine = new TextView(c);
            clockLine.setTextSize(18);
            clockLine.setTypeface(Typeface.DEFAULT_BOLD);
            clockLine.setTextColor(0xF5FFFFFF);
            LayoutParams clp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            clp.topMargin = theme.dp(4);
            addView(clockLine, clp);

            addDivider(c, theme);

            // Section 2: Device & Battery (Amber heading).
            addSectionHeading(c, theme, R.string.widget_system_section, theme.accentAmber, 0);
            LinearLayout batRow = new LinearLayout(c);
            batRow.setOrientation(HORIZONTAL);
            batRow.setGravity(Gravity.CENTER_VERTICAL);
            LayoutParams brlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            brlp.topMargin = theme.dp(10);

            batRing = new BatteryWidgetView.RingView(c, theme, true);
            batRow.addView(batRing, new LayoutParams(theme.dp(56), theme.dp(56)));

            LinearLayout batTexts = new LinearLayout(c);
            batTexts.setOrientation(VERTICAL);
            LayoutParams btlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            btlp.leftMargin = theme.dp(14);

            batHeadline = new TextView(c);
            batHeadline.setTextSize(15.5f);
            batHeadline.setTypeface(Typeface.DEFAULT_BOLD);
            batHeadline.setTextColor(0xF5FFFFFF);
            batTexts.addView(batHeadline);

            memDetail = new TextView(c);
            memDetail.setTextSize(12.5f);
            memDetail.setTextColor(0x9AFFFFFF);
            LayoutParams mdlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            mdlp.topMargin = theme.dp(3);
            batTexts.addView(memDetail, mdlp);

            batRow.addView(batTexts, btlp);
            addView(batRow, brlp);

            addDivider(c, theme);

            // Section 3: Quick Controls (Purple heading).
            addSectionHeading(c, theme, R.string.widget_controls_section, theme.accentPurple, 0);
            LinearLayout ctrlRow = new LinearLayout(c);
            ctrlRow.setOrientation(HORIZONTAL);
            ctrlRow.setGravity(Gravity.CENTER);
            LayoutParams crlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            crlp.topMargin = theme.dp(12);

            View torchBtn = controlChip(c, theme, GlassGlyphs.Glyph.TORCH, c.getString(R.string.widget_torch), null);
            torchBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                toggleTorch(c, v, theme);
            });
            ctrlRow.addView(torchBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            ctrlRow.addView(controlChip(c, theme, GlassGlyphs.Glyph.WIFI, c.getString(R.string.widget_wifi), v -> {
                Intent i = Build.VERSION.SDK_INT >= 29
                        ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_WIFI_SETTINGS);
                safeStart(c, i);
            }), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            ctrlRow.addView(controlChip(c, theme, GlassGlyphs.Glyph.BLUETOOTH, c.getString(R.string.widget_bt),
                    v -> safeStart(c, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))),
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            ctrlRow.addView(controlChip(c, theme, GlassGlyphs.Glyph.SETTINGS, c.getString(R.string.widget_settings),
                    v -> safeStart(c, new Intent(c, GlassSettingsActivity.class))),
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            addView(ctrlRow, crlp);

            addDivider(c, theme);

            // Section 4: Pinned Note (Blue heading).
            addSectionHeading(c, theme, R.string.widget_notes_section, theme.accentBlue, 0);
            TextView noteBody = new TextView(c);
            noteBody.setTextSize(14.5f);
            noteBody.setMaxLines(4);
            noteBody.setEllipsize(TextUtils.TruncateAt.END);
            noteBody.setLineSpacing(0, 1.2f);
            LayoutParams nblp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            nblp.topMargin = theme.dp(6);
            addView(noteBody, nblp);

            Runnable refreshNote = () -> {
                String saved = catalog.quickNote().trim();
                if (saved.isEmpty()) {
                    noteBody.setText(R.string.widget_notes_placeholder);
                    noteBody.setTextColor(0x78FFFFFF);
                } else {
                    noteBody.setText(saved);
                    noteBody.setTextColor(0xECFFFFFF);
                }
            };
            refreshNote.run();
            noteBody.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                EditText input = new EditText(c);
                input.setText(catalog.quickNote());
                input.setMinLines(3);
                input.setGravity(Gravity.TOP | Gravity.START);
                LinearLayout wrap = new LinearLayout(c);
                int pad = theme.dp(20);
                wrap.setPadding(pad, theme.dp(8), pad, 0);
                wrap.addView(input, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                new AlertDialog.Builder(c)
                        .setTitle(R.string.widget_notes)
                        .setView(wrap)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.save, (d, w) -> {
                            catalog.setQuickNote(input.getText().toString());
                            refreshNote.run();
                        })
                        .show();
            });

            refresh();
        }

        void refresh() {
            Context c = getContext();
            Locale loc = Locale.getDefault();
            Date now = new Date();
            String pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, "EEEEdMMM");
            String dateStr = new SimpleDateFormat(pattern, loc).format(now);
            String timeStr = new SimpleDateFormat("HH:mm", loc).format(now);
            clockLine.setText(timeStr + "  ·  " + capitalize(dateStr));

            Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int pct = 100;
            boolean charging = false;
            float tempC = 0f;
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) pct = Math.round(100f * level / scale);
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING
                        || st == BatteryManager.BATTERY_STATUS_FULL;
                tempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            }
            batRing.setLevel(pct, charging);
            batHeadline.setText(Build.MODEL + "  ·  "
                    + c.getString(charging ? R.string.widget_charging : R.string.widget_on_battery));

            StringBuilder meta = new StringBuilder();
            ActivityManager am = c.getSystemService(ActivityManager.class);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                meta.append(String.format(loc, "%.1f GB RAM", mi.availMem / (1024.0 * 1024.0 * 1024.0)));
            }
            try {
                StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                double gbFree = sf.getAvailableBytes() / (1024.0 * 1024.0 * 1024.0);
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append(String.format(loc, "%.0f GB livre", gbFree));
            } catch (RuntimeException ignored) { }
            if (tempC > 5f) {
                meta.append(String.format(loc, "  ·  %.0f°C", tempC));
            }
            memDetail.setText(meta.toString());
        }

        private void addSectionHeading(Context c, GlassTheme theme, int resId, int color, int topDp) {
            TextView tv = new TextView(c);
            tv.setText(resId);
            tv.setTextSize(15);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(color);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.topMargin = theme.dp(topDp);
            addView(tv, lp);
        }

        private void addDivider(Context c, GlassTheme theme) {
            View div = new View(c);
            div.setBackgroundColor(0x22FFFFFF);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f)));
            lp.topMargin = theme.dp(15);
            lp.bottomMargin = theme.dp(14);
            addView(div, lp);
        }

        private View controlChip(Context c, GlassTheme theme, GlassGlyphs.Glyph glyph, String label,
                                 OnClickListener click) {
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            android.widget.FrameLayout badge = new android.widget.FrameLayout(c);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0x28FFFFFF);
            bg.setStroke(theme.dp(0.8f), 0x38FFFFFF);
            badge.setBackground(bg);

            android.widget.ImageView iv = new android.widget.ImageView(c);
            int px = theme.dp(22);
            iv.setImageDrawable(GlassGlyphs.icon(glyph, 0xF5FFFFFF, px));
            badge.addView(iv, new android.widget.FrameLayout.LayoutParams(px, px, Gravity.CENTER));
            col.addView(badge, new LayoutParams(theme.dp(46), theme.dp(46)));

            TextView txt = new TextView(c);
            txt.setText(label);
            txt.setTextSize(11);
            txt.setTextColor(0xB8FFFFFF);
            txt.setSingleLine(true);
            txt.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tlp.topMargin = theme.dp(5);
            col.addView(txt, tlp);

            GlassTheme.attachSpringFeedback(col);
            if (click != null) {
                col.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    click.onClick(v);
                });
            }
            col.setTag(badge);
            return col;
        }

        private void toggleTorch(Context c, View btn, GlassTheme theme) {
            CameraManager cm = c.getSystemService(CameraManager.class);
            if (cm == null) {
                Toast.makeText(c, R.string.torch_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                if (torchCameraId == null) {
                    for (String id : cm.getCameraIdList()) {
                        CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                        Boolean flash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                        Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                        if (Boolean.TRUE.equals(flash)
                                && (facing == null || facing == CameraCharacteristics.LENS_FACING_BACK)) {
                            torchCameraId = id;
                            break;
                        }
                    }
                }
                if (torchCameraId == null) {
                    Toast.makeText(c, R.string.torch_unavailable, Toast.LENGTH_SHORT).show();
                    return;
                }
                torchOn = !torchOn;
                cm.setTorchMode(torchCameraId, torchOn);
                Object tag = btn.getTag();
                if (tag instanceof View) {
                    GradientDrawable bg = new GradientDrawable();
                    bg.setShape(GradientDrawable.OVAL);
                    bg.setColor(torchOn ? theme.accentAmber : 0x28FFFFFF);
                    bg.setStroke(theme.dp(0.8f), torchOn ? 0xAAFFFFFF : 0x38FFFFFF);
                    ((View) tag).setBackground(bg);
                }
            } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
                torchOn = false;
                Toast.makeText(c, R.string.torch_unavailable, Toast.LENGTH_SHORT).show();
            }
        }

        private static void safeStart(Context c, Intent i) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { c.startActivity(i); }
            catch (ActivityNotFoundException | SecurityException ignored) { }
        }

        private static String capitalize(String s) {
            if (s == null || s.isEmpty()) return "";
            return s.substring(0, 1).toUpperCase(Locale.getDefault()) + s.substring(1);
        }
    }

    /** Alternate square Clock widget (for users choosing Clock + Battery on Page 1). */
    static final class ClockWidgetView extends LinearLayout {
        private final TextView weekdayView;
        private final TextView timeView;
        private final TextView dateView;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                updateTime();
                long now = System.currentTimeMillis();
                handler.postDelayed(this, 60_000L - (now % 60_000L) + 100L);
            }
        };

        ClockWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(theme.darkWidgetDrawable(this, 26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            weekdayView = new TextView(c);
            weekdayView.setTextSize(11.5f);
            weekdayView.setTypeface(Typeface.DEFAULT_BOLD);
            weekdayView.setTextColor(theme.accentCoral);
            weekdayView.setAllCaps(true);
            weekdayView.setLetterSpacing(0.06f);
            addView(weekdayView);

            timeView = new TextView(c);
            timeView.setTextSize(38);
            timeView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            timeView.setTextColor(0xF7FFFFFF);
            timeView.setIncludeFontPadding(false);
            LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tlp.topMargin = theme.dp(4);
            addView(timeView, tlp);

            dateView = new TextView(c);
            dateView.setTextSize(13);
            dateView.setTextColor(0x9AFFFFFF);
            LayoutParams dlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dlp.topMargin = theme.dp(8);
            addView(dateView, dlp);

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                try {
                    c.startActivity(new Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException | SecurityException ignored) { }
            });
            updateTime();
        }

        void updateTime() {
            Locale loc = Locale.getDefault();
            Date now = new Date();
            weekdayView.setText(new SimpleDateFormat("EEEE", loc).format(now));
            timeView.setText(new SimpleDateFormat("HH:mm", loc).format(now));
            String pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, "MMMd");
            dateView.setText(new SimpleDateFormat(pattern, loc).format(now));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(tick);
            tick.run();
        }

        @Override protected void onDetachedFromWindow() {
            handler.removeCallbacks(tick);
            super.onDetachedFromWindow();
        }
    }

    /** Alternate square Battery + RAM widget (for users choosing Clock + Battery on Page 1). */
    static final class BatteryWidgetView extends LinearLayout {
        private final RingView ring;
        private final TextView statusText;
        private final TextView ramText;

        BatteryWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(theme.darkWidgetDrawable(this, 26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            LinearLayout top = new LinearLayout(c);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            ring = new RingView(c, theme, true);
            top.addView(ring, new LayoutParams(theme.dp(60), theme.dp(60)));

            LinearLayout meta = new LinearLayout(c);
            meta.setOrientation(VERTICAL);
            LayoutParams mlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            mlp.leftMargin = theme.dp(10);

            TextView title = new TextView(c);
            title.setText(R.string.widget_battery);
            title.setTextSize(11.5f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0x9AFFFFFF);
            meta.addView(title);

            statusText = new TextView(c);
            statusText.setTextSize(13.5f);
            statusText.setTypeface(Typeface.DEFAULT_BOLD);
            statusText.setTextColor(0xF7FFFFFF);
            meta.addView(statusText);

            top.addView(meta, mlp);
            addView(top, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            ramText = new TextView(c);
            ramText.setTextSize(12);
            ramText.setTextColor(0x9AFFFFFF);
            LayoutParams rlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(12);
            addView(ramText, rlp);

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                try {
                    c.startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException ignored) { }
            });
            refresh();
        }

        void refresh() {
            Context c = getContext();
            Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int pct = 100;
            boolean charging = false;
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) pct = Math.round(100f * level / scale);
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING
                        || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            ring.setLevel(pct, charging);
            statusText.setText(charging ? R.string.widget_charging : R.string.widget_on_battery);

            ActivityManager am = c.getSystemService(ActivityManager.class);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                String free = String.format(Locale.getDefault(), "%.1f GB RAM",
                        mi.availMem / (1024.0 * 1024.0 * 1024.0));
                ramText.setText(c.getString(R.string.widget_ram_free, free));
            }
        }

        static final class RingView extends View {
            private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF oval = new RectF();
            private final GlassTheme theme;
            private int level = 100;
            private boolean charging;

            RingView(Context c, GlassTheme theme, boolean forceLightText) {
                super(c);
                this.theme = theme;
                float stroke = theme.dpf(6f);
                trackPaint.setStyle(Paint.Style.STROKE);
                trackPaint.setStrokeWidth(stroke);
                trackPaint.setColor(forceLightText || theme.dark ? 0x33FFFFFF : 0x26000000);

                arcPaint.setStyle(Paint.Style.STROKE);
                arcPaint.setStrokeWidth(stroke);
                arcPaint.setStrokeCap(Paint.Cap.ROUND);

                textPaint.setColor(forceLightText ? 0xF7FFFFFF : theme.textPrimary);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setTextSize(theme.dpf(14.5f));
                textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            }

            void setLevel(int pct, boolean isCharging) {
                this.level = Math.max(0, Math.min(100, pct));
                this.charging = isCharging;
                invalidate();
            }

            @Override
            protected void onDraw(Canvas canvas) {
                float pad = arcPaint.getStrokeWidth() * 0.6f;
                oval.set(pad, pad, getWidth() - pad, getHeight() - pad);
                canvas.drawArc(oval, 0, 360, false, trackPaint);
                int color = charging ? theme.accentGreen
                        : level <= 15 ? theme.accentCoral
                        : level <= 30 ? theme.accentAmber : theme.accentGreen;
                arcPaint.setColor(color);
                canvas.drawArc(oval, -90, 360f * level / 100f, false, arcPaint);
                float cy = getHeight() * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f;
                canvas.drawText(level + "%", getWidth() * 0.5f, cy, textPaint);
            }
        }
    }
}
