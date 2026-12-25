// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Preferences for the multi-OS Hub ({@link OsHubActivity}): whether tapping the app icon opens
 * the tabbed Hub or jumps straight into the last used OS, which tab was open last, and which
 * system (Apple device or VM profile) was launched last.
 */
final class OsHubPrefs {
    static final String EXTRA_SKIP_HUB = "dev.idroid.panel.SKIP_HUB";

    private static final String PREFS = "os_hub";
    private static final String KEY_AUTO_BOOT = "auto_boot_last";
    private static final String KEY_LAST_TAB = "last_tab";
    private static final String KEY_LAST_KIND = "last_kind";
    private static final String KEY_LAST_ID = "last_id";

    static final String KIND_APPLE = "apple";
    static final String KIND_VM = "vm";

    static final int TAB_APPLE = 0;
    static final int TAB_ANDROID = 1;
    static final int TAB_OTHER = 2;

    private OsHubPrefs() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean autoBootLast(Context c) {
        return prefs(c).getBoolean(KEY_AUTO_BOOT, false);
    }

    static void setAutoBootLast(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_AUTO_BOOT, enabled).apply();
    }

    static int lastTab(Context c) {
        int t = prefs(c).getInt(KEY_LAST_TAB, TAB_APPLE);
        return (t >= TAB_APPLE && t <= TAB_OTHER) ? t : TAB_APPLE;
    }

    static void setLastTab(Context c, int tab) {
        prefs(c).edit().putInt(KEY_LAST_TAB, tab).apply();
    }

    static String lastKind(Context c) {
        return prefs(c).getString(KEY_LAST_KIND, KIND_APPLE);
    }

    static String lastId(Context c) {
        return prefs(c).getString(KEY_LAST_ID, null);
    }

    static void recordAppleLaunch(Context c, Device device) {
        prefs(c).edit()
                .putString(KEY_LAST_KIND, KIND_APPLE)
                .putString(KEY_LAST_ID, device.model)
                .putInt(KEY_LAST_TAB, TAB_APPLE)
                .apply();
    }

    static void recordVmLaunch(Context c, VmProfile profile) {
        int tab = profile.category == VmProfile.Category.ANDROID_ROM ? TAB_ANDROID : TAB_OTHER;
        prefs(c).edit()
                .putString(KEY_LAST_KIND, KIND_VM)
                .putString(KEY_LAST_ID, profile.id)
                .putInt(KEY_LAST_TAB, tab)
                .apply();
    }

    /**
     * Whether {@link MainActivity} should route a fresh launcher start to {@link OsHubActivity}
     * (or to the last launched VM when auto-boot is enabled). Intents targeting a specific guest
     * action (Home launcher, IPA install, quick actions, or explicit Hub skip) bypass routing.
     */
    static boolean isPlainLauncherIntent(Intent intent) {
        if (intent == null) return true;
        if (intent.getBooleanExtra(EXTRA_SKIP_HUB, false)) return false;
        if (intent.hasCategory(Intent.CATEGORY_HOME)) return false;
        String action = intent.getAction();
        if (GuestQuickActions.ACTION.equals(action) || MainActivity.ACTION_MAC_RESTARTED.equals(action)) return false;
        if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SEND.equals(action)) return false;
        if (intent.getData() != null) return false;
        return action == null || Intent.ACTION_MAIN.equals(action);
    }
}
