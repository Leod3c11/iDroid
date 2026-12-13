// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * In-launcher customization menu (glass style, grid columns, app labels, top Home widgets,
 * native Android widgets, wallpaper picker, default Home settings, and hidden apps).
 */
final class LauncherSettingsDialog {
    interface Callbacks {
        void onSettingsChanged();
        void onPickAndroidWidget();
    }

    private LauncherSettingsDialog() { }

    static void show(Activity a, AppCatalog catalog, Callbacks cb) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        String styleName = catalog.glassStyle() == GlassTheme.STYLE_DARK
                ? a.getString(R.string.settings_style_dark)
                : catalog.glassStyle() == GlassTheme.STYLE_LIGHT
                ? a.getString(R.string.settings_style_light)
                : a.getString(R.string.settings_style_auto);
        labels.add(a.getString(R.string.settings_glass_style) + ": " + styleName);
        actions.add(() -> chooseStyle(a, catalog, cb));

        String gridName = catalog.gridColumns() == 5
                ? a.getString(R.string.settings_grid_5)
                : a.getString(R.string.settings_grid_4);
        labels.add(a.getString(R.string.settings_grid) + ": " + gridName);
        actions.add(() -> {
            catalog.setGridColumns(catalog.gridColumns() == 4 ? 5 : 4);
            cb.onSettingsChanged();
        });

        labels.add(a.getString(R.string.settings_labels) + ": " + (catalog.showLabels() ? "ON" : "OFF"));
        actions.add(() -> {
            catalog.setShowLabels(!catalog.showLabels());
            cb.onSettingsChanged();
        });

        String widgetName = catalog.homeWidgetPreset() == AppCatalog.WIDGET_PRESET_CALENDAR_BATTERY
                ? a.getString(R.string.settings_home_widgets_cal)
                : catalog.homeWidgetPreset() == AppCatalog.WIDGET_PRESET_NONE
                ? a.getString(R.string.settings_home_widgets_off)
                : a.getString(R.string.settings_home_widgets_on);
        labels.add(a.getString(R.string.settings_home_widgets) + ": " + widgetName);
        actions.add(() -> chooseHomeWidgets(a, catalog, cb));

        labels.add("+ " + a.getString(R.string.widget_add_android));
        actions.add(cb::onPickAndroidWidget);

        labels.add(a.getString(R.string.settings_wallpaper));
        actions.add(() -> {
            try {
                a.startActivity(Intent.createChooser(
                        new Intent(Intent.ACTION_SET_WALLPAPER), a.getString(R.string.settings_wallpaper)));
            } catch (ActivityNotFoundException ignored) { }
        });

        boolean isDefault = isDefaultHome(a);
        labels.add(a.getString(isDefault ? R.string.settings_default_home_active : R.string.settings_default_home));
        actions.add(() -> openHomeSettings(a));

        int hidden = catalog.hiddenCount();
        if (hidden > 0) {
            labels.add(a.getString(R.string.settings_reset_hidden, hidden));
            actions.add(() -> {
                catalog.restoreAllHidden();
                cb.onSettingsChanged();
            });
        }

        new AlertDialog.Builder(a)
                .setTitle(R.string.settings_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(R.string.done, null)
                .show();
    }

    private static void chooseStyle(Activity a, AppCatalog catalog, Callbacks cb) {
        String[] choices = new String[] {
                a.getString(R.string.settings_style_auto),
                a.getString(R.string.settings_style_dark),
                a.getString(R.string.settings_style_light),
        };
        new AlertDialog.Builder(a)
                .setTitle(R.string.settings_glass_style)
                .setSingleChoiceItems(choices, catalog.glassStyle(), (d, which) -> {
                    catalog.setGlassStyle(which);
                    d.dismiss();
                    cb.onSettingsChanged();
                })
                .show();
    }

    private static void chooseHomeWidgets(Activity a, AppCatalog catalog, Callbacks cb) {
        String[] choices = new String[] {
                a.getString(R.string.settings_home_widgets_on),
                a.getString(R.string.settings_home_widgets_cal),
                a.getString(R.string.settings_home_widgets_off),
        };
        new AlertDialog.Builder(a)
                .setTitle(R.string.settings_home_widgets)
                .setSingleChoiceItems(choices, catalog.homeWidgetPreset(), (d, which) -> {
                    catalog.setHomeWidgetPreset(which);
                    d.dismiss();
                    cb.onSettingsChanged();
                })
                .show();
    }

    static boolean isDefaultHome(Activity a) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo info = a.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return info != null && info.activityInfo != null
                && a.getPackageName().equals(info.activityInfo.packageName);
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
