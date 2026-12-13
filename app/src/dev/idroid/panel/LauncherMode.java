// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

/**
 * SpringBoard Launcher mode: turns the phone's iOS guest into a leaner Home launcher by
 * enabling the {@code .HomeLauncher} ({@code CATEGORY_HOME}) activity alias, skipping the
 * guest camera provider and {@code cameracaptured} daemon, and letting Android app shortcuts
 * live directly on the real iOS SpringBoard alongside iOS widgets.
 */
final class LauncherMode {
    private static final String PREF = "launcher_mode";
    private static final String ALIAS = ".HomeLauncher";

    private LauncherMode() { }

    static boolean isEnabled(Context c) {
        return Device.current(c) == Device.PHONE
                && c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(PREF, false);
    }

    static void setEnabled(Context c, boolean enabled) {
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putBoolean(PREF, enabled).apply();
        PackageManager pm = c.getPackageManager();
        ComponentName alias = new ComponentName(c.getPackageName(), c.getPackageName() + ALIAS);
        int state = enabled
                ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        pm.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP);
    }

    static boolean isDefaultHome(Context c) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo info = c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return info != null && info.activityInfo != null
                && c.getPackageName().equals(info.activityInfo.packageName);
    }

    static void openHomeSettings(Activity a) {
        Intent[] candidates = new Intent[] {
                new Intent(Settings.ACTION_HOME_SETTINGS),
                new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS),
        };
        for (Intent i : candidates) {
            try {
                a.startActivity(i);
                return;
            } catch (ActivityNotFoundException ignored) { }
        }
    }
}
