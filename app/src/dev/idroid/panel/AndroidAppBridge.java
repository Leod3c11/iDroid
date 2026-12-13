// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bridges native Android apps onto the real iOS SpringBoard.
 *
 * <p>On the host side, {@link #start(Context)} reads newline-delimited Android package names
 * from {@code android-launch.fifo} (mapped to {@code /dev/idroid-android-launch} by
 * {@code kernel/bsd.cpp} for {@code AndroidBridge} executables) and launches the matching
 * native Android app (or {@link SettingsActivity} when the package is iDroid itself).
 *
 * <p>{@link #showPicker(Activity)} lets the user pick installed Android apps and generates
 * tiny iOS {@code .app} bundles staged into {@code iDroidInbox} using the bundled unsigned
 * {@code assets/androidbridge/AndroidBridge} UIScene binary, each app's label, and native
 * icons. {@code idroid-installd} ad-hoc signs each bundle with its own {@code CFBundleIdentifier}
 * and registers it with LaunchServices.
 */
final class AndroidAppBridge {
    private static final String TAG = "iDroidBridge";
    private static final String ASSET = "androidbridge/AndroidBridge";
    private static final String FIFO = "android-launch.fifo";
    private static final String PREFS = "android_bridge";
    private static final String KEY_INSTALLED = "installed_pkgs";
    private static final String KEY_VERSION = "bridge_version";
    private static final String BUNDLE_PREFIX = "dev.idroid.android.";
    private static final int BRIDGE_VERSION = 2;
    private static final long DEBOUNCE_MS = 600;

    private static final Pattern PLIST_PKG_PATTERN = Pattern.compile(
            "<key>IDroidAndroidPackage</key>\\s*<string>([^<]+)</string>");
    private static final Pattern PLIST_VER_PATTERN = Pattern.compile(
            "<key>IDroidBridgeVersion</key>\\s*<integer>([0-9]+)</integer>");

    private static final List<String> POPULAR_PACKAGES = Arrays.asList(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.instagram.android",
            "com.google.android.youtube",
            "com.android.chrome",
            "com.spotify.music",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.twitter.android",
            "com.facebook.katana",
            "com.facebook.orca",
            "com.discord",
            "com.google.android.gm",
            "com.google.android.apps.maps",
            "com.google.android.apps.photos",
            "com.android.vending",
            "com.google.android.dialer",
            "com.google.android.apps.messaging",
            "com.android.settings"
    );

    private static final Object LOCK = new Object();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static Thread listener;
    private static File listenerHome;
    private static FileDescriptor listenerFd;
    private static WeakReference<Activity> foregroundActivity = new WeakReference<>(null);
    private static String lastPkg;
    private static long lastAt;

    private AndroidAppBridge() { }

    static boolean isAvailable(Context c) {
        try (InputStream in = c.getAssets().open(ASSET)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Tracks the resumed foreground Activity so Android 14–17 BAL checks allow immediate app handoff. */
    static void setForegroundActivity(Activity activity) {
        synchronized (LOCK) {
            foregroundActivity = new WeakReference<>(activity);
        }
    }

    /** Clears foreground tracking when the given Activity pauses. */
    static void clearForegroundActivity(Activity activity) {
        synchronized (LOCK) {
            Activity cur = foregroundActivity.get();
            if (cur == activity) foregroundActivity = new WeakReference<>(null);
        }
    }

    /** Starts (or switches) the background FIFO reader for the active device home directory. */
    static void start(Context context) {
        final Context app = context.getApplicationContext();
        final File home = Kernel.home(app);
        synchronized (LOCK) {
            if (listener != null && listener.isAlive() && home.equals(listenerHome)) return;
            FileDescriptor prevFd = listenerFd;
            listenerFd = null;
            if (prevFd != null) {
                try { Os.close(prevFd); } catch (ErrnoException ignored) { }
            }
            if (listener != null) listener.interrupt();
            listenerHome = home;
            Thread t = new Thread(() -> listenLoop(app, home), "android-app-bridge");
            t.setDaemon(true);
            listener = t;
            t.start();
        }
    }

    private static void listenLoop(Context app, File home) {
        File fifo = new File(home, FIFO);
        File parent = fifo.getParentFile();
        if (parent != null) parent.mkdirs();
        try {
            Os.mkfifo(fifo.getPath(), 0600);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EEXIST) {
                Log.w(TAG, "Cannot create " + fifo + ": " + e.getMessage());
                return;
            }
        }
        FileDescriptor fd = null;
        try {
            if (!OsConstants.S_ISFIFO(Os.lstat(fifo.getPath()).st_mode)) {
                Log.w(TAG, fifo + " is not a FIFO");
                return;
            }
            // O_RDWR keeps a writer open so guest O_NONBLOCK opens never fail with ENXIO
            // and this reader never spins on EOF between launches.
            fd = Os.open(fifo.getPath(), OsConstants.O_RDWR | OsConstants.O_CLOEXEC | OsConstants.O_NOFOLLOW, 0);
            synchronized (LOCK) {
                if (Thread.currentThread() == listener) listenerFd = fd;
            }
            byte[] buf = new byte[512];
            StringBuilder line = new StringBuilder();
            while (!Thread.currentThread().isInterrupted()) {
                int n;
                try {
                    n = Os.read(fd, buf, 0, buf.length);
                } catch (ErrnoException e) {
                    if (e.errno == OsConstants.EINTR) continue;
                    throw e;
                } catch (InterruptedIOException e) {
                    continue;
                }
                if (n <= 0) break;
                for (int i = 0; i < n; i++) {
                    byte b = buf[i];
                    if (b == '\n' || b == '\r') {
                        if (line.length() > 0) {
                            handleRequest(app, line.toString().trim());
                            line.setLength(0);
                        }
                    } else if (line.length() < 260) {
                        line.append((char) (b & 0xFF));
                    }
                }
            }
        } catch (ErrnoException e) {
            Log.w(TAG, "Android app bridge stopped: " + e.getMessage());
        } finally {
            synchronized (LOCK) {
                if (listenerFd == fd) listenerFd = null;
            }
            if (fd != null) {
                try { Os.close(fd); } catch (ErrnoException ignored) { }
            }
        }
    }

    private static void handleRequest(Context app, String pkg) {
        if (!validPackageName(pkg)) return;
        long now = SystemClock.uptimeMillis();
        synchronized (LOCK) {
            if (pkg.equals(lastPkg) && now - lastAt < DEBOUNCE_MS) return;
            lastPkg = pkg;
            lastAt = now;
        }
        new Handler(Looper.getMainLooper()).post(() -> launchOnHost(app, pkg));
    }

    private static void launchOnHost(Context app, String pkg) {
        Intent launch;
        if (app.getPackageName().equals(pkg)) {
            launch = new Intent(app, SettingsActivity.class);
        } else {
            launch = app.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) {
                Log.w(TAG, "No launch intent for " + pkg);
                Toast.makeText(app, app.getString(R.string.launcher_apps_not_installed, pkg),
                        Toast.LENGTH_LONG).show();
                return;
            }
        }
        Activity fg;
        synchronized (LOCK) {
            fg = foregroundActivity.get();
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            if (fg != null && !fg.isFinishing() && !fg.isDestroyed()) {
                fg.startActivity(launch);
            } else {
                app.startActivity(launch);
            }
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Cannot launch " + pkg, e);
            Toast.makeText(app, app.getString(R.string.launcher_apps_launch_failed, pkg),
                    Toast.LENGTH_LONG).show();
        }
    }

    static boolean validPackageName(String s) {
        if (s == null || s.length() < 3 || s.length() > 255) return false;
        boolean hasDot = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.') {
                if (i == 0 || i + 1 == s.length() || s.charAt(i - 1) == '.') return false;
                hasDot = true;
            } else if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return hasDot;
    }

    static int installedCount(Context c) {
        return installedPackages(c).size();
    }

    /** Ensures the built-in "iDroid Settings" icon is staged on SpringBoard once Launcher Mode is turned on. */
    static void ensureSettingsShortcut(Context context) {
        Context app = context.getApplicationContext();
        if (!isAvailable(app)) return;
        Set<String> installed = installedPackages(app);
        if (installed.contains(app.getPackageName())) return;
        AppEntry settings = createSettingsEntry(app);
        stageApps(app, Collections.singletonList(settings), false);
    }

    /**
     * Scans installed {@code AB_*.app} bundles inside {@code root} before boot and automatically
     * re-stages any bundle built before {@link #BRIDGE_VERSION} (e.g., pre-UIScene v1 bundles or
     * bundles restored from an older backup) so {@code idroid-installd} upgrades them transparently.
     */
    static void upgradeInstalledBridgesIfNeeded(Context context, File root) {
        Context app = context.getApplicationContext();
        if (!isAvailable(app) || root == null) return;
        File home = root.getParentFile();
        if (home == null) return;

        Set<String> discoveredAll = new LinkedHashSet<>();
        Set<String> needsUpgrade = new LinkedHashSet<>();
        scanInstalledBundlesInRoot(root, discoveredAll, needsUpgrade);

        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> tracked = installedPackages(app);
        if (prefs.getInt(KEY_VERSION, 0) < BRIDGE_VERSION) {
            needsUpgrade.addAll(tracked);
        }

        if (!discoveredAll.isEmpty() && !tracked.containsAll(discoveredAll)) {
            Set<String> merged = new HashSet<>(tracked);
            merged.addAll(discoveredAll);
            prefs.edit().putStringSet(KEY_INSTALLED, merged).apply();
        }
        if (needsUpgrade.isEmpty()) {
            if (prefs.getInt(KEY_VERSION, 0) < BRIDGE_VERSION) {
                prefs.edit().putInt(KEY_VERSION, BRIDGE_VERSION).apply();
            }
            return;
        }

        File inbox = new InstallJobs(home).inbox;
        Set<String> alreadyQueued = pendingBridgeDirs(inbox);
        List<AppEntry> toStage = resolveEntriesForPackages(app, needsUpgrade, alreadyQueued);
        if (toStage.isEmpty()) {
            prefs.edit().putInt(KEY_VERSION, BRIDGE_VERSION).apply();
            return;
        }

        byte[] stub;
        try (InputStream in = app.getAssets().open(ASSET)) {
            stub = readAll(in);
        } catch (IOException e) {
            Log.w(TAG, "Cannot read " + ASSET + " for bridge upgrade", e);
            return;
        }
        if (!inbox.isDirectory() && !inbox.mkdirs()) return;

        int staged = 0;
        Set<String> updated = new HashSet<>(installedPackages(app));
        for (AppEntry entry : toStage) {
            try {
                stageOne(inbox, stub, entry);
                updated.add(entry.pkg);
                staged++;
            } catch (IOException ex) {
                Log.w(TAG, "Cannot upgrade AndroidBridge for " + entry.pkg, ex);
            }
        }
        prefs.edit()
                .putStringSet(KEY_INSTALLED, updated)
                .putInt(KEY_VERSION, BRIDGE_VERSION)
                .apply();
        if (staged > 0) {
            Log.i(TAG, "Auto-staged UIScene bridge upgrade for " + staged + " Android app(s)");
            Installer.wake(new File(inbox, ".wake"));
        }
    }

    /** Re-stages all Android apps currently on iOS with the latest UIScene binary and fresh icons. */
    static void rebuildInstalled(Activity activity) {
        if (!isAvailable(activity)) {
            Toast.makeText(activity, R.string.launcher_apps_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        if (!Kernel.hasFirmware(activity)) {
            Toast.makeText(activity, R.string.ipa_no_ios, Toast.LENGTH_LONG).show();
            return;
        }
        final Context app = activity.getApplicationContext();
        WORKER.execute(() -> {
            Set<String> pkgs = new LinkedHashSet<>(installedPackages(app));
            File root = new File(Kernel.home(app), "root");
            scanInstalledBundlesInRoot(root, pkgs, null);
            if (pkgs.isEmpty()) {
                toast(app, app.getString(R.string.launcher_apps_none_installed));
                return;
            }
            List<AppEntry> entries = resolveEntriesForPackages(app, pkgs, Collections.emptySet());
            if (entries.isEmpty()) {
                toast(app, app.getString(R.string.launcher_apps_none_installed));
                return;
            }
            stageAppsBlocking(app, entries, true, R.string.launcher_apps_rebuilding);
        });
    }

    static void showPicker(Activity activity) {
        showPickerInternal(activity, false);
    }

    /** Opens the Android app picker with common installed daily apps pre-selected for 1-tap setup. */
    static void showQuickAddPicker(Activity activity) {
        showPickerInternal(activity, true);
    }

    private static void showPickerInternal(Activity activity, boolean preselectPopular) {
        if (!isAvailable(activity)) {
            Toast.makeText(activity, R.string.launcher_apps_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        if (!Kernel.hasFirmware(activity)) {
            Toast.makeText(activity, R.string.ipa_no_ios, Toast.LENGTH_LONG).show();
            return;
        }
        AlertDialog loading = new AlertDialog.Builder(activity)
                .setTitle(R.string.launcher_apps_title)
                .setMessage(R.string.launcher_apps_loading)
                .setCancelable(true)
                .show();
        final Context app = activity.getApplicationContext();
        WORKER.execute(() -> {
            Set<String> diskInstalled = new LinkedHashSet<>(installedPackages(app));
            scanInstalledBundlesInRoot(new File(Kernel.home(app), "root"), diskInstalled, null);
            if (!diskInstalled.isEmpty()) {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putStringSet(KEY_INSTALLED, diskInstalled).apply();
            }
            List<AppEntry> entries = queryApps(app);
            Set<String> initialSelection = preselectPopular
                    ? findPopularInstalled(app, entries, diskInstalled)
                    : Collections.emptySet();
            activity.runOnUiThread(() -> {
                if (loading.isShowing()) loading.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (entries.isEmpty()) {
                    Toast.makeText(activity, R.string.launcher_apps_empty, Toast.LENGTH_LONG).show();
                    return;
                }
                showPickerDialog(activity, entries, diskInstalled, initialSelection);
            });
        });
    }

    private static Set<String> findPopularInstalled(Context app, List<AppEntry> entries, Set<String> alreadyInstalled) {
        Set<String> available = new HashSet<>();
        for (AppEntry e : entries) available.add(e.pkg);

        Set<String> picked = new LinkedHashSet<>();
        String selfPkg = app.getPackageName();
        if (available.contains(selfPkg) && !alreadyInstalled.contains(selfPkg)) picked.add(selfPkg);
        for (String pkg : POPULAR_PACKAGES) {
            if (available.contains(pkg) && !alreadyInstalled.contains(pkg)) picked.add(pkg);
        }

        PackageManager pm = app.getPackageManager();
        Intent[] standardIntents = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MARKET),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR),
                new Intent(Intent.ACTION_DIAL),
                new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        };
        for (Intent intent : standardIntents) {
            try {
                ResolveInfo ri = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null) {
                    String pkg = ri.activityInfo.packageName;
                    if (available.contains(pkg) && !alreadyInstalled.contains(pkg)) picked.add(pkg);
                }
            } catch (RuntimeException ignored) { }
        }
        return picked;
    }

    private static final class AppEntry {
        final String pkg;
        final String label;
        final Drawable icon;
        final boolean isSettings;

        AppEntry(String pkg, String label, Drawable icon, boolean isSettings) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
            this.isSettings = isSettings;
        }
    }

    private static AppEntry createSettingsEntry(Context app) {
        Drawable selfIcon = null;
        try { selfIcon = app.getApplicationInfo().loadIcon(app.getPackageManager()); }
        catch (RuntimeException ignored) { }
        return new AppEntry(app.getPackageName(), app.getString(R.string.launcher_settings_app), selfIcon, true);
    }

    private static List<AppEntry> queryApps(Context app) {
        PackageManager pm = app.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        String selfPkg = app.getPackageName();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(selfPkg) || !validPackageName(pkg) || byPkg.containsKey(pkg)) continue;
            CharSequence rawLabel = ri.loadLabel(pm);
            String label = rawLabel != null && rawLabel.length() > 0 ? rawLabel.toString().trim() : pkg;
            Drawable icon = null;
            try { icon = ri.loadIcon(pm); } catch (RuntimeException ignored) { }
            byPkg.put(pkg, new AppEntry(pkg, label, icon, false));
        }
        List<AppEntry> list = new ArrayList<>(byPkg.values());
        Collections.sort(list, Comparator.comparing(e -> e.label.toLowerCase(Locale.getDefault())));
        list.add(0, createSettingsEntry(app));
        return list;
    }

    private static List<AppEntry> resolveEntriesForPackages(Context app, Set<String> pkgs, Set<String> skipDirs) {
        Map<String, AppEntry> catalog = new LinkedHashMap<>();
        for (AppEntry e : queryApps(app)) catalog.put(e.pkg, e);
        PackageManager pm = app.getPackageManager();
        List<AppEntry> out = new ArrayList<>();
        for (String pkg : pkgs) {
            if (!validPackageName(pkg)) continue;
            if (skipDirs.contains(sanitizeDirName(pkg) + ".app")) continue;
            AppEntry e = catalog.get(pkg);
            if (e != null) {
                out.add(e);
            } else if (pkg.equals(app.getPackageName())) {
                out.add(createSettingsEntry(app));
            } else {
                try {
                    android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence rawLabel = ai.loadLabel(pm);
                    String label = rawLabel != null && rawLabel.length() > 0 ? rawLabel.toString().trim() : pkg;
                    Drawable icon = null;
                    try { icon = ai.loadIcon(pm); } catch (RuntimeException ignored) { }
                    out.add(new AppEntry(pkg, label, icon, false));
                } catch (PackageManager.NameNotFoundException ignored) {
                    // Android app was uninstalled; nothing to rebuild.
                }
            }
        }
        return out;
    }

    private static void scanInstalledBundlesInRoot(File root, Set<String> allFound, Set<String> outdatedFound) {
        File containers = new File(root, "private/var/containers/Bundle/Application");
        File[] uuids = containers.listFiles();
        if (uuids == null) return;
        for (File dir : uuids) {
            if (!dir.isDirectory()) continue;
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File child : children) {
                String name = child.getName();
                if (!child.isDirectory() || !name.startsWith("AB_") || !name.endsWith(".app")) continue;
                File plist = new File(child, "Info.plist");
                if (!plist.isFile()) continue;
                String xml = readUtf8Small(plist);
                if (xml == null) continue;
                Matcher pkgM = PLIST_PKG_PATTERN.matcher(xml);
                if (!pkgM.find()) continue;
                String pkg = xmlUnescape(pkgM.group(1).trim());
                if (!validPackageName(pkg)) continue;
                if (allFound != null) allFound.add(pkg);
                if (outdatedFound != null) {
                    boolean hasScene = xml.contains("UIApplicationSceneManifest");
                    int ver = 0;
                    Matcher verM = PLIST_VER_PATTERN.matcher(xml);
                    if (verM.find()) {
                        try { ver = Integer.parseInt(verM.group(1)); } catch (NumberFormatException ignored) { }
                    }
                    if (!hasScene || ver < BRIDGE_VERSION) outdatedFound.add(pkg);
                }
            }
        }
    }

    private static Set<String> pendingBridgeDirs(File inbox) {
        Set<String> out = new HashSet<>();
        File[] jobs = inbox.listFiles();
        if (jobs == null) return out;
        for (File job : jobs) {
            if (!job.isDirectory()) continue;
            File payload = new File(job, "Payload");
            File[] apps = payload.listFiles();
            if (apps == null) continue;
            for (File a : apps) {
                String n = a.getName();
                if (a.isDirectory() && n.startsWith("AB_") && n.endsWith(".app")) out.add(n);
            }
        }
        return out;
    }

    private static void showPickerDialog(Activity activity, List<AppEntry> all,
                                         Set<String> alreadyInstalled, Set<String> initialSelection) {
        Set<String> selected = new HashSet<>(initialSelection);
        List<AppEntry> filtered = new ArrayList<>(all);
        final boolean[] installedOnly = {false};

        int pad = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 12, activity.getResources().getDisplayMetrics()));
        int iconSize = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 40, activity.getResources().getDisplayMetrics()));

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText search = new EditText(activity);
        search.setHint(R.string.launcher_apps_search);
        search.setSingleLine(true);
        container.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(0, pad / 3, 0, pad / 3);

        Button filterBtn = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        filterBtn.setAllCaps(false);
        filterBtn.setTextSize(13);
        Button selectAllBtn = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        selectAllBtn.setAllCaps(false);
        selectAllBtn.setTextSize(13);
        controls.addView(filterBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        controls.addView(selectAllBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        container.addView(controls);

        TextView tip = new TextView(activity);
        tip.setText(R.string.launcher_apps_tip);
        tip.setTextSize(12);
        tip.setAlpha(0.65f);
        tip.setPadding(pad / 3, 0, pad / 3, pad / 3);
        container.addView(tip);

        ListView listView = new ListView(activity);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public AppEntry getItem(int position) { return filtered.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                ImageView icon;
                TextView title;
                TextView sub;
                CheckBox check;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof View[]) {
                    row = (LinearLayout) convertView;
                    View[] refs = (View[]) row.getTag();
                    icon = (ImageView) refs[0];
                    title = (TextView) refs[1];
                    sub = (TextView) refs[2];
                    check = (CheckBox) refs[3];
                } else {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(pad / 2, pad * 3 / 4, pad / 2, pad * 3 / 4);

                    icon = new ImageView(activity);
                    icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
                    iconLp.rightMargin = pad;
                    row.addView(icon, iconLp);

                    LinearLayout texts = new LinearLayout(activity);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    title = new TextView(activity);
                    title.setTextSize(16);
                    sub = new TextView(activity);
                    sub.setTextSize(12);
                    sub.setAlpha(0.65f);
                    texts.addView(title);
                    texts.addView(sub);
                    row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

                    check = new CheckBox(activity);
                    check.setFocusable(false);
                    check.setClickable(false);
                    row.addView(check);

                    row.setTag(new View[] {icon, title, sub, check});
                }
                AppEntry item = filtered.get(position);
                if (item.icon != null) icon.setImageDrawable(item.icon);
                else icon.setImageResource(android.R.drawable.sym_def_app_icon);
                title.setText(item.label);
                boolean added = alreadyInstalled.contains(item.pkg);
                sub.setText(added
                        ? "✓ " + activity.getString(R.string.launcher_apps_installed_tag) + " · " + item.pkg
                        : item.pkg);
                check.setChecked(selected.contains(item.pkg));
                return row;
            }
        };
        listView.setAdapter(adapter);
        container.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.launcher_apps_title)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.launcher_apps_rebuild_short, (d, w) -> rebuildInstalled(activity))
                .setPositiveButton(R.string.launcher_apps_install, (d, which) -> {
                    List<AppEntry> chosen = new ArrayList<>();
                    for (AppEntry e : all) {
                        if (selected.contains(e.pkg)) chosen.add(e);
                    }
                    if (!chosen.isEmpty()) stageApps(activity.getApplicationContext(), chosen, true);
                })
                .create();

        Runnable updateControls = () -> {
            filterBtn.setText(installedOnly[0]
                    ? activity.getString(R.string.launcher_apps_filter_installed, alreadyInstalled.size())
                    : activity.getString(R.string.launcher_apps_filter_all, all.size()));
            boolean allVisibleSelected = !filtered.isEmpty();
            for (AppEntry e : filtered) {
                if (!selected.contains(e.pkg)) { allVisibleSelected = false; break; }
            }
            selectAllBtn.setText(allVisibleSelected
                    ? R.string.launcher_apps_clear_visible
                    : R.string.launcher_apps_select_visible);
            Button ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (ok != null) {
                ok.setEnabled(!selected.isEmpty());
                ok.setText(selected.isEmpty()
                        ? activity.getString(R.string.launcher_apps_install)
                        : activity.getString(R.string.launcher_apps_install_count, selected.size()));
            }
        };

        Runnable applyFilter = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.getDefault());
            filtered.clear();
            for (AppEntry e : all) {
                if (installedOnly[0] && !alreadyInstalled.contains(e.pkg)) continue;
                if (q.isEmpty()
                        || e.label.toLowerCase(Locale.getDefault()).contains(q)
                        || e.pkg.toLowerCase(Locale.getDefault()).contains(q)) {
                    filtered.add(e);
                }
            }
            adapter.notifyDataSetChanged();
            updateControls.run();
        };

        filterBtn.setOnClickListener(v -> {
            installedOnly[0] = !installedOnly[0];
            applyFilter.run();
        });
        selectAllBtn.setOnClickListener(v -> {
            boolean allSelected = !filtered.isEmpty();
            for (AppEntry e : filtered) {
                if (!selected.contains(e.pkg)) { allSelected = false; break; }
            }
            for (AppEntry e : filtered) {
                if (allSelected) selected.remove(e.pkg);
                else selected.add(e.pkg);
            }
            adapter.notifyDataSetChanged();
            updateControls.run();
        });
        listView.setOnItemClickListener((parent, view, position, id) -> {
            AppEntry item = filtered.get(position);
            if (!selected.remove(item.pkg)) selected.add(item.pkg);
            adapter.notifyDataSetChanged();
            updateControls.run();
        });
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            AppEntry item = filtered.get(position);
            launchOnHost(activity, item.pkg);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { applyFilter.run(); }
        });

        dialog.setOnShowListener(d -> {
            Button neutral = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
            if (neutral != null) neutral.setVisibility(alreadyInstalled.isEmpty() ? View.GONE : View.VISIBLE);
            updateControls.run();
        });
        applyFilter.run();
        dialog.show();
    }

    private static void stageApps(Context app, List<AppEntry> entries, boolean notify) {
        WORKER.execute(() -> stageAppsBlocking(app, entries, notify, R.string.launcher_apps_staging));
    }

    private static void stageAppsBlocking(Context app, List<AppEntry> entries, boolean notify, int okMsgRes) {
        byte[] stub;
        try (InputStream in = app.getAssets().open(ASSET)) {
            stub = readAll(in);
        } catch (IOException e) {
            Log.e(TAG, "Cannot read " + ASSET, e);
            if (notify) toast(app, app.getString(R.string.launcher_apps_failed));
            return;
        }
        File inbox = new InstallJobs(Kernel.home(app)).inbox;
        if (!inbox.isDirectory() && !inbox.mkdirs()) {
            if (notify) toast(app, app.getString(R.string.launcher_apps_failed));
            return;
        }
        Set<String> installed = new HashSet<>(installedPackages(app));
        int staged = 0;
        for (AppEntry e : entries) {
            try {
                stageOne(inbox, stub, e);
                installed.add(e.pkg);
                staged++;
            } catch (IOException ex) {
                Log.w(TAG, "Cannot stage " + e.pkg, ex);
            }
        }
        if (staged > 0) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_INSTALLED, installed)
                    .putInt(KEY_VERSION, BRIDGE_VERSION)
                    .apply();
            Installer.wake(new File(inbox, ".wake"));
            if (notify) toast(app, app.getString(okMsgRes, staged));
        } else if (notify) {
            toast(app, app.getString(R.string.launcher_apps_failed));
        }
    }

    private static void stageOne(File inbox, byte[] stub, AppEntry entry) throws IOException {
        File finalDir = new File(inbox, InstallJobs.newId());
        File partDir = new File(finalDir.getPath() + ".part");
        String dirName = sanitizeDirName(entry.pkg) + ".app";
        File appDir = new File(new File(partDir, "Payload"), dirName);
        try {
            if (!appDir.mkdirs()) throw new IOException("Cannot create " + appDir);
            writeBytes(new File(appDir, "AndroidBridge"), stub);
            writeBytes(new File(appDir, "Info.plist"),
                    buildInfoPlist(entry).getBytes(StandardCharsets.UTF_8));
            Bitmap icon180 = renderIcon(entry.icon, 180, entry.isSettings ? 0xFF1C1C1E : Color.WHITE);
            writePng(new File(appDir, "AppIcon60x60@3x.png"), icon180);
            Bitmap icon152 = Bitmap.createScaledBitmap(icon180, 152, 152, true);
            writePng(new File(appDir, "AppIcon76x76@2x.png"), icon152);
            icon152.recycle();
            Bitmap icon120 = Bitmap.createScaledBitmap(icon180, 120, 120, true);
            writePng(new File(appDir, "AppIcon60x60@2x.png"), icon120);
            icon120.recycle();
            icon180.recycle();
            if (!partDir.renameTo(finalDir)) throw new IOException("Cannot publish " + finalDir);
        } catch (IOException | RuntimeException e) {
            InstallJobs.deletePart(partDir);
            throw e;
        }
    }

    /** Full-bleed opaque square icon so iOS applies its own squircle mask cleanly without dark corners. */
    private static Bitmap renderIcon(Drawable drawable, int size, int defaultBg) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        if (drawable == null) {
            canvas.drawColor(defaultBg);
            return bmp;
        }
        if (Build.VERSION.SDK_INT >= 26 && drawable instanceof AdaptiveIconDrawable) {
            canvas.drawColor(defaultBg);
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
            // Adaptive icons use a 108dp canvas with a 72dp safe zone (1.5x).
            // Expanding bounds by size/4 on every side fills the full square edge-to-edge.
            int bleed = size / 4;
            Drawable bg = adaptive.getBackground();
            if (bg != null) {
                bg.setBounds(-bleed, -bleed, size + bleed, size + bleed);
                bg.draw(canvas);
            }
            Drawable fg = adaptive.getForeground();
            if (fg != null) {
                fg.setBounds(-bleed, -bleed, size + bleed, size + bleed);
                fg.draw(canvas);
            }
            return bmp;
        }

        // Legacy non-adaptive icon: render transparently first to detect full-bleed square bitmaps
        // vs transparent shapes (so light glyphs get a dark backing and opaque icons keep full bleed).
        Bitmap probe = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas probeCanvas = new Canvas(probe);
        drawable.setBounds(0, 0, size, size);
        drawable.draw(probeCanvas);
        boolean opaqueCorners = Color.alpha(probe.getPixel(4, 4)) > 235
                && Color.alpha(probe.getPixel(size - 5, 4)) > 235
                && Color.alpha(probe.getPixel(4, size - 5)) > 235
                && Color.alpha(probe.getPixel(size - 5, size - 5)) > 235;
        if (opaqueCorners) {
            canvas.drawBitmap(probe, 0, 0, null);
            probe.recycle();
            return bmp;
        }
        int bg = pickContrastBackground(probe, defaultBg);
        probe.recycle();
        canvas.drawColor(bg);
        int inset = size / 12;
        drawable.setBounds(inset, inset, size - inset, size - inset);
        drawable.draw(canvas);
        return bmp;
    }

    private static int pickContrastBackground(Bitmap bmp, int fallback) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        long lumSum = 0;
        int count = 0;
        for (int y = h / 8; y < h * 7 / 8; y += 8) {
            for (int x = w / 8; x < w * 7 / 8; x += 8) {
                int p = bmp.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                lumSum += (299L * Color.red(p) + 587L * Color.green(p) + 114L * Color.blue(p)) / 1000L;
                count++;
            }
        }
        if (count == 0) return fallback;
        long avgLum = lumSum / count;
        return avgLum > 215 ? 0xFF1C1C1E : fallback;
    }

    private static String sanitizeDirName(String pkg) {
        StringBuilder sb = new StringBuilder("AB_");
        for (int i = 0; i < pkg.length() && sb.length() < 96; i++) {
            char c = pkg.charAt(i);
            sb.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') ? c : '_');
        }
        return sb.toString();
    }

    private static String buildInfoPlist(AppEntry entry) {
        String name = xmlEscape(entry.label);
        String pkg = xmlEscape(entry.pkg);
        String bundleId = xmlEscape(BUNDLE_PREFIX + entry.pkg);
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                + "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n"
                + "<dict>\n"
                + "\t<key>CFBundleDisplayName</key>\n"
                + "\t<string>" + name + "</string>\n"
                + "\t<key>CFBundleExecutable</key>\n"
                + "\t<string>AndroidBridge</string>\n"
                + "\t<key>CFBundleIconFiles</key>\n"
                + "\t<array>\n"
                + "\t\t<string>AppIcon60x60@3x.png</string>\n"
                + "\t\t<string>AppIcon60x60@2x.png</string>\n"
                + "\t\t<string>AppIcon76x76@2x.png</string>\n"
                + "\t</array>\n"
                + "\t<key>CFBundleIcons</key>\n"
                + "\t<dict>\n"
                + "\t\t<key>CFBundlePrimaryIcon</key>\n"
                + "\t\t<dict>\n"
                + "\t\t\t<key>CFBundleIconFiles</key>\n"
                + "\t\t\t<array>\n"
                + "\t\t\t\t<string>AppIcon60x60</string>\n"
                + "\t\t\t</array>\n"
                + "\t\t</dict>\n"
                + "\t</dict>\n"
                + "\t<key>CFBundleIcons~ipad</key>\n"
                + "\t<dict>\n"
                + "\t\t<key>CFBundlePrimaryIcon</key>\n"
                + "\t\t<dict>\n"
                + "\t\t\t<key>CFBundleIconFiles</key>\n"
                + "\t\t\t<array>\n"
                + "\t\t\t\t<string>AppIcon76x76</string>\n"
                + "\t\t\t\t<string>AppIcon60x60</string>\n"
                + "\t\t\t</array>\n"
                + "\t\t</dict>\n"
                + "\t</dict>\n"
                + "\t<key>CFBundleIdentifier</key>\n"
                + "\t<string>" + bundleId + "</string>\n"
                + "\t<key>CFBundleInfoDictionaryVersion</key>\n"
                + "\t<string>6.0</string>\n"
                + "\t<key>CFBundleName</key>\n"
                + "\t<string>" + name + "</string>\n"
                + "\t<key>CFBundlePackageType</key>\n"
                + "\t<string>APPL</string>\n"
                + "\t<key>CFBundleShortVersionString</key>\n"
                + "\t<string>2.0</string>\n"
                + "\t<key>CFBundleSupportedPlatforms</key>\n"
                + "\t<array>\n"
                + "\t\t<string>iPhoneOS</string>\n"
                + "\t</array>\n"
                + "\t<key>CFBundleVersion</key>\n"
                + "\t<string>" + BRIDGE_VERSION + "</string>\n"
                + "\t<key>IDroidAndroidPackage</key>\n"
                + "\t<string>" + pkg + "</string>\n"
                + "\t<key>IDroidBridgeVersion</key>\n"
                + "\t<integer>" + BRIDGE_VERSION + "</integer>\n"
                + "\t<key>LSRequiresIPhoneOS</key>\n"
                + "\t<true/>\n"
                + "\t<key>MinimumOSVersion</key>\n"
                + "\t<string>15.0</string>\n"
                + "\t<key>UIApplicationSceneManifest</key>\n"
                + "\t<dict>\n"
                + "\t\t<key>UIApplicationSupportsMultipleScenes</key>\n"
                + "\t\t<false/>\n"
                + "\t\t<key>UISceneConfigurations</key>\n"
                + "\t\t<dict>\n"
                + "\t\t\t<key>UIWindowSceneSessionRoleApplication</key>\n"
                + "\t\t\t<array>\n"
                + "\t\t\t\t<dict>\n"
                + "\t\t\t\t\t<key>UISceneConfigurationName</key>\n"
                + "\t\t\t\t\t<string>Default Configuration</string>\n"
                + "\t\t\t\t\t<key>UISceneDelegateClassName</key>\n"
                + "\t\t\t\t\t<string>AndroidBridgeSceneDelegate</string>\n"
                + "\t\t\t\t</dict>\n"
                + "\t\t\t</array>\n"
                + "\t\t</dict>\n"
                + "\t</dict>\n"
                + "\t<key>UIDeviceFamily</key>\n"
                + "\t<array>\n"
                + "\t\t<integer>1</integer>\n"
                + "\t\t<integer>2</integer>\n"
                + "\t</array>\n"
                + "\t<key>UILaunchScreen</key>\n"
                + "\t<dict/>\n"
                + "</dict>\n"
                + "</plist>\n";
    }

    private static String xmlEscape(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&apos;"); break;
                default:
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') out.append(c);
                    break;
            }
        }
        return out.toString();
    }

    private static String xmlUnescape(String s) {
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
    }

    private static String readUtf8Small(File f) {
        if (f.length() > 65536) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static Set<String> installedPackages(Context c) {
        SharedPreferences prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> set = prefs.getStringSet(KEY_INSTALLED, null);
        return set == null ? Collections.emptySet() : new HashSet<>(set);
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    private static void writePng(File f, Bitmap bmp) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
                throw new IOException("Cannot encode PNG " + f);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void toast(Context c, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, text, Toast.LENGTH_LONG).show());
    }
}
