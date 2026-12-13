// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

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
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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
 * Native Android Home launcher ("Glass Home") built clean-room for high-refresh displays:
 * renders a translucent Liquid Glass aesthetic over the device's live wallpaper with a Today
 * widgets page (plus native Android AppWidget hosting), multi-page squircle Home grid,
 * floating Glass Dock, Spotlight quick search, and categorized App Library.
 */
public final class LauncherActivity extends Activity {
    private static final int APPWIDGET_HOST_ID = 0x474C4153; // "GLAS"
    private static final int REQ_PICK_WIDGET = 101;
    private static final int REQ_BIND_WIDGET = 102;
    private static final int REQ_CONFIG_WIDGET = 103;

    private AppCatalog catalog;
    private GlassTheme theme;
    private AppWidgetManager widgetManager;
    private AppWidgetHost widgetHost;

    private FrameLayout root;
    private FrameLayout workspaceLayer;
    private PagedWorkspace workspace;
    private LinearLayout bottomChrome;
    private LinearLayout dotsRow;
    private TextView searchPill;
    private LinearLayout dockBar;
    private SpotlightOverlay spotlight;

    private final List<GlassWidgets.BatteryWidgetView> batteryViews = new ArrayList<>();
    private int topInset;
    private int bottomInset;
    private int homeStartPage = 1;
    private int libraryPage = 2;
    private boolean receiversRegistered;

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
            for (GlassWidgets.BatteryWidgetView bv : batteryViews) bv.refresh();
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
        for (GlassWidgets.BatteryWidgetView bv : batteryViews) bv.refresh();
    }

    @Override
    protected void onStop() {
        unregisterReceivers();
        try { widgetHost.stopListening(); } catch (RuntimeException ignored) { }
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (spotlight != null) dismissSpotlight();
        if (workspace != null) workspace.setPage(homeStartPage, true);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (spotlight != null) {
            dismissSpotlight();
            return;
        }
        if (workspace != null && workspace.getCurrentPage() != homeStartPage) {
            workspace.setPage(homeStartPage, true);
        }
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
        // Request the panel's highest native refresh rate (e.g. 120 Hz on POCO X8 Pro).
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

    private void rebuildUi(int targetPage) {
        theme = new GlassTheme(this, catalog.glassStyle());
        batteryViews.clear();
        workspaceLayer.removeAllViews();

        int dockReserve = theme.dp(132) + bottomInset;

        workspace = new PagedWorkspace(this);
        workspace.setListener(new PagedWorkspace.Listener() {
            @Override
            public void onPageChanged(int page) {
                updateBottomChrome(page);
            }

            @Override
            public void onPullDownSearch() {
                openSpotlight();
            }
        });

        // Page 0: Today / Widgets page.
        workspace.addView(buildTodayPage(bottomInset + theme.dp(28)));

        // Pages 1..K: Home Screen app pages (Page 1 optionally includes top widgets).
        homeStartPage = 1;
        List<AppCatalog.AppItem> gridApps = catalog.homeGridItems();
        int cols = catalog.gridColumns();
        int preset = catalog.homeWidgetPreset();
        int page1Cap = preset == AppCatalog.WIDGET_PRESET_NONE ? cols * 6 : cols * 4;
        int otherCap = cols * 6;

        int cursor = 0;
        int firstEnd = Math.min(gridApps.size(), page1Cap);
        workspace.addView(buildHomePage(gridApps.subList(cursor, firstEnd), cols, preset, dockReserve));
        cursor = firstEnd;

        while (cursor < gridApps.size()) {
            int end = Math.min(gridApps.size(), cursor + otherCap);
            workspace.addView(buildHomePage(gridApps.subList(cursor, end), cols,
                    AppCatalog.WIDGET_PRESET_NONE, dockReserve));
            cursor = end;
        }

        // Last page: Categorized App Library.
        libraryPage = workspace.getChildCount();
        workspace.addView(AppLibraryPage.build(this, theme, catalog, topInset, bottomInset + theme.dp(24),
                new AppLibraryPage.Callbacks() {
                    @Override public void onLaunchApp(AppCatalog.AppItem item) { launchApp(item); }
                    @Override public void onLongPressApp(AppCatalog.AppItem item, View anchor) { showAppMenu(item); }
                    @Override public void onOpenSearch() { openSpotlight(); }
                    @Override public void onOpenSettings() { openSettings(); }
                }));

        workspaceLayer.addView(workspace, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating Search pill + page dots + Glass Dock pinned at bottom for Home pages.
        bottomChrome = new LinearLayout(this);
        bottomChrome.setOrientation(LinearLayout.VERTICAL);
        bottomChrome.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomChrome.setPadding(theme.dp(16), 0, theme.dp(16), bottomInset + theme.dp(10));

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);

        dotsRow = new LinearLayout(this);
        dotsRow.setOrientation(LinearLayout.HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        dotsRow.setPadding(theme.dp(10), theme.dp(6), theme.dp(10), theme.dp(6));
        dotsRow.setBackground(theme.pillDrawable());
        pillRow.addView(dotsRow);

        searchPill = new TextView(this);
        searchPill.setText("🔍  " + getString(R.string.search_pill));
        searchPill.setTextSize(12);
        searchPill.setTypeface(Typeface.DEFAULT_BOLD);
        searchPill.setTextColor(theme.textPrimary);
        searchPill.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        searchPill.setBackground(theme.pillDrawable());
        GlassTheme.attachSpringFeedback(searchPill);
        searchPill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openSpotlight();
        });
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        splp.leftMargin = theme.dp(8);
        pillRow.addView(searchPill, splp);

        bottomChrome.addView(pillRow);

        dockBar = buildDock();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = theme.dp(12);
        bottomChrome.addView(dockBar, dlp);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        workspaceLayer.addView(bottomChrome, blp);

        int clamped = Math.max(0, Math.min(targetPage, workspace.getPageCount() - 1));
        workspace.setPage(clamped, false);
        updateBottomChrome(clamped);
    }

    private View buildTodayPage(int bottomPad) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(18);
        body.setPadding(side, topInset + theme.dp(14), side, bottomPad);

        // Header row: "Today" + customize gear.
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.today_title);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xF5FFFFFF);
        title.setShadowLayer(6f, 0f, 2f, 0x70000000);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView gear = new TextView(this);
        gear.setText("⚙");
        gear.setTextSize(20);
        gear.setTextColor(theme.textPrimary);
        gear.setGravity(Gravity.CENTER);
        gear.setBackground(theme.pillDrawable());
        GlassTheme.attachSpringFeedback(gear);
        gear.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openSettings();
        });
        head.addView(gear, new LinearLayout.LayoutParams(theme.dp(42), theme.dp(42)));
        body.addView(head);

        // Row 1: Clock + Battery side-by-side.
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(156));
        r1lp.topMargin = theme.dp(16);

        GlassWidgets.ClockWidgetView clock = new GlassWidgets.ClockWidgetView(this, theme);
        row1.addView(clock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        GlassWidgets.BatteryWidgetView bat = new GlassWidgets.BatteryWidgetView(this, theme);
        batteryViews.add(bat);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        blp.leftMargin = theme.dp(14);
        row1.addView(bat, blp);
        body.addView(row1, r1lp);

        // Row 2: Quick Controls card (Flashlight, Wi-Fi, Bluetooth, Settings).
        GlassWidgets.QuickControlsWidgetView controls = new GlassWidgets.QuickControlsWidgetView(this, theme);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = theme.dp(14);
        body.addView(controls, clp);

        // Row 3: Calendar + Quick Notes.
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r3lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3lp.topMargin = theme.dp(14);

        GlassWidgets.CalendarWidgetView cal = new GlassWidgets.CalendarWidgetView(this, theme);
        row3.addView(cal, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        GlassWidgets.NotesWidgetView notes = new GlassWidgets.NotesWidgetView(this, theme, catalog);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        nlp.leftMargin = theme.dp(14);
        row3.addView(notes, nlp);
        body.addView(row3, r3lp);

        // Hosted native Android AppWidgets wrapped in Liquid Glass cards.
        for (int widgetId : catalog.androidWidgetIds()) {
            AppWidgetProviderInfo info = widgetManager.getAppWidgetInfo(widgetId);
            if (info == null) {
                catalog.removeAndroidWidgetId(widgetId);
                continue;
            }
            View card = buildAndroidWidgetCard(widgetId, info);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = theme.dp(14);
            body.addView(card, wlp);
        }

        // "+ Add Android Widget" glass pill button.
        TextView addWidget = new TextView(this);
        addWidget.setText("+  " + getString(R.string.widget_add_android));
        addWidget.setTextSize(14);
        addWidget.setTypeface(Typeface.DEFAULT_BOLD);
        addWidget.setTextColor(theme.textPrimary);
        addWidget.setGravity(Gravity.CENTER);
        addWidget.setBackground(theme.pillDrawable());
        addWidget.setPadding(theme.dp(20), theme.dp(12), theme.dp(20), theme.dp(12));
        GlassTheme.attachSpringFeedback(addWidget);
        addWidget.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            launchWidgetPicker();
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.gravity = Gravity.CENTER_HORIZONTAL;
        alp.topMargin = theme.dp(18);
        body.addView(addWidget, alp);

        scroll.addView(body);
        return scroll;
    }

    private View buildAndroidWidgetCard(int widgetId, AppWidgetProviderInfo info) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.cardDrawable(26));
        int pad = theme.dp(10);
        card.setPadding(pad, pad, pad, pad);

        AppWidgetHostView hostView = widgetHost.createView(this, widgetId, info);
        hostView.setAppWidget(widgetId, info);
        int minH = Math.max(theme.dp(110), Math.min(theme.dp(260), info.minHeight + theme.dp(16)));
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

    private View buildHomePage(List<AppCatalog.AppItem> apps, int cols, int widgetPreset, int bottomPad) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(14);
        page.setPadding(side, topInset + theme.dp(12), side, bottomPad);
        page.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            openSettings();
            return true;
        });

        if (widgetPreset != AppCatalog.WIDGET_PRESET_NONE) {
            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            int widgetH = theme.dp(156);
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, widgetH);
            trlp.leftMargin = theme.dp(4);
            trlp.rightMargin = theme.dp(4);
            trlp.bottomMargin = theme.dp(18);

            View left = widgetPreset == AppCatalog.WIDGET_PRESET_CALENDAR_BATTERY
                    ? new GlassWidgets.CalendarWidgetView(this, theme)
                    : new GlassWidgets.ClockWidgetView(this, theme);
            topRow.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

            GlassWidgets.BatteryWidgetView bat = new GlassWidgets.BatteryWidgetView(this, theme);
            batteryViews.add(bat);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            blp.leftMargin = theme.dp(14);
            topRow.addView(bat, blp);

            page.addView(topRow, trlp);
        }

        PackageManager pm = getPackageManager();
        boolean showLabels = catalog.showLabels();
        int iconSize = theme.dp(cols == 5 ? 52 : 60);
        int totalRows = widgetPreset == AppCatalog.WIDGET_PRESET_NONE ? 6 : 4;

        for (int r = 0; r < totalRows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx < apps.size()) {
                    row.addView(buildIconCell(pm, apps.get(idx), iconSize, showLabels),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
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

    private LinearLayout buildDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER);
        dock.setBackground(theme.dockDrawable(30));
        int hPad = theme.dp(12);
        int vPad = theme.dp(13);
        dock.setPadding(hPad, vPad, hPad, vPad);

        PackageManager pm = getPackageManager();
        int iconSize = theme.dp(60);
        for (AppCatalog.AppItem item : catalog.dockItems()) {
            dock.addView(buildIconCell(pm, item, iconSize, false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return dock;
    }

    private View buildIconCell(PackageManager pm, AppCatalog.AppItem item, int iconSize, boolean showLabel) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(theme.dp(3), theme.dp(2), theme.dp(3), theme.dp(2));

        ImageView icon = new ImageView(this);
        icon.setImageBitmap(theme.renderSquircleIcon(item.id(), item.loadDrawable(pm), iconSize));
        cell.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

        if (showLabel) {
            TextView lbl = new TextView(this);
            lbl.setText(item.label);
            lbl.setTextSize(11.5f);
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
            launchApp(item);
        });
        cell.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showAppMenu(item);
            return true;
        });
        return cell;
    }

    private void updateBottomChrome(int page) {
        if (bottomChrome == null || dotsRow == null) return;
        boolean onHome = page >= homeStartPage && page < libraryPage;
        bottomChrome.animate()
                .alpha(onHome ? 1f : 0f)
                .translationY(onHome ? 0f : theme.dp(40))
                .setDuration(180)
                .withEndAction(() -> bottomChrome.setVisibility(onHome ? View.VISIBLE : View.INVISIBLE))
                .start();
        if (onHome) bottomChrome.setVisibility(View.VISIBLE);

        dotsRow.removeAllViews();
        int total = workspace.getPageCount();
        int dotSize = theme.dp(6);
        int dotGap = theme.dp(5);
        for (int i = 0; i < total; i++) {
            final int target = i;
            View dot = new View(this);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(i == page
                    ? (theme.dark ? 0xFFFFFFFF : 0xFF111827)
                    : (theme.dark ? 0x55FFFFFF : 0x44111827));
            dot.setBackground(gd);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dotSize, dotSize);
            if (i > 0) lp.leftMargin = dotGap;
            dot.setOnClickListener(v -> workspace.setPage(target, true));
            dotsRow.addView(dot, lp);
        }
    }

    private void launchApp(AppCatalog.AppItem item) {
        catalog.recordLaunch(item.pkg);
        try {
            startActivity(item.launchIntent());
        } catch (ActivityNotFoundException | SecurityException ignored) { }
    }

    private void showAppMenu(AppCatalog.AppItem item) {
        boolean inDock = catalog.isInDock(item.pkg);
        boolean hidden = catalog.isHidden(item.pkg);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        labels.add(getString(inDock ? R.string.menu_unpin_dock : R.string.menu_pin_dock));
        actions.add(() -> {
            catalog.toggleDock(item.pkg);
            rebuildUi(workspace.getCurrentPage());
        });

        if (!inDock) {
            labels.add(getString(hidden ? R.string.menu_show_home : R.string.menu_hide_home));
            actions.add(() -> {
                catalog.setHidden(item.pkg, !hidden);
                rebuildUi(workspace.getCurrentPage());
            });
        }

        labels.add(getString(R.string.menu_app_info));
        actions.add(() -> {
            Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", item.pkg, null));
            info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(info); } catch (ActivityNotFoundException ignored) { }
        });

        labels.add(getString(R.string.menu_uninstall));
        actions.add(() -> {
            Intent del = new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", item.pkg, null));
            try { startActivity(del); } catch (ActivityNotFoundException ignored) { }
        });

        new AlertDialog.Builder(this)
                .setTitle(item.label)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void openSpotlight() {
        if (spotlight != null) return;
        GlassTheme.applyBackdropBlur(workspaceLayer, theme.dpf(18));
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
        GlassTheme.applyBackdropBlur(workspaceLayer, 0f);
        closing.animate().alpha(0f).setDuration(140).withEndAction(() -> root.removeView(closing)).start();
    }

    private void openSettings() {
        LauncherSettingsDialog.show(this, catalog, new LauncherSettingsDialog.Callbacks() {
            @Override
            public void onSettingsChanged() {
                rebuildUi(workspace != null ? workspace.getCurrentPage() : homeStartPage);
            }

            @Override
            public void onPickAndroidWidget() {
                launchWidgetPicker();
            }
        });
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
