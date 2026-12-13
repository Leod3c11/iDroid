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
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Clean-room Liquid Glass widgets: Clock + Date, live Battery & RAM circular gauge,
 * monthly Calendar with today highlight, functional Quick Controls (real flashlight via
 * CameraManager, Wi-Fi panel, Bluetooth, Settings), and interactive Quick Notes.
 */
final class GlassWidgets {
    private GlassWidgets() { }

    /** Square/compact Clock & Date glass widget with live ticking minute updates. */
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
                long delay = 60_000L - (now % 60_000L) + 100L;
                handler.postDelayed(this, delay);
            }
        };

        ClockWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(theme.cardDrawable(26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            weekdayView = new TextView(c);
            weekdayView.setTextSize(12);
            weekdayView.setTypeface(Typeface.DEFAULT_BOLD);
            weekdayView.setTextColor(theme.accentCoral);
            weekdayView.setAllCaps(true);
            weekdayView.setLetterSpacing(0.08f);
            addView(weekdayView);

            timeView = new TextView(c);
            timeView.setTextSize(38);
            timeView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            timeView.setTextColor(theme.textPrimary);
            timeView.setIncludeFontPadding(false);
            LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tlp.topMargin = theme.dp(4);
            addView(timeView, tlp);

            dateView = new TextView(c);
            dateView.setTextSize(13);
            dateView.setTextColor(theme.textSecondary);
            LayoutParams dlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dlp.topMargin = theme.dp(6);
            addView(dateView, dlp);

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                openClock(c);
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

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(tick);
            tick.run();
        }

        @Override
        protected void onDetachedFromWindow() {
            handler.removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        private static void openClock(Context c) {
            try {
                c.startActivity(new Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
    }

    /** Live Battery + Free RAM widget with a circular progress ring. */
    static final class BatteryWidgetView extends LinearLayout {
        private final RingView ring;
        private final TextView statusText;
        private final TextView ramText;
        private final GlassTheme theme;

        BatteryWidgetView(Context c, GlassTheme theme) {
            super(c);
            this.theme = theme;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(theme.cardDrawable(26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            LinearLayout top = new LinearLayout(c);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            ring = new RingView(c, theme);
            top.addView(ring, new LayoutParams(theme.dp(62), theme.dp(62)));

            LinearLayout meta = new LinearLayout(c);
            meta.setOrientation(VERTICAL);
            LayoutParams mlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            mlp.leftMargin = theme.dp(12);

            TextView title = new TextView(c);
            title.setText(R.string.widget_battery);
            title.setTextSize(12);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(theme.textSecondary);
            meta.addView(title);

            statusText = new TextView(c);
            statusText.setTextSize(14);
            statusText.setTypeface(Typeface.DEFAULT_BOLD);
            statusText.setTextColor(theme.textPrimary);
            meta.addView(statusText);

            top.addView(meta, mlp);
            addView(top, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            ramText = new TextView(c);
            ramText.setTextSize(12);
            ramText.setTextColor(theme.textSecondary);
            LayoutParams rlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(10);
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

        private static final class RingView extends View {
            private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF oval = new RectF();
            private final GlassTheme theme;
            private int level = 100;
            private boolean charging;

            RingView(Context c, GlassTheme theme) {
                super(c);
                this.theme = theme;
                float stroke = theme.dpf(6.5f);
                trackPaint.setStyle(Paint.Style.STROKE);
                trackPaint.setStrokeWidth(stroke);
                trackPaint.setColor(theme.dark ? 0x33FFFFFF : 0x26000000);

                arcPaint.setStyle(Paint.Style.STROKE);
                arcPaint.setStrokeWidth(stroke);
                arcPaint.setStrokeCap(Paint.Cap.ROUND);

                textPaint.setColor(theme.textPrimary);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setTextSize(theme.dpf(15));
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

                String label = level + "%";
                float cy = getHeight() * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f;
                canvas.drawText(label, getWidth() * 0.5f, cy, textPaint);
            }
        }
    }

    /** Monthly Calendar card highlighting today in a coral circle. */
    static final class CalendarWidgetView extends LinearLayout {
        CalendarWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(theme.cardDrawable(26));
            int p = theme.dp(14);
            setPadding(p, p, p, p);

            Calendar cal = Calendar.getInstance();
            int today = cal.get(Calendar.DAY_OF_MONTH);
            int daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            Calendar first = (Calendar) cal.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int firstDow = first.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY; // 0..6

            TextView month = new TextView(c);
            month.setText(new SimpleDateFormat("MMMM", Locale.getDefault()).format(cal.getTime())
                    .toUpperCase(Locale.getDefault()));
            month.setTextSize(11);
            month.setTypeface(Typeface.DEFAULT_BOLD);
            month.setTextColor(theme.accentCoral);
            month.setLetterSpacing(0.08f);
            addView(month);

            String[] sym = java.text.DateFormatSymbols.getInstance(Locale.getDefault()).getShortWeekdays();
            LinearLayout hRow = new LinearLayout(c);
            hRow.setOrientation(HORIZONTAL);
            LayoutParams hlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            hlp.topMargin = theme.dp(6);
            for (int d = Calendar.SUNDAY; d <= Calendar.SATURDAY; d++) {
                TextView tv = new TextView(c);
                String s = (sym != null && d < sym.length && sym[d] != null && !sym[d].isEmpty())
                        ? sym[d].substring(0, 1).toUpperCase(Locale.getDefault()) : "";
                tv.setText(s);
                tv.setTextSize(10);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setTextColor(theme.textSecondary);
                tv.setGravity(Gravity.CENTER);
                hRow.addView(tv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            }
            addView(hRow, hlp);

            int day = 1;
            int rows = (firstDow + daysInMonth + 6) / 7;
            for (int r = 0; r < rows; r++) {
                LinearLayout row = new LinearLayout(c);
                row.setOrientation(HORIZONTAL);
                LayoutParams rlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                rlp.topMargin = theme.dp(3);
                for (int col = 0; col < 7; col++) {
                    TextView cell = new TextView(c);
                    cell.setTextSize(11);
                    cell.setGravity(Gravity.CENTER);
                    int cellIdx = r * 7 + col;
                    if (cellIdx >= firstDow && day <= daysInMonth) {
                        cell.setText(String.valueOf(day));
                        if (day == today) {
                            cell.setTextColor(0xFFFFFFFF);
                            cell.setTypeface(Typeface.DEFAULT_BOLD);
                            android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();
                            dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                            dot.setColor(theme.accentCoral);
                            cell.setBackground(dot);
                        } else {
                            cell.setTextColor(theme.textPrimary);
                        }
                        day++;
                    }
                    row.addView(cell, new LayoutParams(0, theme.dp(18), 1));
                }
                addView(row, rlp);
            }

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
        }
    }

    /** Quick Controls pill card: real Flashlight toggle, Wi-Fi, Bluetooth, and System Settings. */
    static final class QuickControlsWidgetView extends LinearLayout {
        private boolean torchOn;
        private String torchCameraId;

        QuickControlsWidgetView(Context c, GlassTheme theme) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(theme.cardDrawable(26));
            int p = theme.dp(14);
            setPadding(p, p, p, p);

            TextView title = new TextView(c);
            title.setText(R.string.widget_controls);
            title.setTextSize(12);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(theme.textSecondary);
            addView(title);

            LinearLayout row = new LinearLayout(c);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            LayoutParams rlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(10);

            View torchBtn = controlButton(c, theme, "🔦", c.getString(R.string.widget_torch), null);
            torchBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                toggleTorch(c, v, theme);
            });
            row.addView(torchBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            row.addView(controlButton(c, theme, "📶", c.getString(R.string.widget_wifi), v -> {
                Intent i = Build.VERSION.SDK_INT >= 29
                        ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_WIFI_SETTINGS);
                safeStart(c, i);
            }), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            row.addView(controlButton(c, theme, "ᛒ", c.getString(R.string.widget_bt),
                    v -> safeStart(c, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))),
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            row.addView(controlButton(c, theme, "⚙", c.getString(R.string.widget_settings),
                    v -> safeStart(c, new Intent(Settings.ACTION_SETTINGS))),
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            addView(row, rlp);
        }

        private View controlButton(Context c, GlassTheme theme, String glyph, String label,
                                   OnClickListener click) {
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setPadding(theme.dp(4), theme.dp(4), theme.dp(4), theme.dp(4));

            TextView badge = new TextView(c);
            badge.setText(glyph);
            badge.setTextSize(20);
            badge.setTextColor(theme.textPrimary);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(theme.pillDrawable());
            col.addView(badge, new LayoutParams(theme.dp(48), theme.dp(48)));

            TextView txt = new TextView(c);
            txt.setText(label);
            txt.setTextSize(11);
            txt.setTextColor(theme.textSecondary);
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
                    View badge = (View) tag;
                    if (torchOn) {
                        android.graphics.drawable.GradientDrawable lit = new android.graphics.drawable.GradientDrawable();
                        lit.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                        lit.setColor(theme.accentAmber);
                        badge.setBackground(lit);
                    } else {
                        badge.setBackground(theme.pillDrawable());
                    }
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
    }

    /** Tap-to-edit Quick Notes card saved in SharedPreferences. */
    static final class NotesWidgetView extends LinearLayout {
        NotesWidgetView(Context c, GlassTheme theme, AppCatalog catalog) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(theme.cardDrawable(26));
            int p = theme.dp(16);
            setPadding(p, p, p, p);

            TextView header = new TextView(c);
            header.setText(R.string.widget_notes);
            header.setTextSize(12);
            header.setTypeface(Typeface.DEFAULT_BOLD);
            header.setTextColor(theme.accentAmber);
            header.setAllCaps(true);
            header.setLetterSpacing(0.08f);
            addView(header);

            TextView body = new TextView(c);
            body.setTextSize(15);
            body.setMaxLines(4);
            body.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams blp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            blp.topMargin = theme.dp(6);
            addView(body, blp);

            Runnable refresh = () -> {
                String saved = catalog.quickNote().trim();
                if (saved.isEmpty()) {
                    body.setText(R.string.widget_notes_placeholder);
                    body.setTextColor(theme.textSecondary);
                } else {
                    body.setText(saved);
                    body.setTextColor(theme.textPrimary);
                }
            };
            refresh.run();

            GlassTheme.attachSpringFeedback(this);
            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                EditText input = new EditText(c);
                input.setText(catalog.quickNote());
                input.setMinLines(3);
                input.setGravity(Gravity.TOP | Gravity.START);
                int pad = theme.dp(18);
                LinearLayout wrap = new LinearLayout(c);
                wrap.setPadding(pad, theme.dp(8), pad, 0);
                wrap.addView(input, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                new AlertDialog.Builder(c)
                        .setTitle(R.string.widget_notes)
                        .setView(wrap)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.save, (d, which) -> {
                            catalog.setQuickNote(input.getText().toString());
                            refresh.run();
                        })
                        .show();
            });
        }
    }
}
