// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen OLED dark Settings screen modeled after the reference grouped-card aesthetic:
 * pure black backdrop, device header card with geometric ring emblem, rounded charcoal groups
 * with colored squircle icon badges, pill switches, live procedural wallpaper gallery, and a
 * floating bottom glass search bar that filters every setting in real time.
 */
public final class GlassSettingsActivity extends Activity {
    private static final int BG_BLACK = 0xFF000000;
    private static final int CARD_BG = 0xFF1C1C1E;
    private static final int DIVIDER = 0xFF2C2C2E;
    private static final int TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int TEXT_SECONDARY = 0xFF8E8E93;
    private static final int CHEVRON = 0xFF5A5A60;
    private static final int GREEN_ON = 0xFF30D158;

    private AppCatalog catalog;
    private LinearLayout listBody;
    private EditText searchBox;
    private String filter = "";
    private float density;
    private boolean paused;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        catalog = new AppCatalog(this);

        getWindow().setStatusBarColor(BG_BLACK);
        getWindow().setNavigationBarColor(BG_BLACK);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG_BLACK);
        root.setFitsSystemWindows(true);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(88));

        // Top bar: Back chevron + large bold "Settings" title.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(4), 0, dp(12));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(34);
        back.setTextColor(0xFF0A84FF);
        back.setPadding(dp(2), 0, dp(14), dp(3));
        back.setOnClickListener(v -> finish());
        header.addView(back);

        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextSize(32);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_PRIMARY);
        header.addView(title);
        content.addView(header);

        listBody = new LinearLayout(this);
        listBody.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBody);

        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating bottom dark-glass search bar matching reference screenshot 5.
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(0xEE1F1F24);
        searchBg.setCornerRadius(dp(999));
        searchBg.setStroke(dp(0.8f), 0x44FFFFFF);
        searchWrap.setBackground(searchBg);
        searchWrap.setPadding(dp(16), dp(2), dp(16), dp(2));

        ImageView mag = new ImageView(this);
        int magPx = dp(17);
        mag.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.SEARCH, TEXT_SECONDARY, magPx));
        searchWrap.addView(mag, new LinearLayout.LayoutParams(magPx, magPx));

        searchBox = new EditText(this);
        searchBox.setHint(R.string.settings_search);
        searchBox.setHintTextColor(TEXT_SECONDARY);
        searchBox.setTextColor(TEXT_PRIMARY);
        searchBox.setTextSize(16);
        searchBox.setBackground(null);
        searchBox.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(44), 1);
        slp.leftMargin = dp(8);
        searchWrap.addView(searchBox, slp);

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.getDefault());
                render();
            }
        });

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        blp.leftMargin = dp(18);
        blp.rightMargin = dp(18);
        blp.bottomMargin = dp(14);
        root.addView(searchWrap, blp);

        setContentView(root);
        render();
    }

    @Override
    protected void onPause() {
        paused = true;
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (paused) {
            paused = false;
            render();
        }
    }

    private void render() {
        listBody.removeAllViews();

        if (filter.isEmpty()) {
            listBody.addView(buildDeviceCard());
        }

        // Group 1: Connectivity & Battery (matching top section of reference screenshot 5).
        List<RowSpec> g1 = new ArrayList<>();
        g1.add(RowSpec.link(0xFF0A84FF, GlassGlyphs.Glyph.WIFI, getString(R.string.settings_wifi), null,
                () -> safeStart(new Intent(Settings.ACTION_WIFI_SETTINGS))));
        g1.add(RowSpec.link(0xFF0A84FF, GlassGlyphs.Glyph.BLUETOOTH, getString(R.string.settings_bluetooth), null,
                () -> safeStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))));
        g1.add(RowSpec.link(0xFF30D158, GlassGlyphs.Glyph.BATTERY, getString(R.string.settings_battery), null,
                () -> safeStart(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY))));
        addGroup(g1);

        // Group 2: Theme, Icons, Wallpaper, Widgets & Layout.
        List<RowSpec> g2 = new ArrayList<>();
        g2.add(RowSpec.toggle(0xFF5856D6, GlassGlyphs.Glyph.CUSTOMIZE, getString(R.string.settings_icon_theme),
                catalog.iconThemeEnabled(), checked -> {
                    catalog.setIconThemeEnabled(checked);
                    GlassTheme.clearIconCache();
                }));

        g2.add(RowSpec.link(0xFFAF52DE, GlassGlyphs.Glyph.APPEARANCE, getString(R.string.settings_icon_style),
                iconStyleLabel(catalog.iconStyle()), this::chooseIconStyle));

        String styleVal = catalog.glassStyle() == GlassTheme.STYLE_LIGHT
                ? getString(R.string.settings_style_light)
                : catalog.glassStyle() == GlassTheme.STYLE_AUTO
                ? getString(R.string.settings_style_auto)
                : getString(R.string.settings_style_dark);
        g2.add(RowSpec.link(0xFF2C2C2E, GlassGlyphs.Glyph.APPEARANCE, getString(R.string.settings_glass_style),
                styleVal, this::chooseGlassStyle));

        g2.add(RowSpec.link(0xFF32ADE6, GlassGlyphs.Glyph.WALLPAPER, getString(R.string.settings_wallpaper_theme),
                wallpaperLabel(catalog.wallpaperPreset()), this::showWallpaperGallery));

        String gridVal = catalog.gridColumns() == 5
                ? getString(R.string.settings_grid_5)
                : getString(R.string.settings_grid_4);
        g2.add(RowSpec.link(0xFF0A84FF, GlassGlyphs.Glyph.GRID, getString(R.string.settings_grid), gridVal, () -> {
            catalog.setGridColumns(catalog.gridColumns() == 4 ? 5 : 4);
            render();
        }));

        String widgetVal = catalog.homeWidgetPreset() == AppCatalog.WIDGET_PRESET_CLOCK_BATTERY
                ? getString(R.string.settings_home_widgets_clock)
                : catalog.homeWidgetPreset() == AppCatalog.WIDGET_PRESET_NONE
                ? getString(R.string.settings_home_widgets_off)
                : getString(R.string.settings_home_widgets_on);
        g2.add(RowSpec.link(0xFF5E5CE6, GlassGlyphs.Glyph.WIDGETS, getString(R.string.settings_home_widgets),
                widgetVal, this::chooseHomeWidgets));

        g2.add(RowSpec.link(0xFF38BDF8, GlassGlyphs.Glyph.WEATHER, getString(R.string.settings_weather_city),
                catalog.weatherCity(), this::editWeatherCity));

        g2.add(RowSpec.toggle(0xFF6366F1, GlassGlyphs.Glyph.LABELS, getString(R.string.settings_labels),
                catalog.showLabels(), checked -> catalog.setShowLabels(checked)));

        boolean isDef = isDefaultHome();
        g2.add(RowSpec.link(0xFFFF9F0A, GlassGlyphs.Glyph.HOME, getString(R.string.settings_default_home),
                getString(isDef ? R.string.settings_default_home_active : R.string.settings_default_home_choose),
                this::openHomeSettings));
        addGroup(g2);

        // Group 3: System shortcuts & maintenance.
        List<RowSpec> g3 = new ArrayList<>();
        g3.add(RowSpec.link(0xFF0A84FF, GlassGlyphs.Glyph.DISPLAY, getString(R.string.settings_display), null,
                () -> safeStart(new Intent(Settings.ACTION_DISPLAY_SETTINGS))));
        g3.add(RowSpec.link(0xFFFF375F, GlassGlyphs.Glyph.SOUND, getString(R.string.settings_sound), null,
                () -> safeStart(new Intent(Settings.ACTION_SOUND_SETTINGS))));
        g3.add(RowSpec.link(0xFF5856D6, GlassGlyphs.Glyph.APPS, getString(R.string.settings_apps_android), null,
                () -> safeStart(new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS))));
        g3.add(RowSpec.link(0xFF32ADE6, GlassGlyphs.Glyph.WALLPAPER, getString(R.string.settings_system_wallpaper), null, () -> {
            safeStart(Intent.createChooser(
                    new Intent(Intent.ACTION_SET_WALLPAPER), getString(R.string.settings_system_wallpaper)));
        }));
        int hidden = catalog.hiddenCount();
        if (hidden > 0) {
            g3.add(RowSpec.link(0xFF8E8E93, GlassGlyphs.Glyph.RESET, getString(R.string.settings_reset_hidden),
                    getString(R.string.settings_reset_hidden_count, hidden), () -> {
                        catalog.restoreAllHidden();
                        render();
                    }));
        }
        addGroup(g3);
    }

    private View buildDeviceCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(roundedRect(CARD_BG, dp(22)));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        DotRingEmblem emblem = new DotRingEmblem(this, density);
        card.addView(emblem, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = dp(14);

        TextView name = new TextView(this);
        String devName = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        name.setText(devName);
        name.setTextSize(19);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(TEXT_PRIMARY);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);

        TextView sub = new TextView(this);
        sub.setText(getString(R.string.settings_device_sub, highestRefreshHz()));
        sub.setTextSize(13);
        sub.setTextColor(TEXT_SECONDARY);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2);
        texts.addView(sub, slp);

        card.addView(texts, tlp);

        ImageView chev = new ImageView(this);
        int cpx = dp(15);
        chev.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.CHEVRON, CHEVRON, cpx));
        card.addView(chev, new LinearLayout.LayoutParams(cpx, cpx));

        card.setOnClickListener(v -> safeStart(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)));
        return card;
    }

    private void addGroup(List<RowSpec> rows) {
        List<RowSpec> visible = new ArrayList<>();
        for (RowSpec r : rows) {
            if (filter.isEmpty() || r.title.toLowerCase(Locale.getDefault()).contains(filter)
                    || (r.value != null && r.value.toLowerCase(Locale.getDefault()).contains(filter))) {
                visible.add(r);
            }
        }
        if (visible.isEmpty()) return;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(CARD_BG, dp(22)));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(18);

        for (int i = 0; i < visible.size(); i++) {
            RowSpec r = visible.get(i);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(DIVIDER);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f)));
                dlp.leftMargin = dp(58);
                card.addView(div, dlp);
            }
            card.addView(buildRow(r));
        }
        listBody.addView(card, clp);
    }

    private View buildRow(RowSpec r) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setMinimumHeight(dp(50));

        // Colored squircle badge with crisp white vector glyph (matching screenshot 5).
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(roundedRect(r.badgeColor, dp(8)));
        ImageView icon = new ImageView(this);
        int ipx = dp(18);
        icon.setImageDrawable(GlassGlyphs.icon(r.glyph, 0xFFFFFFFF, ipx));
        badge.addView(icon, new FrameLayout.LayoutParams(ipx, ipx, Gravity.CENTER));
        row.addView(badge, new LinearLayout.LayoutParams(dp(30), dp(30)));

        TextView title = new TextView(this);
        title.setText(r.title);
        title.setTextSize(16.5f);
        title.setTextColor(TEXT_PRIMARY);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = dp(14);
        row.addView(title, tlp);

        if (r.isToggle) {
            Switch sw = new Switch(this);
            sw.setChecked(r.checked);
            sw.setTrackTintList(new ColorStateList(
                    new int[][] {{android.R.attr.state_checked}, {}},
                    new int[] {GREEN_ON, 0xFF39393D}));
            sw.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
            sw.setOnCheckedChangeListener((btn, isChecked) -> {
                btn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                r.onToggle.accept(isChecked);
            });
            row.addView(sw);
            row.setOnClickListener(v -> sw.toggle());
        } else {
            if (r.value != null && !r.value.isEmpty()) {
                TextView val = new TextView(this);
                val.setText(r.value);
                val.setTextSize(15.5f);
                val.setTextColor(TEXT_SECONDARY);
                val.setSingleLine(true);
                val.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                vlp.rightMargin = dp(8);
                row.addView(val, vlp);
            }
            ImageView chev = new ImageView(this);
            int cpx = dp(15);
            chev.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.CHEVRON, CHEVRON, cpx));
            row.addView(chev, new LinearLayout.LayoutParams(cpx, cpx));
            row.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                if (r.onClick != null) r.onClick.run();
            });
        }
        return row;
    }

    private String iconStyleLabel(int style) {
        switch (style) {
            case GlassIconPack.ICON_STYLE_DARK: return getString(R.string.settings_icon_dark);
            case GlassIconPack.ICON_STYLE_CLEAR_GLASS: return getString(R.string.settings_icon_clear);
            case GlassIconPack.ICON_STYLE_TINTED: return getString(R.string.settings_icon_tinted);
            case GlassIconPack.ICON_STYLE_DEFAULT:
            default: return getString(R.string.settings_icon_default);
        }
    }

    private void chooseIconStyle() {
        String[] choices = {
                getString(R.string.settings_icon_default),
                getString(R.string.settings_icon_dark),
                getString(R.string.settings_icon_clear),
                getString(R.string.settings_icon_tinted),
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_icon_style)
                .setSingleChoiceItems(choices, catalog.iconStyle(), (d, which) -> {
                    catalog.setIconStyle(which);
                    GlassTheme.clearIconCache();
                    d.dismiss();
                    render();
                })
                .show();
    }

    private void showWallpaperGallery() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(10));

        int current = catalog.wallpaperPreset();
        int[] presets = {
                LiquidWallpaper.WP_MIDNIGHT,
                LiquidWallpaper.WP_OCEAN,
                LiquidWallpaper.WP_AURORA,
                LiquidWallpaper.WP_OBSIDIAN,
                LiquidWallpaper.WP_SILVER,
                LiquidWallpaper.WP_SYSTEM,
        };
        final AlertDialog[] dlgRef = new AlertDialog[1];
        for (int preset : presets) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.rightMargin = dp(12);

            ImageView preview = new ImageView(this);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (preset == LiquidWallpaper.WP_SYSTEM) {
                GradientDrawable gd = roundedRect(0xFF2C2C2E, dp(16));
                if (preset == current) gd.setStroke(dp(3), 0xFF0A84FF);
                preview.setBackground(gd);
            } else {
                Bitmap bmp = LiquidWallpaper.renderPreview(preset, 180, 360);
                preview.setImageBitmap(bmp);
                preview.setClipToOutline(true);
                GradientDrawable outline = roundedRect(0xFF000000, dp(16));
                if (preset == current) outline.setStroke(dp(3), 0xFF0A84FF);
                preview.setBackground(outline);
            }
            item.addView(preview, new LinearLayout.LayoutParams(dp(92), dp(168)));

            TextView lbl = new TextView(this);
            lbl.setText(wallpaperLabel(preset));
            lbl.setTextSize(12);
            lbl.setGravity(Gravity.CENTER);
            lbl.setTextColor(preset == current ? 0xFF0A84FF : TEXT_PRIMARY);
            lbl.setTypeface(preset == current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(8);
            item.addView(lbl, llp);

            item.setOnClickListener(v -> {
                catalog.setWallpaperPreset(preset);
                LiquidWallpaper.clear();
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                render();
            });
            row.addView(item, ilp);
        }
        hsv.addView(row);
        dlgRef[0] = new AlertDialog.Builder(this)
                .setTitle(R.string.settings_wallpaper_theme)
                .setView(hsv)
                .setNegativeButton(R.string.done, null)
                .show();
    }

    private String wallpaperLabel(int preset) {
        switch (preset) {
            case LiquidWallpaper.WP_OCEAN: return getString(R.string.settings_wp_ocean);
            case LiquidWallpaper.WP_AURORA: return getString(R.string.settings_wp_aurora);
            case LiquidWallpaper.WP_OBSIDIAN: return getString(R.string.settings_wp_obsidian);
            case LiquidWallpaper.WP_SILVER: return getString(R.string.settings_wp_silver);
            case LiquidWallpaper.WP_SYSTEM: return getString(R.string.settings_wp_system);
            case LiquidWallpaper.WP_MIDNIGHT:
            default: return getString(R.string.settings_wp_midnight);
        }
    }

    private void chooseGlassStyle() {
        String[] choices = {
                getString(R.string.settings_style_auto),
                getString(R.string.settings_style_dark),
                getString(R.string.settings_style_light),
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_glass_style)
                .setSingleChoiceItems(choices, catalog.glassStyle(), (d, which) -> {
                    catalog.setGlassStyle(which);
                    d.dismiss();
                    render();
                })
                .show();
    }

    private void chooseHomeWidgets() {
        String[] choices = {
                getString(R.string.settings_home_widgets_on),
                getString(R.string.settings_home_widgets_clock),
                getString(R.string.settings_home_widgets_off),
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_home_widgets)
                .setSingleChoiceItems(choices, catalog.homeWidgetPreset(), (d, which) -> {
                    catalog.setHomeWidgetPreset(which);
                    d.dismiss();
                    render();
                })
                .show();
    }

    private void editWeatherCity() {
        EditText input = new EditText(this);
        input.setHint(R.string.widget_weather_city_hint);
        input.setText(catalog.weatherCity());
        input.setSingleLine(true);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(input, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle(R.string.widget_weather_city_prompt)
                .setView(wrap)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, which) -> {
                    String city = input.getText().toString().trim();
                    if (!city.isEmpty()) {
                        catalog.setWeatherCity(city);
                        render();
                    }
                })
                .show();
    }

    private boolean isDefaultHome() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo info = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return info != null && info.activityInfo != null
                && getPackageName().equals(info.activityInfo.packageName);
    }

    private void openHomeSettings() {
        Intent[] candidates = {
                new Intent(Settings.ACTION_HOME_SETTINGS),
                new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS),
        };
        for (Intent i : candidates) {
            try { startActivity(i); return; } catch (ActivityNotFoundException ignored) { }
        }
    }

    private void safeStart(Intent i) {
        try { startActivity(i); } catch (ActivityNotFoundException | SecurityException ignored) { }
    }

    private int highestRefreshHz() {
        Display d = Build.VERSION.SDK_INT >= 30 ? getDisplay() : getWindowManager().getDefaultDisplay();
        if (d == null) return 60;
        float best = d.getMode().getRefreshRate();
        for (Display.Mode m : d.getSupportedModes()) {
            if (m.getRefreshRate() > best) best = m.getRefreshRate();
        }
        return Math.round(best);
    }

    private GradientDrawable roundedRect(int color, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private int dp(float v) { return Math.round(v * density); }

    private static final class RowSpec {
        final int badgeColor;
        final GlassGlyphs.Glyph glyph;
        final String title;
        final String value;
        final boolean isToggle;
        final boolean checked;
        final Runnable onClick;
        final java.util.function.Consumer<Boolean> onToggle;

        private RowSpec(int badgeColor, GlassGlyphs.Glyph glyph, String title, String value, boolean isToggle,
                        boolean checked, Runnable onClick, java.util.function.Consumer<Boolean> onToggle) {
            this.badgeColor = badgeColor;
            this.glyph = glyph;
            this.title = title;
            this.value = value;
            this.isToggle = isToggle;
            this.checked = checked;
            this.onClick = onClick;
            this.onToggle = onToggle;
        }

        static RowSpec link(int color, GlassGlyphs.Glyph glyph, String title, String value, Runnable click) {
            return new RowSpec(color, glyph, title, value, false, false, click, null);
        }

        static RowSpec toggle(int color, GlassGlyphs.Glyph glyph, String title, boolean checked,
                              java.util.function.Consumer<Boolean> onToggle) {
            return new RowSpec(color, glyph, title, null, true, checked, null, onToggle);
        }
    }

    /** Clean geometric concentric dot-ring emblem drawn in Canvas for the device profile card. */
    private static final class DotRingEmblem extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;

        DotRingEmblem(Activity a, float density) {
            super(a);
            this.density = density;
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            int[] colors = {0xFF38BDF8, 0xFF0A84FF, 0xFF6366F1};
            float[] radii = {getWidth() * 0.42f, getWidth() * 0.30f, getWidth() * 0.18f};
            int[] counts = {18, 12, 6};
            float[] dotR = {2.1f * density, 1.8f * density, 1.5f * density};

            for (int ring = 0; ring < 3; ring++) {
                paint.setColor(colors[ring]);
                for (int i = 0; i < counts[ring]; i++) {
                    double ang = (2.0 * Math.PI * i) / counts[ring] + ring * 0.3;
                    float x = cx + (float) (Math.cos(ang) * radii[ring]);
                    float y = cy + (float) (Math.sin(ang) * radii[ring]);
                    c.drawCircle(x, y, dotR[ring], paint);
                }
            }
            paint.setColor(0xFF0A84FF);
            c.drawCircle(cx, cy, 4.2f * density, paint);
        }
    }
}
