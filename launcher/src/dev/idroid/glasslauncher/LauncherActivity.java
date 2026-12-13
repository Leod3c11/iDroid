// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * Native Android Home launcher ("Glass Home") crafted for high visual fidelity at 120 Hz:
 * - Procedural Liquid Waves wallpaper with real-time progressive blur on Today & App Library
 *   pages plus window-aligned frosted glass refraction inside every card, folder, pill & Dock.
 * - Page 0 (Today): dark Calendar + sky-blue Weather cards, editorial Today Overview card,
 *   and hosted native Android AppWidgets.
 * - Pages 1..N (Home): square 1:1 top widgets with captions below, 4-column squircle app grid,
 *   3×3 frosted Utilities folder, jiggle Edit mode, morphing Search pill ↔ page dots, and a
 *   luminous liquid-lens floating Dock.
 * - Last Page: categorized App Library with frosted square 2×2 cards and glass overlays.
 */
public final class LauncherActivity extends Activity {
    private static final int APPWIDGET_HOST_ID = 0x474C4153;
    private static final int REQ_PICK_WIDGET = 101;
    private static final int REQ_BIND_WIDGET = 102;
    private static final int REQ_CONFIG_WIDGET = 103;

    private AppCatalog catalog;
    private GlassTheme theme;
    private AppWidgetManager widgetManager;
    private AppWidgetHost widgetHost;

    private FrameLayout root;
    private ImageView sharpWallpaperView;
    private ImageView blurredWallpaperView;
    private FrameLayout workspaceLayer;
    private PagedWorkspace workspace;
    private LinearLayout bottomChrome;
    private FrameLayout centerPillHost;
    private LinearLayout searchPill;
    private LinearLayout dotsPill;
    private LinearLayout dockBar;
    private FrameLayout editBar;
    private View activeOverlay;
    private SpotlightOverlay spotlight;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<GlassWidgets.BatteryWidgetView> batteryViews = new ArrayList<>();
    private final List<GlassWidgets.TodayOverviewCardView> overviewViews = new ArrayList<>();
    private final List<GlassWidgets.CalendarDayWidgetView> calendarViews = new ArrayList<>();
    private final List<LiveIconRef> liveIcons = new ArrayList<>();
    private final List<View> jiggleTargets = new ArrayList<>();
    private final List<ObjectAnimator> jiggleAnims = new ArrayList<>();

    private int topInset;
    private int bottomInset;
    private int homeStartPage = 1;
    private int libraryPage = 2;
    private boolean editMode;
    private boolean receiversRegistered;
    private boolean paused;
    private int lastWallpaperPreset = -1;
    private int lastGlassStyle = -1;
    private boolean lastIconTheme = true;
    private int lastIconStyle = -1;
    private int lastCols = -1;
    private boolean lastLabels = true;
    private int lastWidgetPreset = -1;
    private String lastWeatherCity = "";

    private static final class LiveIconRef {
        final ImageView view;
        final AppCatalog.AppItem item;
        final int sizePx;
        LiveIconRef(ImageView view, AppCatalog.AppItem item, int sizePx) {
            this.view = view;
            this.item = item;
            this.sizePx = sizePx;
        }
    }

    private final Runnable revertToSearchPill = () -> setPillMode(false);
    private final Runnable liveIconTick = new Runnable() {
        @Override
        public void run() {
            if (!paused && theme != null && !liveIcons.isEmpty()) {
                PackageManager pm = getPackageManager();
                for (LiveIconRef ref : liveIcons) {
                    ref.view.setImageBitmap(theme.renderThemedIcon(
                            ref.item, ref.item.loadDrawable(pm), ref.sizePx));
                }
            }
            handler.postDelayed(this, 1000L);
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            GlassTheme.clearIconCache();
            reloadAndRebuild(workspace != null ? workspace.getCurrentPage() : homeStartPage);
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshLiveWidgets();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();

        catalog = new AppCatalog(this);
        catalog.reload();
        widgetManager = AppWidgetManager.getInstance(this);
        widgetHost = new AppWidgetHost(this, APPWIDGET_HOST_ID);

        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        sharpWallpaperView = new ImageView(this);
        sharpWallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(sharpWallpaperView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        blurredWallpaperView = new ImageView(this);
        blurredWallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        blurredWallpaperView.setAlpha(0f);
        root.addView(blurredWallpaperView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        workspaceLayer = new FrameLayout(this);
        root.addView(workspaceLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        topInset = GlassTheme.dp(this, 36);
        bottomInset = GlassTheme.dp(this, 24);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int t, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                t = sys.top;
                b = sys.bottom;
            } else {
                t = insets.getSystemWindowInsetTop();
                b = insets.getSystemWindowInsetBottom();
            }
            if (t != topInset || b != bottomInset) {
                topInset = t;
                bottomInset = b;
                rebuildUi(workspace != null ? workspace.getCurrentPage() : homeStartPage);
            }
            return insets;
        });

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        rebuildUi(homeStartPage);
    }

    @Override
    protected void onStart() {
        super.onStart();
        try { widgetHost.startListening(); } catch (RuntimeException ignored) { }
        registerReceivers();
        refreshLiveWidgets();
        handler.removeCallbacks(liveIconTick);
        handler.post(liveIconTick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (paused) {
            paused = false;
            if (settingsChanged()) {
                rebuildUi(workspace != null ? workspace.getCurrentPage() : homeStartPage);
            } else {
                refreshLiveWidgets();
            }
        }
    }

    @Override
    protected void onPause() {
        paused = true;
        super.onPause();
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(liveIconTick);
        unregisterReceivers();
        try { widgetHost.stopListening(); } catch (RuntimeException ignored) { }
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (editMode) setEditMode(false);
        if (activeOverlay != null) dismissOverlay();
        if (spotlight != null) dismissSpotlight();
        if (workspace != null) workspace.setPage(homeStartPage, true);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (activeOverlay != null) {
            dismissOverlay();
            return;
        }
        if (spotlight != null) {
            dismissSpotlight();
            return;
        }
        if (editMode) {
            setEditMode(false);
            return;
        }
        if (workspace != null && workspace.getCurrentPage() != homeStartPage) {
            workspace.setPage(homeStartPage, true);
        }
    }

    private boolean settingsChanged() {
        return catalog.wallpaperPreset() != lastWallpaperPreset
                || catalog.glassStyle() != lastGlassStyle
                || catalog.iconThemeEnabled() != lastIconTheme
                || catalog.iconStyle() != lastIconStyle
                || catalog.gridColumns() != lastCols
                || catalog.showLabels() != lastLabels
                || catalog.homeWidgetPreset() != lastWidgetPreset
                || !catalog.weatherCity().equals(lastWeatherCity);
    }

    private void snapshotSettings() {
        lastWallpaperPreset = catalog.wallpaperPreset();
        lastGlassStyle = catalog.glassStyle();
        lastIconTheme = catalog.iconThemeEnabled();
        lastIconStyle = catalog.iconStyle();
        lastCols = catalog.gridColumns();
        lastLabels = catalog.showLabels();
        lastWidgetPreset = catalog.homeWidgetPreset();
        lastWeatherCity = catalog.weatherCity();
    }

    private void refreshLiveWidgets() {
        for (GlassWidgets.BatteryWidgetView bv : batteryViews) bv.refresh();
        for (GlassWidgets.TodayOverviewCardView ov : overviewViews) ov.refresh();
        for (GlassWidgets.CalendarDayWidgetView cv : calendarViews) cv.refresh();
    }

    private void configureWindow() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            @SuppressWarnings("deprecation")
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        if (Build.VERSION.SDK_INT >= 30) {
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        Display display = Build.VERSION.SDK_INT >= 30
                ? getDisplay()
                : getWindowManager().getDefaultDisplay();
        if (display != null) {
            Display.Mode active = display.getMode();
            float bestHz = active.getRefreshRate();
            for (Display.Mode m : display.getSupportedModes()) {
                if (m.getPhysicalWidth() == active.getPhysicalWidth()
                        && m.getPhysicalHeight() == active.getPhysicalHeight()
                        && m.getRefreshRate() > bestHz) {
                    bestHz = m.getRefreshRate();
                }
            }
            attrs.preferredRefreshRate = bestHz;
        }
        getWindow().setAttributes(attrs);
    }

    private void registerReceivers() {
        if (receiversRegistered) return;
        receiversRegistered = true;
        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        IntentFilter batFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageReceiver, pkgFilter, RECEIVER_EXPORTED);
            registerReceiver(batteryReceiver, batFilter, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, pkgFilter);
            registerReceiver(batteryReceiver, batFilter);
        }
    }

    private void unregisterReceivers() {
        if (!receiversRegistered) return;
        receiversRegistered = false;
        try { unregisterReceiver(packageReceiver); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(batteryReceiver); } catch (IllegalArgumentException ignored) { }
    }

    private void reloadAndRebuild(int keepPage) {
        catalog.reload();
        rebuildUi(keepPage);
    }

    private void applyWallpaper() {
        int preset = catalog.wallpaperPreset();
        if (LiquidWallpaper.usesSystemWallpaper(preset)) {
            LiquidWallpaper.clear();
            sharpWallpaperView.setImageBitmap(null);
            blurredWallpaperView.setImageBitmap(null);
            sharpWallpaperView.setVisibility(View.GONE);
            blurredWallpaperView.setVisibility(View.GONE);
        } else {
            LiquidWallpaper.ensureRendered(preset, theme.screenW, theme.screenH);
            Bitmap sharp = LiquidWallpaper.sharp();
            Bitmap blur = LiquidWallpaper.heavyBlurred();
            sharpWallpaperView.setImageBitmap(sharp);
            blurredWallpaperView.setImageBitmap(blur);
            sharpWallpaperView.setVisibility(View.VISIBLE);
            blurredWallpaperView.setVisibility(View.VISIBLE);
        }
    }

    private void rebuildUi(int targetPage) {
        stopJiggle();
        editMode = false;
        snapshotSettings();
        theme = new GlassTheme(this, catalog.glassStyle(),
                catalog.iconThemeEnabled(), catalog.iconStyle(), catalog.iconTint());
        applyWallpaper();

        batteryViews.clear();
        overviewViews.clear();
        calendarViews.clear();
        liveIcons.clear();
        jiggleTargets.clear();
        workspaceLayer.removeAllViews();

        int dockReserve = theme.dp(140) + bottomInset;

        workspace = new PagedWorkspace(this);
        workspace.setListener(new PagedWorkspace.Listener() {
            @Override
            public void onPageChanged(int page) {
                updateBottomChrome(page);
                updateBackdropBlur(page);
                if (page >= homeStartPage && page < libraryPage) {
                    setPillMode(true);
                    handler.removeCallbacks(revertToSearchPill);
                    handler.postDelayed(revertToSearchPill, 1100);
                }
            }

            @Override
            public void onScrollFraction(float pagePosition) {
                updateBackdropBlur(pagePosition);
            }

            @Override
            public void onPullDownSearch() {
                if (!editMode) openSpotlight();
            }
        });

        // Page 0: Today / Widgets page (matching reference screenshot 4).
        workspace.addView(buildTodayPage(bottomInset + theme.dp(32)));

        // Pages 1..K: Home Screen pages (matching reference screenshots 1 & 2).
        homeStartPage = 1;
        List<AppCatalog.HomeEntry> entries = catalog.homeEntries();
        int cols = catalog.gridColumns();
        int preset = catalog.homeWidgetPreset();
        int page1Cap = preset == AppCatalog.WIDGET_PRESET_NONE ? cols * 6 : cols * 4;
        int otherCap = cols * 6;

        int cursor = 0;
        int firstEnd = Math.min(entries.size(), page1Cap);
        workspace.addView(buildHomePage(entries.subList(cursor, firstEnd), cols, preset, dockReserve));
        cursor = firstEnd;

        while (cursor < entries.size()) {
            int end = Math.min(entries.size(), cursor + otherCap);
            workspace.addView(buildHomePage(entries.subList(cursor, end), cols,
                    AppCatalog.WIDGET_PRESET_NONE, dockReserve));
            cursor = end;
        }

        // Last page: App Library (matching reference screenshot 3).
        libraryPage = workspace.getChildCount();
        workspace.addView(AppLibraryPage.build(this, theme, catalog, topInset, bottomInset + theme.dp(24),
                new AppLibraryPage.Callbacks() {
                    @Override public void onLaunchApp(AppCatalog.AppItem item) { launchApp(item); }
                    @Override public void onLongPressApp(AppCatalog.AppItem item, View anchor) { showAppContextMenu(item); }
                    @Override public void onOpenSearch() { openSpotlight(); }
                    @Override
                    public void onOpenCategory(AppCatalog.Category cat, List<AppCatalog.AppItem> items) {
                        openGlassFolder(getString(cat.labelRes), items, false);
                    }
                }));

        workspaceLayer.addView(workspace, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editBar = buildEditBar();
        editBar.setVisibility(View.GONE);
        workspaceLayer.addView(editBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        bottomChrome = new LinearLayout(this);
        bottomChrome.setOrientation(LinearLayout.VERTICAL);
        bottomChrome.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomChrome.setPadding(theme.dp(14), 0, theme.dp(14), bottomInset + theme.dp(10));

        centerPillHost = new FrameLayout(this);

        // Delicate frosted Search pill with crisp vector search glyph (matching screenshots 1 & 2).
        searchPill = new LinearLayout(this);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER);
        searchPill.setPadding(theme.dp(13), theme.dp(5), theme.dp(14), theme.dp(5));
        searchPill.setBackground(theme.pillDrawable(searchPill));
        ImageView mag = new ImageView(this);
        int magPx = theme.dp(13);
        mag.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.SEARCH, 0xCCFFFFFF, magPx));
        searchPill.addView(mag, new LinearLayout.LayoutParams(magPx, magPx));
        TextView searchLbl = new TextView(this);
        searchLbl.setText(R.string.search_pill);
        searchLbl.setTextSize(12);
        searchLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        searchLbl.setTextColor(0xD6FFFFFF);
        LinearLayout.LayoutParams sllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sllp.leftMargin = theme.dp(5);
        searchPill.addView(searchLbl, sllp);
        GlassTheme.attachSpringFeedback(searchPill);
        searchPill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openSpotlight();
        });
        centerPillHost.addView(searchPill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        dotsPill = new LinearLayout(this);
        dotsPill.setOrientation(LinearLayout.HORIZONTAL);
        dotsPill.setGravity(Gravity.CENTER);
        dotsPill.setPadding(theme.dp(14), theme.dp(8), theme.dp(14), theme.dp(8));
        dotsPill.setBackground(theme.pillDrawable(dotsPill));
        dotsPill.setVisibility(View.GONE);
        centerPillHost.addView(dotsPill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        bottomChrome.addView(centerPillHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dockBar = buildDock();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = theme.dp(14);
        bottomChrome.addView(dockBar, dlp);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        workspaceLayer.addView(bottomChrome, blp);

        int clamped = Math.max(0, Math.min(targetPage, workspace.getPageCount() - 1));
        workspace.setPage(clamped, false);
        updateBottomChrome(clamped);
        updateBackdropBlur(clamped);
    }

    private FrameLayout buildEditBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setPadding(theme.dp(18), topInset + theme.dp(8), theme.dp(18), theme.dp(8));

        TextView editBtn = new TextView(this);
        editBtn.setText(R.string.edit_button);
        editBtn.setTextSize(14);
        editBtn.setTypeface(Typeface.DEFAULT_BOLD);
        editBtn.setTextColor(0xF7FFFFFF);
        editBtn.setPadding(theme.dp(16), theme.dp(7), theme.dp(16), theme.dp(7));
        editBtn.setBackground(theme.pillDrawable(editBtn));
        GlassTheme.attachSpringFeedback(editBtn);
        editBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openEditMenu();
        });
        bar.addView(editBtn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL));

        TextView doneBtn = new TextView(this);
        doneBtn.setText(R.string.done);
        doneBtn.setTextSize(14);
        doneBtn.setTypeface(Typeface.DEFAULT_BOLD);
        doneBtn.setTextColor(0xF7FFFFFF);
        doneBtn.setPadding(theme.dp(18), theme.dp(7), theme.dp(18), theme.dp(7));
        doneBtn.setBackground(theme.pillDrawable(doneBtn));
        GlassTheme.attachSpringFeedback(doneBtn);
        doneBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            setEditMode(false);
        });
        bar.addView(doneBtn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL));
        return bar;
    }

    private void updateBackdropBlur(float pagePosition) {
        if (blurredWallpaperView.getVisibility() != View.VISIBLE) return;
        float blurAmount = 0f;
        if (pagePosition < homeStartPage) {
            blurAmount = Math.min(1f, homeStartPage - pagePosition);
        } else if (pagePosition > libraryPage - 1) {
            blurAmount = Math.min(1f, pagePosition - (libraryPage - 1));
        }
        blurredWallpaperView.setAlpha(blurAmount);
    }

    private void setPillMode(boolean showDots) {
        if (searchPill == null || dotsPill == null) return;
        searchPill.setVisibility(showDots ? View.GONE : View.VISIBLE);
        dotsPill.setVisibility(showDots ? View.VISIBLE : View.GONE);
    }

    private View buildTodayPage(int bottomPad) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(20);
        int gap = theme.dp(18);
        int cardSide = Math.max(theme.dp(146), (theme.screenW - side * 2 - gap) / 2);
        body.setPadding(side, topInset + theme.dp(14), side, bottomPad);

        LinearLayout topPair = new LinearLayout(this);
        topPair.setOrientation(LinearLayout.HORIZONTAL);

        GlassWidgets.CalendarDayWidgetView cal = new GlassWidgets.CalendarDayWidgetView(this, theme);
        calendarViews.add(cal);
        topPair.addView(cal, new LinearLayout.LayoutParams(0, cardSide, 1));

        GlassWidgets.WeatherWidgetView wx = new GlassWidgets.WeatherWidgetView(this, theme, catalog);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, cardSide, 1);
        wlp.leftMargin = gap;
        topPair.addView(wx, wlp);
        body.addView(topPair, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        GlassWidgets.TodayOverviewCardView overview = new GlassWidgets.TodayOverviewCardView(this, theme, catalog);
        overviewViews.add(overview);
        LinearLayout.LayoutParams ovlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ovlp.topMargin = theme.dp(18);
        body.addView(overview, ovlp);

        for (int widgetId : catalog.androidWidgetIds()) {
            AppWidgetProviderInfo info = widgetManager.getAppWidgetInfo(widgetId);
            if (info == null) {
                catalog.removeAndroidWidgetId(widgetId);
                continue;
            }
            View card = buildAndroidWidgetCard(widgetId, info);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = theme.dp(16);
            body.addView(card, alp);
        }

        LinearLayout actionsRow = new LinearLayout(this);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = theme.dp(20);

        actionsRow.addView(pillActionButton(GlassGlyphs.Glyph.PLUS, R.string.widget_add_android, this::launchWidgetPicker));
        View cfgBtn = pillActionButton(GlassGlyphs.Glyph.SETTINGS, R.string.settings_title, this::openSettings);
        LinearLayout.LayoutParams cfglp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cfglp.leftMargin = theme.dp(10);
        actionsRow.addView(cfgBtn, cfglp);

        body.addView(actionsRow, arlp);
        scroll.addView(body);
        return scroll;
    }

    private View pillActionButton(GlassGlyphs.Glyph glyph, int labelRes, Runnable onClick) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(theme.dp(16), theme.dp(10), theme.dp(18), theme.dp(10));
        pill.setBackground(theme.pillDrawable(pill));
        ImageView iv = new ImageView(this);
        int px = theme.dp(15);
        iv.setImageDrawable(GlassGlyphs.icon(glyph, 0xF0FFFFFF, px));
        pill.addView(iv, new LinearLayout.LayoutParams(px, px));
        TextView tv = new TextView(this);
        tv.setText(labelRes);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(0xF0FFFFFF);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = theme.dp(7);
        pill.addView(tv, tlp);
        GlassTheme.attachSpringFeedback(pill);
        pill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            onClick.run();
        });
        return pill;
    }

    private View buildAndroidWidgetCard(int widgetId, AppWidgetProviderInfo info) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.darkWidgetDrawable(card, 28));
        int pad = theme.dp(10);
        card.setPadding(pad, pad, pad, pad);

        AppWidgetHostView hostView = widgetHost.createView(this, widgetId, info);
        hostView.setAppWidget(widgetId, info);
        int minH = Math.max(theme.dp(116), Math.min(theme.dp(260), info.minHeight + theme.dp(16)));
        card.addView(hostView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, minH));

        card.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            new AlertDialog.Builder(this)
                    .setTitle(info.loadLabel(getPackageManager()))
                    .setItems(new String[] {getString(R.string.widget_remove_android)}, (d, w) -> {
                        widgetHost.deleteAppWidgetId(widgetId);
                        catalog.removeAndroidWidgetId(widgetId);
                        rebuildUi(0);
                    })
                    .show();
            return true;
        });
        return card;
    }

    private View buildHomePage(List<AppCatalog.HomeEntry> entries, int cols, int widgetPreset, int bottomPad) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(20);
        page.setPadding(side, topInset + theme.dp(14), side, bottomPad);
        page.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setEditMode(!editMode);
            return true;
        });
        page.setOnClickListener(v -> {
            if (editMode) setEditMode(false);
        });

        if (widgetPreset != AppCatalog.WIDGET_PRESET_NONE) {
            int gap = theme.dp(18);
            int cardSide = Math.max(theme.dp(144), (theme.screenW - side * 2 - gap) / 2);

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.bottomMargin = theme.dp(14);

            View leftWidget;
            int leftCaptionRes;
            View rightWidget;
            int rightCaptionRes;

            if (widgetPreset == AppCatalog.WIDGET_PRESET_CLOCK_BATTERY) {
                leftWidget = new GlassWidgets.ClockWidgetView(this, theme);
                leftCaptionRes = R.string.today_title;
                GlassWidgets.BatteryWidgetView bat = new GlassWidgets.BatteryWidgetView(this, theme);
                batteryViews.add(bat);
                rightWidget = bat;
                rightCaptionRes = R.string.widget_battery;
            } else {
                leftWidget = new GlassWidgets.WeatherWidgetView(this, theme, catalog);
                leftCaptionRes = R.string.widget_weather;
                GlassWidgets.CalendarDayWidgetView cal = new GlassWidgets.CalendarDayWidgetView(this, theme);
                calendarViews.add(cal);
                rightWidget = cal;
                rightCaptionRes = R.string.widget_calendar;
            }

            topRow.addView(wrapWidgetWithCaption(leftWidget, cardSide, leftCaptionRes),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            LinearLayout.LayoutParams rcol = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            rcol.leftMargin = gap;
            topRow.addView(wrapWidgetWithCaption(rightWidget, cardSide, rightCaptionRes), rcol);

            page.addView(topRow, trlp);
        }

        PackageManager pm = getPackageManager();
        boolean showLabels = catalog.showLabels();
        int iconSize = theme.dp(cols == 5 ? 54 : 62);
        int totalRows = widgetPreset == AppCatalog.WIDGET_PRESET_NONE ? 6 : 4;

        for (int r = 0; r < totalRows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx < entries.size()) {
                    AppCatalog.HomeEntry entry = entries.get(idx);
                    View cell = entry.isFolder()
                            ? buildFolderCell(pm, entry.folderName, entry.folderItems, iconSize, showLabels)
                            : buildIconCell(pm, entry.app, iconSize, showLabels);
                    jiggleTargets.add(cell);
                    row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                } else {
                    row.addView(new View(this),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
            }
            page.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }

        return page;
    }

    private View wrapWidgetWithCaption(View widget, int sidePx, int captionRes) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.addView(widget, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sidePx));
        if (catalog.showLabels()) {
            TextView cap = new TextView(this);
            cap.setText(captionRes);
            cap.setTextSize(12);
            cap.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            cap.setTextColor(0xF0FFFFFF);
            cap.setShadowLayer(4f, 0f, 1.5f, 0x80000000);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = theme.dp(6);
            wrap.addView(cap, clp);
        }
        jiggleTargets.add(wrap);
        return wrap;
    }

    private View buildFolderCell(PackageManager pm, String name, List<AppCatalog.AppItem> items,
                                 int iconSize, boolean showLabel) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(theme.dp(2), theme.dp(2), theme.dp(2), theme.dp(2));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(theme.cardDrawable(box, 16));
        int pad = Math.max(4, iconSize / 10);
        box.setPadding(pad, pad, pad, pad);

        int gap = Math.max(2, iconSize / 24);
        int mini = (iconSize - pad * 2 - gap * 2) / 3;
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (r > 0) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = gap;
                row.setLayoutParams(lp);
            }
            for (int col = 0; col < 3; col++) {
                int idx = r * 3 + col;
                ImageView iv = new ImageView(this);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(mini, mini);
                if (col > 0) ilp.leftMargin = gap;
                if (idx < items.size()) {
                    AppCatalog.AppItem item = items.get(idx);
                    iv.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), mini));
                }
                row.addView(iv, ilp);
            }
            box.addView(row);
        }
        cell.addView(box, new LinearLayout.LayoutParams(iconSize, iconSize));

        if (showLabel) {
            TextView lbl = new TextView(this);
            lbl.setText(name);
            lbl.setTextSize(11.8f);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            lbl.setTextColor(0xF5FFFFFF);
            lbl.setShadowLayer(4f, 0f, 1.5f, 0x99000000);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = theme.dp(5);
            cell.addView(lbl, llp);
        }

        GlassTheme.attachSpringFeedback(cell);
        cell.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openGlassFolder(name, items, true);
        });
        return cell;
    }

    private LinearLayout buildDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER);
        dock.setBackground(theme.dockDrawable(dock, 34));
        int hPad = theme.dp(14);
        int vPad = theme.dp(14);
        dock.setPadding(hPad, vPad, hPad, vPad);

        PackageManager pm = getPackageManager();
        int iconSize = theme.dp(61);
        for (AppCatalog.AppItem item : catalog.dockItems()) {
            View cell = buildIconCell(pm, item, iconSize, false);
            jiggleTargets.add(cell);
            dock.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return dock;
    }

    private View buildIconCell(PackageManager pm, AppCatalog.AppItem item, int iconSize, boolean showLabel) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(theme.dp(2), theme.dp(2), theme.dp(2), theme.dp(2));

        ImageView icon = new ImageView(this);
        icon.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), iconSize));
        if (theme.iconThemeEnabled
                && GlassIconPack.detectRole(item.pkg, item.labelLower) == GlassIconPack.Role.CLOCK) {
            liveIcons.add(new LiveIconRef(icon, item, iconSize));
        }
        cell.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

        if (showLabel) {
            TextView lbl = new TextView(this);
            lbl.setText(item.label);
            lbl.setTextSize(11.8f);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            lbl.setTextColor(0xF5FFFFFF);
            lbl.setShadowLayer(4f, 0f, 1.5f, 0x99000000);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = theme.dp(5);
            cell.addView(lbl, llp);
        }

        GlassTheme.attachSpringFeedback(cell);
        cell.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (editMode && !GlassIconPack.VIRTUAL_SETTINGS_PKG.equals(item.pkg)) showAppContextMenu(item);
            else launchApp(item);
        });
        if (!GlassIconPack.VIRTUAL_SETTINGS_PKG.equals(item.pkg)) {
            cell.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showAppContextMenu(item);
                return true;
            });
        }
        return cell;
    }

    private void updateBottomChrome(int page) {
        if (bottomChrome == null || dotsPill == null) return;
        boolean onHome = page >= homeStartPage && page < libraryPage;
        bottomChrome.animate()
                .alpha(onHome ? 1f : 0f)
                .translationY(onHome ? 0f : theme.dp(44))
                .setDuration(190)
                .withEndAction(() -> bottomChrome.setVisibility(onHome ? View.VISIBLE : View.INVISIBLE))
                .start();
        if (onHome) bottomChrome.setVisibility(View.VISIBLE);

        dotsPill.removeAllViews();
        int homePages = Math.max(1, libraryPage - homeStartPage);
        int dotSize = theme.dp(6.5f);
        int dotGap = theme.dp(6);
        for (int i = 0; i < homePages; i++) {
            final int target = homeStartPage + i;
            View dot = new View(this);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(target == page ? 0xFFFFFFFF : 0x55FFFFFF);
            dot.setBackground(gd);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dotSize, dotSize);
            if (i > 0) lp.leftMargin = dotGap;
            dot.setOnClickListener(v -> workspace.setPage(target, true));
            dotsPill.addView(dot, lp);
        }
    }

    private void setEditMode(boolean enabled) {
        editMode = enabled;
        if (editBar != null) editBar.setVisibility(enabled ? View.VISIBLE : View.GONE);
        if (enabled) startJiggle();
        else stopJiggle();
    }

    private void startJiggle() {
        stopJiggle();
        for (int i = 0; i < jiggleTargets.size(); i++) {
            View v = jiggleTargets.get(i);
            float deg = (i % 2 == 0) ? 1.7f : -1.7f;
            ObjectAnimator anim = ObjectAnimator.ofFloat(v, View.ROTATION, -deg, deg);
            anim.setDuration(140 + (i % 3) * 18L);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setRepeatMode(ValueAnimator.REVERSE);
            anim.start();
            jiggleAnims.add(anim);
        }
    }

    private void stopJiggle() {
        for (ObjectAnimator a : jiggleAnims) a.cancel();
        jiggleAnims.clear();
        for (View v : jiggleTargets) v.setRotation(0f);
    }

    private void launchApp(AppCatalog.AppItem item) {
        if (GlassIconPack.VIRTUAL_SETTINGS_PKG.equals(item.pkg)) {
            openSettings();
            return;
        }
        catalog.recordLaunch(item.pkg);
        try {
            startActivity(item.launchIntent());
        } catch (ActivityNotFoundException | SecurityException ignored) { }
    }

    private void showGlassOverlay(View overlay, boolean blurBehind) {
        dismissOverlay();
        activeOverlay = overlay;
        if (blurBehind) GlassTheme.applyBackdropBlur(workspaceLayer, theme.dpf(18));
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void dismissOverlay() {
        if (activeOverlay == null) return;
        View closing = activeOverlay;
        activeOverlay = null;
        if (spotlight == null) GlassTheme.applyBackdropBlur(workspaceLayer, 0f);
        closing.animate().alpha(0f).setDuration(130).withEndAction(() -> root.removeView(closing)).start();
    }

    private void showAppContextMenu(AppCatalog.AppItem item) {
        boolean inDock = catalog.isInDock(item.pkg);
        boolean hidden = catalog.isHidden(item.pkg);
        boolean inFolder = catalog.isInFolder(item.pkg);

        List<GlassOverlays.Action> actions = new ArrayList<>();
        actions.add(new GlassOverlays.Action(
                getString(inDock ? R.string.menu_unpin_dock : R.string.menu_pin_dock),
                inDock ? GlassGlyphs.Glyph.UNPIN : GlassGlyphs.Glyph.PIN, false, () -> {
            catalog.toggleDock(item.pkg);
            rebuildUi(workspace.getCurrentPage());
        }));
        if (!inDock) {
            actions.add(new GlassOverlays.Action(
                    getString(inFolder ? R.string.menu_remove_folder : R.string.menu_add_folder),
                    GlassGlyphs.Glyph.FOLDER, false, () -> {
                catalog.setInFolder(item.pkg, !inFolder);
                rebuildUi(workspace.getCurrentPage());
            }));
            actions.add(new GlassOverlays.Action(
                    getString(hidden ? R.string.menu_show_home : R.string.menu_hide_home),
                    hidden ? GlassGlyphs.Glyph.PLUS : GlassGlyphs.Glyph.HIDE, false, () -> {
                catalog.setHidden(item.pkg, !hidden);
                rebuildUi(workspace.getCurrentPage());
            }));
        }
        actions.add(new GlassOverlays.Action(getString(R.string.menu_app_info), GlassGlyphs.Glyph.INFO, false, () -> {
            Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", item.pkg, null));
            info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(info); } catch (ActivityNotFoundException ignored) { }
        }));
        actions.add(new GlassOverlays.Action(getString(R.string.menu_uninstall), GlassGlyphs.Glyph.TRASH, true, () -> {
            Intent del = new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", item.pkg, null));
            try { startActivity(del); } catch (ActivityNotFoundException ignored) { }
        }));

        showGlassOverlay(GlassOverlays.buildContextMenu(this, theme, item, actions, this::dismissOverlay), true);
    }

    private void openGlassFolder(String title, List<AppCatalog.AppItem> items, boolean editableTitle) {
        View overlay = GlassOverlays.buildFolderOverlay(this, theme, title, items, editableTitle,
                new AppLibraryPage.Callbacks() {
                    @Override public void onLaunchApp(AppCatalog.AppItem item) { launchApp(item); }
                    @Override public void onLongPressApp(AppCatalog.AppItem item, View anchor) { showAppContextMenu(item); }
                    @Override public void onOpenSearch() { openSpotlight(); }
                    @Override public void onOpenCategory(AppCatalog.Category cat, List<AppCatalog.AppItem> list) { }
                },
                newName -> {
                    catalog.setFolderName(newName);
                    rebuildUi(workspace.getCurrentPage());
                },
                this::dismissOverlay);
        showGlassOverlay(overlay, true);
    }

    private void openEditMenu() {
        List<GlassOverlays.Action> actions = new ArrayList<>();
        actions.add(new GlassOverlays.Action(getString(R.string.edit_add_widget), GlassGlyphs.Glyph.PLUS, false, () -> {
            setEditMode(false);
            launchWidgetPicker();
        }));
        actions.add(new GlassOverlays.Action(getString(R.string.edit_customize), GlassGlyphs.Glyph.CUSTOMIZE, false, () -> {
            setEditMode(false);
            openSettings();
        }));
        actions.add(new GlassOverlays.Action(getString(R.string.edit_settings), GlassGlyphs.Glyph.SETTINGS, false, () -> {
            setEditMode(false);
            openSettings();
        }));
        showGlassOverlay(GlassOverlays.buildEditDropdown(this, theme, topInset, actions, this::dismissOverlay), false);
    }

    private void openSpotlight() {
        if (spotlight != null) return;
        dismissOverlay();
        GlassTheme.applyBackdropBlur(workspaceLayer, theme.dpf(20));
        spotlight = new SpotlightOverlay(this, theme, catalog, topInset, bottomInset,
                new SpotlightOverlay.Callbacks() {
                    @Override public void onLaunch(AppCatalog.AppItem item) { launchApp(item); }
                    @Override public void onDismiss() { dismissSpotlight(); }
                });
        spotlight.setAlpha(0f);
        root.addView(spotlight, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        spotlight.animate().alpha(1f).setDuration(160).start();
        spotlight.focusKeyboard();
    }

    private void dismissSpotlight() {
        if (spotlight == null) return;
        SpotlightOverlay closing = spotlight;
        spotlight = null;
        if (activeOverlay == null) GlassTheme.applyBackdropBlur(workspaceLayer, 0f);
        closing.animate().alpha(0f).setDuration(140).withEndAction(() -> root.removeView(closing)).start();
    }

    private void openSettings() {
        startActivity(new Intent(this, GlassSettingsActivity.class));
    }

    private void launchWidgetPicker() {
        int id = widgetHost.allocateAppWidgetId();
        Intent pick = new Intent(AppWidgetManager.ACTION_APPWIDGET_PICK);
        pick.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        try {
            startActivityForResult(pick, REQ_PICK_WIDGET);
        } catch (ActivityNotFoundException e) {
            widgetHost.deleteAppWidgetId(id);
        }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (data == null) return;
        int id = data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1);
        if (id < 0) return;

        if (result != RESULT_OK) {
            widgetHost.deleteAppWidgetId(id);
            return;
        }
        if (req == REQ_PICK_WIDGET) {
            AppWidgetProviderInfo info = widgetManager.getAppWidgetInfo(id);
            if (info == null) {
                widgetHost.deleteAppWidgetId(id);
                return;
            }
            if (!widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)) {
                Intent bind = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND);
                bind.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
                bind.putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider);
                startActivityForResult(bind, REQ_BIND_WIDGET);
                return;
            }
            finishWidgetSetup(id, info);
        } else if (req == REQ_BIND_WIDGET) {
            AppWidgetProviderInfo info = widgetManager.getAppWidgetInfo(id);
            if (info != null) finishWidgetSetup(id, info);
            else widgetHost.deleteAppWidgetId(id);
        } else if (req == REQ_CONFIG_WIDGET) {
            catalog.addAndroidWidgetId(id);
            rebuildUi(0);
        }
    }

    private void finishWidgetSetup(int id, AppWidgetProviderInfo info) {
        if (info.configure != null) {
            Intent cfg = new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE);
            cfg.setComponent(info.configure);
            cfg.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
            try {
                startActivityForResult(cfg, REQ_CONFIG_WIDGET);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
        catalog.addAndroidWidgetId(id);
        rebuildUi(0);
    }
}
