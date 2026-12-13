// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Last workspace page: categorized Liquid Glass App Library with 2×2 folder cards
 * (direct-launch icons + expandable category view) and quick access to Search & Settings.
 */
final class AppLibraryPage {
    interface Callbacks {
        void onLaunchApp(AppCatalog.AppItem item);
        void onLongPressApp(AppCatalog.AppItem item, View anchor);
        void onOpenSearch();
        void onOpenSettings();
    }

    private AppLibraryPage() { }

    static View build(Context c, GlassTheme theme, AppCatalog catalog, int topInset, int bottomInset,
                      Callbacks cb) {
        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(18);
        body.setPadding(side, topInset + theme.dp(14), side, bottomInset + theme.dp(24));

        // Top search bar + settings button row.
        LinearLayout topBar = new LinearLayout(c);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView searchPill = new TextView(c);
        searchPill.setText("🔍  " + c.getString(R.string.library_title));
        searchPill.setTextSize(15);
        searchPill.setTextColor(theme.textSecondary);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setPadding(theme.dp(16), 0, theme.dp(16), 0);
        searchPill.setBackground(theme.pillDrawable());
        GlassTheme.attachSpringFeedback(searchPill);
        searchPill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            cb.onOpenSearch();
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, theme.dp(44), 1);
        topBar.addView(searchPill, slp);

        TextView gear = new TextView(c);
        gear.setText("⚙");
        gear.setTextSize(20);
        gear.setTextColor(theme.textPrimary);
        gear.setGravity(Gravity.CENTER);
        gear.setBackground(theme.pillDrawable());
        GlassTheme.attachSpringFeedback(gear);
        gear.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            cb.onOpenSettings();
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(theme.dp(44), theme.dp(44));
        glp.leftMargin = theme.dp(10);
        topBar.addView(gear, glp);
        body.addView(topBar);

        // Build non-empty categories into a 2-column grid of glass folder cards.
        Map<AppCatalog.Category, List<AppCatalog.AppItem>> map = catalog.byCategory();
        List<AppCatalog.Category> active = new ArrayList<>();
        for (Map.Entry<AppCatalog.Category, List<AppCatalog.AppItem>> e : map.entrySet()) {
            if (!e.getValue().isEmpty()) active.add(e.getKey());
        }

        PackageManager pm = c.getPackageManager();
        for (int i = 0; i < active.size(); i += 2) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(18);

            AppCatalog.Category leftCat = active.get(i);
            row.addView(buildCategoryCard(c, pm, theme, leftCat, map.get(leftCat), cb),
                    cardColumnParams(theme, 0));

            if (i + 1 < active.size()) {
                AppCatalog.Category rightCat = active.get(i + 1);
                row.addView(buildCategoryCard(c, pm, theme, rightCat, map.get(rightCat), cb),
                        cardColumnParams(theme, theme.dp(14)));
            } else {
                View spacer = new View(c);
                row.addView(spacer, cardColumnParams(theme, theme.dp(14)));
            }
            body.addView(row, rlp);
        }

        scroll.addView(body);
        return scroll;
    }

    private static LinearLayout.LayoutParams cardColumnParams(GlassTheme theme, int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private static View buildCategoryCard(Context c, PackageManager pm, GlassTheme theme,
                                          AppCatalog.Category cat, List<AppCatalog.AppItem> items,
                                          Callbacks cb) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.cardDrawable(28));
        int pad = theme.dp(12);
        card.setPadding(pad, pad, pad, pad);

        int iconSize = theme.dp(56);
        int gap = theme.dp(10);

        LinearLayout topRow = new LinearLayout(c);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER);
        topRow.addView(slotView(c, pm, theme, items.size() > 0 ? items.get(0) : null, iconSize, cb));
        View slot1 = slotView(c, pm, theme, items.size() > 1 ? items.get(1) : null, iconSize, cb);
        LinearLayout.LayoutParams s1lp = new LinearLayout.LayoutParams(iconSize, iconSize);
        s1lp.leftMargin = gap;
        topRow.addView(slot1, s1lp);
        card.addView(topRow);

        LinearLayout botRow = new LinearLayout(c);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        botRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brlp.topMargin = gap;
        botRow.addView(slotView(c, pm, theme, items.size() > 2 ? items.get(2) : null, iconSize, cb));

        View fourth;
        if (items.size() == 4) {
            fourth = slotView(c, pm, theme, items.get(3), iconSize, cb);
        } else if (items.size() > 4) {
            fourth = buildMiniCluster(c, pm, theme, items.subList(3, Math.min(items.size(), 7)),
                    iconSize, () -> showCategoryModal(c, pm, theme, cat, items, cb));
        } else {
            fourth = new View(c);
        }
        LinearLayout.LayoutParams f4lp = new LinearLayout.LayoutParams(iconSize, iconSize);
        f4lp.leftMargin = gap;
        botRow.addView(fourth, f4lp);
        card.addView(botRow, brlp);

        card.setOnClickListener(v -> showCategoryModal(c, pm, theme, cat, items, cb));
        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView name = new TextView(c);
        name.setText(cat.labelRes);
        name.setTextSize(13);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(0xF0FFFFFF);
        name.setShadowLayer(4f, 0f, 1.5f, 0x80000000);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = theme.dp(7);
        wrap.addView(name, nlp);

        return wrap;
    }

    private static View slotView(Context c, PackageManager pm, GlassTheme theme,
                                 AppCatalog.AppItem item, int sizePx, Callbacks cb) {
        ImageView iv = new ImageView(c);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        if (item != null) {
            iv.setImageBitmap(theme.renderSquircleIcon(item.id(), item.loadDrawable(pm), sizePx));
            GlassTheme.attachSpringFeedback(iv);
            iv.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                cb.onLaunchApp(item);
            });
            iv.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                cb.onLongPressApp(item, v);
                return true;
            });
        }
        return iv;
    }

    private static View buildMiniCluster(Context c, PackageManager pm, GlassTheme theme,
                                         List<AppCatalog.AppItem> sub, int sizePx, Runnable onOpen) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        int mini = (sizePx - theme.dp(6)) / 2;
        int gap = theme.dp(4);
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (r == 1) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = gap;
                row.setLayoutParams(lp);
            }
            for (int col = 0; col < 2; col++) {
                int idx = r * 2 + col;
                ImageView iv = new ImageView(c);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(mini, mini);
                if (col == 1) lp.leftMargin = gap;
                if (idx < sub.size()) {
                    AppCatalog.AppItem item = sub.get(idx);
                    iv.setImageBitmap(theme.renderSquircleIcon(item.id(), item.loadDrawable(pm), mini));
                }
                row.addView(iv, lp);
            }
            box.addView(row);
        }
        GlassTheme.attachSpringFeedback(box);
        box.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            onOpen.run();
        });
        return box;
    }

    private static void showCategoryModal(Context c, PackageManager pm, GlassTheme theme,
                                          AppCatalog.Category cat, List<AppCatalog.AppItem> items,
                                          Callbacks cb) {
        ScrollView scroll = new ScrollView(c);
        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        int pad = theme.dp(16);
        grid.setPadding(pad, pad, pad, pad);

        int iconSize = theme.dp(56);
        final AlertDialog[] dialogRef = new AlertDialog[1];
        for (int i = 0; i < items.size(); i += 4) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = theme.dp(14);
            for (int col = 0; col < 4; col++) {
                int idx = i + col;
                if (idx < items.size()) {
                    AppCatalog.AppItem item = items.get(idx);
                    LinearLayout cell = new LinearLayout(c);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    ImageView iv = new ImageView(c);
                    iv.setImageBitmap(theme.renderSquircleIcon(item.id(), item.loadDrawable(pm), iconSize));
                    cell.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

                    TextView lbl = new TextView(c);
                    lbl.setText(item.label);
                    lbl.setTextSize(11);
                    lbl.setSingleLine(true);
                    lbl.setEllipsize(TextUtils.TruncateAt.END);
                    lbl.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    llp.topMargin = theme.dp(5);
                    cell.addView(lbl, llp);

                    GlassTheme.attachSpringFeedback(cell);
                    cell.setOnClickListener(v -> {
                        if (dialogRef[0] != null) dialogRef[0].dismiss();
                        cb.onLaunchApp(item);
                    });
                    cell.setOnLongClickListener(v -> {
                        if (dialogRef[0] != null) dialogRef[0].dismiss();
                        cb.onLongPressApp(item, v);
                        return true;
                    });
                    row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                } else {
                    row.addView(new View(c), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
            }
            grid.addView(row, rlp);
        }
        scroll.addView(grid);
        dialogRef[0] = new AlertDialog.Builder(c)
                .setTitle(cat.labelRes)
                .setView(scroll)
                .setPositiveButton(R.string.done, null)
                .show();
    }
}
