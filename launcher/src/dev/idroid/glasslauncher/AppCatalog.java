// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Manages installed launchable apps, App Library categories matching the reference structure,
 * Home Screen folders, floating Dock, wallpaper selection, weather cache, and preferences.
 */
final class AppCatalog {
    static final int WIDGET_PRESET_WEATHER_CALENDAR = 0;
    static final int WIDGET_PRESET_CLOCK_BATTERY = 1;
    static final int WIDGET_PRESET_NONE = 2;

    enum Category {
        CREATIVITY(R.string.cat_creativity),
        ENTERTAINMENT(R.string.cat_entertainment),
        HEALTH(R.string.cat_health),
        INFO(R.string.cat_info),
        PRODUCTIVITY(R.string.cat_productivity),
        SOCIAL(R.string.cat_social),
        UTILITIES(R.string.cat_utilities),
        GAMES(R.string.cat_games),
        OTHER(R.string.cat_other);

        final int labelRes;
        Category(int labelRes) { this.labelRes = labelRes; }
    }

    static final class AppItem {
        final String pkg;
        final String activity;
        final String label;
        final String labelLower;
        final Category category;
        private Drawable cachedDrawable;

        AppItem(String pkg, String activity, String label, Category category) {
            this.pkg = pkg;
            this.activity = activity;
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.getDefault());
            this.category = category;
        }

        String id() { return pkg + "/" + activity; }

        Drawable loadDrawable(PackageManager pm) {
            if (cachedDrawable != null) return cachedDrawable;
            try {
                cachedDrawable = pm.getActivityIcon(new ComponentName(pkg, activity));
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                try { cachedDrawable = pm.getApplicationIcon(pkg); }
                catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
            }
            return cachedDrawable;
        }

        Intent launchIntent() {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(new ComponentName(pkg, activity));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            return i;
        }
    }

    /** Represents either an app icon or a collapsible folder in a Home grid slot. */
    static final class HomeEntry {
        final AppItem app;
        final String folderName;
        final List<AppItem> folderItems;

        private HomeEntry(AppItem app, String folderName, List<AppItem> folderItems) {
            this.app = app;
            this.folderName = folderName;
            this.folderItems = folderItems;
        }

        static HomeEntry ofApp(AppItem app) {
            return new HomeEntry(app, null, null);
        }

        static HomeEntry ofFolder(String name, List<AppItem> items) {
            return new HomeEntry(null, name, items);
        }

        boolean isFolder() { return folderItems != null; }
    }

    static final class WeatherSnapshot {
        final String city;
        final int tempC;
        final int highC;
        final int lowC;
        final int wmoCode;
        final long fetchedAt;

        WeatherSnapshot(String city, int tempC, int highC, int lowC, int wmoCode, long fetchedAt) {
            this.city = city;
            this.tempC = tempC;
            this.highC = highC;
            this.lowC = lowC;
            this.wmoCode = wmoCode;
            this.fetchedAt = fetchedAt;
        }
    }

    private static final String PREFS = "glass_launcher_prefs";
    private static final String KEY_DOCK = "dock_pkgs";
    private static final String KEY_HIDDEN = "hidden_pkgs";
    private static final String KEY_HOME_ORDER = "home_order_pkgs";
    private static final String KEY_FOLDER_PKGS = "folder_util_pkgs";
    private static final String KEY_FOLDER_INIT = "folder_util_init";
    private static final String KEY_FOLDER_NAME = "folder_util_name";
    private static final String KEY_STYLE = "glass_style";
    private static final String KEY_ICON_THEME = "icon_theme_pack";
    private static final String KEY_ICON_STYLE = "icon_finish_style";
    private static final String KEY_ICON_TINT = "icon_tint_color";
    private static final String KEY_WALLPAPER = "wallpaper_preset";
    private static final String KEY_COLS = "grid_cols";
    private static final String KEY_LABELS = "show_labels";
    private static final String KEY_HOME_WIDGETS = "home_widgets_v2";
    private static final String KEY_NOTE = "quick_note";
    private static final String KEY_ANDROID_WIDGETS = "android_widget_ids";
    private static final String KEY_USAGE_PREFIX = "use_";
    private static final String KEY_WEATHER_CITY = "weather_city";
    private static final String KEY_WEATHER_TEMP = "weather_temp";
    private static final String KEY_WEATHER_HIGH = "weather_high";
    private static final String KEY_WEATHER_LOW = "weather_low";
    private static final String KEY_WEATHER_CODE = "weather_code";
    private static final String KEY_WEATHER_TIME = "weather_time";

    private final Context app;
    private final SharedPreferences prefs;
    private List<AppItem> allApps = Collections.emptyList();

    AppCatalog(Context c) {
        this.app = c.getApplicationContext();
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    void reload() {
        PackageManager pm = app.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        String selfPkg = app.getPackageName();
        Map<String, AppItem> unique = new LinkedHashMap<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            String act = ri.activityInfo.name;
            if (pkg == null || act == null || pkg.equals(selfPkg)) continue;
            String key = pkg + "/" + act;
            if (unique.containsKey(key)) continue;
            CharSequence raw = ri.loadLabel(pm);
            String label = raw != null && raw.length() > 0 ? raw.toString().trim() : pkg;
            Category cat = classify(ri.activityInfo.applicationInfo, pkg, label);
            unique.put(key, new AppItem(pkg, act, label, cat));
        }
        List<AppItem> list = new ArrayList<>(unique.values());
        Collections.sort(list, Comparator.comparing(a -> a.labelLower));
        allApps = list;
        seedUtilitiesFolderOnce();
    }

    private void seedUtilitiesFolderOnce() {
        if (prefs.getBoolean(KEY_FOLDER_INIT, false)) return;
        Set<String> dockPkgs = new HashSet<>();
        for (AppItem d : dockItems()) dockPkgs.add(d.pkg);
        Set<String> seed = new HashSet<>();
        for (AppItem item : allApps) {
            if (dockPkgs.contains(item.pkg)) continue;
            String p = (item.pkg + " " + item.labelLower).toLowerCase(Locale.ROOT);
            if (containsAny(p, "calc", "compass", "recorder", "scanner", "measure", "soundrecorder",
                    "screenrecorder", "fmradio", "remote", "miui.compass", "mipay", "cleaner")) {
                seed.add(item.pkg);
                if (seed.size() >= 6) break;
            }
        }
        prefs.edit()
                .putBoolean(KEY_FOLDER_INIT, true)
                .putStringSet(KEY_FOLDER_PKGS, seed)
                .apply();
    }

    List<AppItem> all() { return allApps; }

    List<AppItem> dockItems() {
        List<String> saved = savedDockPackages();
        List<AppItem> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (!saved.isEmpty()) {
            for (String pkg : saved) {
                AppItem item = findByPackage(pkg);
                if (item != null && seen.add(item.pkg) && result.size() < 4) result.add(item);
            }
            return result;
        }
        // Default 4-slot dock: Phone, Browser, Messages/WhatsApp, Music/Spotify.
        String[][] hints = new String[][] {
                {"dialer", "telecom", "phone", "contacts"},
                {"chrome", "browser", "firefox", "brave", "opera", "edge"},
                {"whatsapp", "messaging", "mms", "telegram", "messages"},
                {"spotify", "music", "ytmusic", "youtube", "camera"},
        };
        for (String[] group : hints) {
            AppItem match = findMatching(group, seen);
            if (match != null && seen.add(match.pkg)) result.add(match);
        }
        for (AppItem item : allApps) {
            if (result.size() >= 4) break;
            if (seen.add(item.pkg)) result.add(item);
        }
        return result;
    }

    List<HomeEntry> homeEntries() {
        Set<String> dockPkgs = new HashSet<>();
        for (AppItem d : dockItems()) dockPkgs.add(d.pkg);
        Set<String> hidden = hiddenPackages();
        Set<String> inFolder = folderPackages();

        List<AppItem> folderList = new ArrayList<>();
        Map<String, AppItem> available = new LinkedHashMap<>();
        List<AppItem> priority = new ArrayList<>();
        List<AppItem> rest = new ArrayList<>();

        for (AppItem item : allApps) {
            if (dockPkgs.contains(item.pkg) || hidden.contains(item.pkg)) continue;
            if (inFolder.contains(item.pkg)) {
                folderList.add(item);
                continue;
            }
            available.put(item.pkg, item);
            GlassIconPack.Role r = GlassIconPack.detectRole(item.pkg, item.labelLower);
            if (r != GlassIconPack.Role.NONE && r != GlassIconPack.Role.SETTINGS) {
                priority.add(item);
            } else {
                rest.add(item);
            }
        }
        AppItem glassSettings = new AppItem(GlassIconPack.VIRTUAL_SETTINGS_PKG,
                GlassSettingsActivity.class.getName(),
                app.getString(R.string.settings_title), Category.UTILITIES);
        available.put(glassSettings.pkg, glassSettings);

        List<AppItem> ordered = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        List<String> savedOrder = savedHomeOrder();
        if (!savedOrder.isEmpty()) {
            for (String pkg : savedOrder) {
                AppItem item = available.get(pkg);
                if (item != null && placed.add(pkg)) ordered.add(item);
            }
            for (AppItem item : priority) if (placed.add(item.pkg)) ordered.add(item);
            if (placed.add(glassSettings.pkg)) ordered.add(Math.min(ordered.size(), 14), glassSettings);
            for (AppItem item : rest) if (placed.add(item.pkg)) ordered.add(item);
        } else {
            ordered.addAll(priority);
            ordered.add(Math.min(ordered.size(), 14), glassSettings);
            ordered.addAll(rest);
        }

        List<HomeEntry> out = new ArrayList<>(ordered.size() + 1);
        for (AppItem item : ordered) out.add(HomeEntry.ofApp(item));
        if (!folderList.isEmpty()) {
            int pos = Math.min(out.size(), 26);
            out.add(pos, HomeEntry.ofFolder(folderName(), folderList));
        }
        return out;
    }

    /** Moves {@code draggedPkg} to the slot occupied by {@code targetPkg} and persists custom order. */
    void reorderHomeApp(String draggedPkg, String targetPkg) {
        if (draggedPkg == null || targetPkg == null || draggedPkg.equals(targetPkg)) return;
        List<String> order = new ArrayList<>();
        for (HomeEntry e : homeEntries()) {
            if (!e.isFolder() && e.app != null) order.add(e.app.pkg);
        }
        int from = order.indexOf(draggedPkg);
        int to = order.indexOf(targetPkg);
        if (from < 0 || to < 0 || from == to) return;
        order.remove(from);
        order.add(to, draggedPkg);
        saveHomeOrder(order);
    }

    private List<String> savedHomeOrder() {
        String raw = prefs.getString(KEY_HOME_ORDER, "");
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String p : raw.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private void saveHomeOrder(List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pkgs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pkgs.get(i));
        }
        prefs.edit().putString(KEY_HOME_ORDER, sb.toString()).apply();
    }

    String folderName() {
        String saved = prefs.getString(KEY_FOLDER_NAME, "");
        return (saved == null || saved.trim().isEmpty())
                ? app.getString(R.string.folder_utilities) : saved.trim();
    }

    void setFolderName(String name) {
        prefs.edit().putString(KEY_FOLDER_NAME, name == null ? "" : name.trim()).apply();
    }

    boolean isInFolder(String pkg) { return folderPackages().contains(pkg); }

    void setInFolder(String pkg, boolean add) {
        Set<String> set = new HashSet<>(folderPackages());
        if (add) set.add(pkg); else set.remove(pkg);
        prefs.edit().putStringSet(KEY_FOLDER_PKGS, set).apply();
    }

    List<AppItem> suggestions(int limit) {
        List<AppItem> copy = new ArrayList<>(allApps);
        Collections.sort(copy, (a, b) -> {
            int ca = launchCount(a.pkg);
            int cb = launchCount(b.pkg);
            if (ca != cb) return Integer.compare(cb, ca);
            return a.labelLower.compareTo(b.labelLower);
        });
        return copy.size() > limit ? copy.subList(0, limit) : copy;
    }

    Map<Category, List<AppItem>> byCategory() {
        Map<Category, List<AppItem>> map = new LinkedHashMap<>();
        for (Category c : Category.values()) map.put(c, new ArrayList<>());
        for (AppItem item : allApps) map.get(item.category).add(item);
        return map;
    }

    void recordLaunch(String pkg) {
        prefs.edit().putInt(KEY_USAGE_PREFIX + pkg, launchCount(pkg) + 1).apply();
    }

    int launchCount(String pkg) { return prefs.getInt(KEY_USAGE_PREFIX + pkg, 0); }

    boolean isInDock(String pkg) {
        for (AppItem d : dockItems()) if (d.pkg.equals(pkg)) return true;
        return false;
    }

    void toggleDock(String pkg) {
        List<String> list = new ArrayList<>();
        for (AppItem d : dockItems()) list.add(d.pkg);
        if (list.contains(pkg)) list.remove(pkg);
        else {
            if (list.size() >= 4) list.remove(list.size() - 1);
            list.add(pkg);
        }
        saveDockPackages(list);
    }

    boolean isHidden(String pkg) { return hiddenPackages().contains(pkg); }

    void setHidden(String pkg, boolean hide) {
        Set<String> set = new HashSet<>(hiddenPackages());
        if (hide) set.add(pkg); else set.remove(pkg);
        prefs.edit().putStringSet(KEY_HIDDEN, set).apply();
    }

    int hiddenCount() { return hiddenPackages().size(); }
    void restoreAllHidden() { prefs.edit().remove(KEY_HIDDEN).apply(); }

    int glassStyle() { return prefs.getInt(KEY_STYLE, GlassTheme.STYLE_DARK); }
    void setGlassStyle(int style) { prefs.edit().putInt(KEY_STYLE, style).apply(); }

    boolean iconThemeEnabled() { return prefs.getBoolean(KEY_ICON_THEME, true); }
    void setIconThemeEnabled(boolean on) { prefs.edit().putBoolean(KEY_ICON_THEME, on).apply(); }

    int iconStyle() { return prefs.getInt(KEY_ICON_STYLE, GlassIconPack.ICON_STYLE_DEFAULT); }
    void setIconStyle(int style) { prefs.edit().putInt(KEY_ICON_STYLE, style).apply(); }

    int iconTint() { return prefs.getInt(KEY_ICON_TINT, 0xFF38BDF8); }
    void setIconTint(int color) { prefs.edit().putInt(KEY_ICON_TINT, color).apply(); }

    int wallpaperPreset() { return prefs.getInt(KEY_WALLPAPER, LiquidWallpaper.WP_MIDNIGHT); }
    void setWallpaperPreset(int preset) { prefs.edit().putInt(KEY_WALLPAPER, preset).apply(); }

    int gridColumns() { return prefs.getInt(KEY_COLS, 4); }
    void setGridColumns(int cols) { prefs.edit().putInt(KEY_COLS, cols == 5 ? 5 : 4).apply(); }

    boolean showLabels() { return prefs.getBoolean(KEY_LABELS, true); }
    void setShowLabels(boolean show) { prefs.edit().putBoolean(KEY_LABELS, show).apply(); }

    int homeWidgetPreset() { return prefs.getInt(KEY_HOME_WIDGETS, WIDGET_PRESET_WEATHER_CALENDAR); }
    void setHomeWidgetPreset(int preset) { prefs.edit().putInt(KEY_HOME_WIDGETS, preset).apply(); }

    String quickNote() { return prefs.getString(KEY_NOTE, ""); }
    void setQuickNote(String text) { prefs.edit().putString(KEY_NOTE, text == null ? "" : text).apply(); }

    String weatherCity() { return prefs.getString(KEY_WEATHER_CITY, "São Paulo"); }
    void setWeatherCity(String city) {
        prefs.edit()
                .putString(KEY_WEATHER_CITY, city == null ? "" : city.trim())
                .remove(KEY_WEATHER_TIME)
                .apply();
    }

    WeatherSnapshot cachedWeather() {
        long t = prefs.getLong(KEY_WEATHER_TIME, 0L);
        if (t <= 0L) return null;
        return new WeatherSnapshot(
                prefs.getString(KEY_WEATHER_CITY, "São Paulo"),
                prefs.getInt(KEY_WEATHER_TEMP, 22),
                prefs.getInt(KEY_WEATHER_HIGH, 26),
                prefs.getInt(KEY_WEATHER_LOW, 17),
                prefs.getInt(KEY_WEATHER_CODE, 0),
                t);
    }

    void saveWeather(WeatherSnapshot snap) {
        prefs.edit()
                .putString(KEY_WEATHER_CITY, snap.city)
                .putInt(KEY_WEATHER_TEMP, snap.tempC)
                .putInt(KEY_WEATHER_HIGH, snap.highC)
                .putInt(KEY_WEATHER_LOW, snap.lowC)
                .putInt(KEY_WEATHER_CODE, snap.wmoCode)
                .putLong(KEY_WEATHER_TIME, snap.fetchedAt)
                .apply();
    }

    List<Integer> androidWidgetIds() {
        String raw = prefs.getString(KEY_ANDROID_WIDGETS, "");
        List<Integer> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split(",")) {
            try {
                int id = Integer.parseInt(part.trim());
                if (id > 0 && !out.contains(id)) out.add(id);
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    void addAndroidWidgetId(int id) {
        List<Integer> ids = androidWidgetIds();
        if (!ids.contains(id)) {
            ids.add(id);
            saveAndroidWidgetIds(ids);
        }
    }

    void removeAndroidWidgetId(int id) {
        List<Integer> ids = androidWidgetIds();
        if (ids.remove(Integer.valueOf(id))) saveAndroidWidgetIds(ids);
    }

    private void saveAndroidWidgetIds(List<Integer> ids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(ids.get(i));
        }
        prefs.edit().putString(KEY_ANDROID_WIDGETS, sb.toString()).apply();
    }

    private Set<String> hiddenPackages() {
        Set<String> s = prefs.getStringSet(KEY_HIDDEN, null);
        return s == null ? Collections.emptySet() : s;
    }

    private Set<String> folderPackages() {
        Set<String> s = prefs.getStringSet(KEY_FOLDER_PKGS, null);
        return s == null ? Collections.emptySet() : s;
    }

    private List<String> savedDockPackages() {
        String raw = prefs.getString(KEY_DOCK, "");
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String p : raw.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private void saveDockPackages(List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pkgs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pkgs.get(i));
        }
        prefs.edit().putString(KEY_DOCK, sb.toString()).apply();
    }

    private AppItem findByPackage(String pkg) {
        for (AppItem a : allApps) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    private AppItem findMatching(String[] hints, Set<String> exclude) {
        for (String h : hints) {
            for (AppItem a : allApps) {
                if (exclude.contains(a.pkg)) continue;
                if (a.pkg.toLowerCase(Locale.ROOT).contains(h)) return a;
            }
        }
        return null;
    }

    private static Category classify(ApplicationInfo info, String pkg, String label) {
        String p = (pkg + " " + label).toLowerCase(Locale.ROOT);
        if (containsAny(p, "camera", "photo", "gallery", "snapseed", "lightroom", "canva",
                "capcut", "editor", "sketch", "draw", "picsart", "vsco"))
            return Category.CREATIVITY;
        if (containsAny(p, "health", "fitness", "strava", "mi.health", "wearable", "sleep",
                "workout", "nike", "samsunghealth", "zepp"))
            return Category.HEALTH;
        if (containsAny(p, "whatsapp", "instagram", "telegram", "discord", "facebook", "twitter",
                "threads", "snapchat", "messenger", "tiktok", "reddit", "signal", "dialer",
                "phone", "telecom", "messaging", "mms"))
            return Category.SOCIAL;
        if (containsAny(p, "spotify", "youtube", "netflix", "music", "video", "twitch", "prime",
                "disney", "podcast", "vlc", "play.store", "vending", "hbo", "globoplay", "crunchyroll"))
            return Category.ENTERTAINMENT;
        if (containsAny(p, "news", "books", "kindle", "maps", "translate", "weather", "stocks",
                "wikipedia", "medium", "reader", "g1", "uol"))
            return Category.INFO;
        if (containsAny(p, "mail", "gmail", "calendar", "notes", "docs", "sheets", "drive",
                "office", "notion", "slack", "teams", "zoom", "bank", "nubank", "inter", "itau",
                "bradesco", "santander", "mercado", "picpay", "pagbank", "wallet", "files",
                "contacts", "browser", "chrome", "firefox", "brave"))
            return Category.PRODUCTIVITY;
        if (containsAny(p, "settings", "clock", "calc", "compass", "recorder", "scanner", "miui",
                "xiaomi", "security", "cleaner", "remote", "home", "authenticator", "vpn"))
            return Category.UTILITIES;
        if (Build.VERSION.SDK_INT >= 26 && info != null) {
            switch (info.category) {
                case ApplicationInfo.CATEGORY_GAME: return Category.GAMES;
                case ApplicationInfo.CATEGORY_SOCIAL: return Category.SOCIAL;
                case ApplicationInfo.CATEGORY_AUDIO:
                case ApplicationInfo.CATEGORY_VIDEO: return Category.ENTERTAINMENT;
                case ApplicationInfo.CATEGORY_IMAGE: return Category.CREATIVITY;
                case ApplicationInfo.CATEGORY_PRODUCTIVITY: return Category.PRODUCTIVITY;
                case ApplicationInfo.CATEGORY_MAPS:
                case ApplicationInfo.CATEGORY_NEWS: return Category.INFO;
                default: break;
            }
        }
        if (containsAny(p, "game", "roblox", "minecraft", "genshin", "clash", "pubg", "brawl",
                "freefire", "codm", "steam", "epic", "playgames"))
            return Category.GAMES;
        return Category.OTHER;
    }

    private static boolean containsAny(String hay, String... needles) {
        for (String n : needles) if (hay.contains(n)) return true;
        return false;
    }
}
