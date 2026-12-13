// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
import android.view.WindowInsetsController;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen OLED dark Settings screen modeled after the reference grouped-card aesthetic:
 * pure black backdrop, device header card with geometric ring emblem, rounded charcoal groups
 * with colored squircle icon badges, pill switches, floating bottom glass search bar, and
 * 100% custom OLED dark bottom sheets (zero stock Android AlertDialogs).
 */
public final class GlassSettingsActivity extends Activity {
    private static final int BG_BLACK = 0xFF000000;
    private static final int CARD_BG = 0xFF1C1C1E;
    private static final int SHEET_BG = 0xFA1C1C1E;
    private static final int FIELD_BG = 0xFF2C2C2E;
    private static final int DIVIDER = 0xFF2C2C2E;
    private static final int TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int TEXT_SECONDARY = 0xFF8E8E93;
    private static final int CHEVRON = 0xFF5A5A60;
    private static final int ACCENT_BLUE = 0xFF0A84FF;
    private static final int GREEN_ON = 0xFF30D158;

    private static final int[] TINT_SWATCHES = {
            0xFF60A5FA, // Sky Blue
            0xFF818CF8, // Indigo
            0xFFC084FC, // Violet
            0xFFF472B6, // Rose
            0xFF34D399, // Emerald
            0xFFFBBF24, // Amber Gold
    };

    private AppCatalog catalog;
    private FrameLayout root;
    private LinearLayout listBody;
    private EditText searchBox;
    private View activeSheet;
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
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                ctrl.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(BG_BLACK);
        root.setFitsSystemWindows(true);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(92));

        // Top bar: Back chevron + large bold "Settings" title.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(4), 0, dp(12));

        TextView back = new TextView(this);
        back.setText("\u2039");
        back.setTextSize(34);
        back.setTextColor(ACCENT_BLUE);
        back.setPadding(dp(2), 0, dp(14), dp(3));
        back.setOnClickListener(v -> finishWithTransition());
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
        searchBg.setStroke(Math.max(1, dp(0.9f)), 0x48FFFFFF);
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

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        setContentView(root);
        render();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (activeSheet != null) {
            dismissSheet();
            return;
        }
        finishWithTransition();
    }

    private void finishWithTransition() {
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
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
        g1.add(RowSpec.link(ACCENT_BLUE, GlassGlyphs.Glyph.WIFI, getString(R.string.settings_wifi), null,
                () -> safeStart(new Intent(Settings.ACTION_WIFI_SETTINGS))));
        g1.add(RowSpec.link(ACCENT_BLUE, GlassGlyphs.Glyph.BLUETOOTH, getString(R.string.settings_bluetooth), null,
                () -> safeStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))));
        g1.add(RowSpec.link(GREEN_ON, GlassGlyphs.Glyph.BATTERY, getString(R.string.settings_battery), null,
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

        if (catalog.iconStyle() == GlassIconPack.ICON_STYLE_TINTED) {
            g2.add(RowSpec.link(catalog.iconTint(), GlassGlyphs.Glyph.CUSTOMIZE,
                    getString(R.string.settings_icon_tint), null, this::chooseIconTint));
        }

        String styleVal = catalog.glassStyle() == GlassTheme.STYLE_LIGHT
                ? getString(R.string.settings_style_light)
                : catalog.glassStyle() == GlassTheme.STYLE_AUTO
                ? getString(R.string.settings_style_auto)
                : getString(R.string.settings_style_dark);
        g2.add(RowSpec.link(0xFF3A3A3C, GlassGlyphs.Glyph.APPEARANCE, getString(R.string.settings_glass_style),
                styleVal, this::chooseGlassStyle));

        g2.add(RowSpec.link(0xFF32ADE6, GlassGlyphs.Glyph.WALLPAPER, getString(R.string.settings_wallpaper_theme),
                wallpaperLabel(catalog.wallpaperPreset()), this::showWallpaperGallery));

        String gridVal = catalog.gridColumns() == 5
                ? getString(R.string.settings_grid_5)
                : getString(R.string.settings_grid_4);
        g2.add(RowSpec.link(ACCENT_BLUE, GlassGlyphs.Glyph.GRID, getString(R.string.settings_grid), gridVal, () -> {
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
        g3.add(RowSpec.link(ACCENT_BLUE, GlassGlyphs.Glyph.DISPLAY, getString(R.string.settings_display), null,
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

    // ---- Custom OLED Dark Bottom Sheets (replaces all stock AlertDialogs) ----

    private void presentSheet(int titleRes, View body) {
        dismissSheetImmediate();

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x9E000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> dismissSheet());

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(SHEET_BG);
        sheetBg.setCornerRadius(dp(28));
        sheetBg.setStroke(Math.max(1, dp(0.9f)), 0x36FFFFFF);
        sheet.setBackground(sheetBg);
        sheet.setPadding(dp(18), dp(10), dp(18), dp(18));
        sheet.setClickable(true);

        // Subtle drag handle pill.
        View handle = new View(this);
        handle.setBackground(roundedRect(0x48FFFFFF, dp(999)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(40), dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(14);
        sheet.addView(handle, hlp);

        // Header row: bold title + pill Done button.
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(4), 0, dp(2), dp(14));

        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_PRIMARY);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView close = new TextView(this);
        close.setText(R.string.done);
        close.setTextSize(14);
        close.setTypeface(Typeface.DEFAULT_BOLD);
        close.setTextColor(ACCENT_BLUE);
        close.setBackground(roundedRect(0x280A84FF, dp(999)));
        close.setPadding(dp(14), dp(6), dp(14), dp(6));
        close.setOnClickListener(v -> dismissSheet());
        hdr.addView(close);
        sheet.addView(hdr);

        sheet.addView(body);

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.leftMargin = dp(12);
        slp.rightMargin = dp(12);
        slp.bottomMargin = dp(14);
        scrim.addView(sheet, slp);

        activeSheet = scrim;
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scrim.setAlpha(0f);
        sheet.setTranslationY(dp(90));
        scrim.animate().alpha(1f).setDuration(180).start();
        sheet.animate().translationY(0f).setDuration(260)
                .setInterpolator(new DecelerateInterpolator(2.2f)).start();
    }

    private void dismissSheet() {
        if (activeSheet == null) return;
        View target = activeSheet;
        activeSheet = null;
        hideKeyboard(target);
        target.animate().alpha(0f).setDuration(150).withEndAction(() -> root.removeView(target)).start();
    }

    private void dismissSheetImmediate() {
        if (activeSheet != null) {
            hideKeyboard(activeSheet);
            root.removeView(activeSheet);
            activeSheet = null;
        }
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && v.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private void showChoiceSheet(int titleRes, String[] options, int selectedIdx,
                                 java.util.function.IntConsumer onSelect) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(0xFF242428, dp(20)));

        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(0xFF36363A);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f)));
                dlp.leftMargin = dp(16);
                card.addView(div, dlp);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(14), dp(16), dp(14));

            TextView label = new TextView(this);
            label.setText(options[i]);
            label.setTextSize(16);
            label.setTextColor(idx == selectedIdx ? ACCENT_BLUE : TEXT_PRIMARY);
            label.setTypeface(idx == selectedIdx ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            if (idx == selectedIdx) {
                ImageView check = new ImageView(this);
                int cpx = dp(18);
                check.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.CHECK, ACCENT_BLUE, cpx));
                row.addView(check, new LinearLayout.LayoutParams(cpx, cpx));
            }
            row.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                onSelect.accept(idx);
                dismissSheet();
                render();
            });
            card.addView(row);
        }
        presentSheet(titleRes, card);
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
        showChoiceSheet(R.string.settings_icon_style, choices, catalog.iconStyle(), which -> {
            catalog.setIconStyle(which);
            GlassTheme.clearIconCache();
        });
    }

    private void chooseIconTint() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(4), dp(8), dp(4), dp(10));

        int current = catalog.iconTint();
        for (int swatchColor : TINT_SWATCHES) {
            FrameLayout dot = new FrameLayout(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(swatchColor);
            if (swatchColor == current) {
                bg.setStroke(dp(3), 0xFFFFFFFF);
            }
            dot.setBackground(bg);

            if (swatchColor == current) {
                ImageView ck = new ImageView(this);
                int cpx = dp(18);
                ck.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.CHECK, 0xFFFFFFFF, cpx));
                dot.addView(ck, new FrameLayout.LayoutParams(cpx, cpx, Gravity.CENTER));
            }
            dot.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                catalog.setIconTint(swatchColor);
                GlassTheme.clearIconCache();
                dismissSheet();
                render();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(42));
            lp.leftMargin = dp(6);
            lp.rightMargin = dp(6);
            row.addView(dot, lp);
        }
        presentSheet(R.string.settings_icon_tint, row);
    }

    private void showWallpaperGallery() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(2), dp(4), dp(2), dp(8));

        int current = catalog.wallpaperPreset();
        int[] presets = {
                LiquidWallpaper.WP_MIDNIGHT,
                LiquidWallpaper.WP_OCEAN,
                LiquidWallpaper.WP_AURORA,
                LiquidWallpaper.WP_OBSIDIAN,
                LiquidWallpaper.WP_SILVER,
                LiquidWallpaper.WP_SYSTEM,
        };
        for (int preset : presets) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.rightMargin = dp(12);

            FrameLayout thumbFrame = new FrameLayout(this);
            GradientDrawable border = roundedRect(0xFF2C2C2E, dp(18));
            if (preset == current) border.setStroke(dp(3), ACCENT_BLUE);
            thumbFrame.setBackground(border);
            int pad = preset == current ? dp(3) : 0;
            thumbFrame.setPadding(pad, pad, pad, pad);

            ImageView preview = new ImageView(this);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (preset == LiquidWallpaper.WP_SYSTEM) {
                preview.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.WALLPAPER, 0xAAFFFFFF, dp(28)));
                preview.setScaleType(ImageView.ScaleType.CENTER);
            } else {
                Bitmap bmp = LiquidWallpaper.renderPreview(preset, 180, 360);
                preview.setImageBitmap(bmp);
                preview.setClipToOutline(true);
                preview.setBackground(roundedRect(0xFF000000, dp(15)));
            }
            thumbFrame.addView(preview, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (preset == current) {
                FrameLayout checkPill = new FrameLayout(this);
                GradientDrawable cbg = new GradientDrawable();
                cbg.setShape(GradientDrawable.OVAL);
                cbg.setColor(ACCENT_BLUE);
                checkPill.setBackground(cbg);
                ImageView ck = new ImageView(this);
                int cpx = dp(13);
                ck.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.CHECK, 0xFFFFFFFF, cpx));
                checkPill.addView(ck, new FrameLayout.LayoutParams(cpx, cpx, Gravity.CENTER));
                FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(22), dp(22),
                        Gravity.BOTTOM | Gravity.END);
                clp.rightMargin = dp(6);
                clp.bottomMargin = dp(6);
                thumbFrame.addView(checkPill, clp);
            }
            item.addView(thumbFrame, new LinearLayout.LayoutParams(dp(92), dp(164)));

            TextView lbl = new TextView(this);
            lbl.setText(wallpaperLabel(preset));
            lbl.setTextSize(12);
            lbl.setGravity(Gravity.CENTER);
            lbl.setTextColor(preset == current ? ACCENT_BLUE : TEXT_PRIMARY);
            lbl.setTypeface(preset == current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(8);
            item.addView(lbl, llp);

            item.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                catalog.setWallpaperPreset(preset);
                LiquidWallpaper.clear();
                dismissSheet();
                render();
            });
            row.addView(item, ilp);
        }
        hsv.addView(row);
        presentSheet(R.string.settings_wallpaper_theme, hsv);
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
        showChoiceSheet(R.string.settings_glass_style, choices, catalog.glassStyle(),
                which -> catalog.setGlassStyle(which));
    }

    private void chooseHomeWidgets() {
        String[] choices = {
                getString(R.string.settings_home_widgets_on),
                getString(R.string.settings_home_widgets_clock),
                getString(R.string.settings_home_widgets_off),
        };
        showChoiceSheet(R.string.settings_home_widgets, choices, catalog.homeWidgetPreset(),
                which -> catalog.setHomeWidgetPreset(which));
    }

    private void editWeatherCity() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        EditText input = new EditText(this);
        input.setHint(R.string.widget_weather_city_hint);
        input.setHintTextColor(TEXT_SECONDARY);
        input.setTextColor(TEXT_PRIMARY);
        input.setText(catalog.weatherCity());
        input.setTextSize(16);
        input.setSingleLine(true);
        input.setBackground(roundedRect(FIELD_BG, dp(16)));
        input.setPadding(dp(16), dp(13), dp(16), dp(13));
        input.setSelection(input.getText().length());
        body.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(16);

        TextView cancel = new TextView(this);
        cancel.setText(R.string.cancel);
        cancel.setTextSize(15);
        cancel.setTextColor(TEXT_SECONDARY);
        cancel.setBackground(roundedRect(FIELD_BG, dp(999)));
        cancel.setPadding(dp(18), dp(10), dp(18), dp(10));
        cancel.setOnClickListener(v -> dismissSheet());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(10);
        actions.addView(cancel, clp);

        TextView save = new TextView(this);
        save.setText(R.string.save);
        save.setTextSize(15);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setTextColor(0xFFFFFFFF);
        save.setBackground(roundedRect(ACCENT_BLUE, dp(999)));
        save.setPadding(dp(22), dp(10), dp(22), dp(10));
        save.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            String city = input.getText().toString().trim();
            if (!city.isEmpty()) {
                catalog.setWeatherCity(city);
                render();
            }
            dismissSheet();
        });
        actions.addView(save);
        body.addView(actions, alp);

        presentSheet(R.string.widget_weather_city_prompt, body);
        input.post(() -> {
            input.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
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
            int[] colors = {0xFF38BDF8, ACCENT_BLUE, 0xFF6366F1};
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
            paint.setColor(ACCENT_BLUE);
            c.drawCircle(cx, cy, 4.2f * density, paint);
        }
    }
}
