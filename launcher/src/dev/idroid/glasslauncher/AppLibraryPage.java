// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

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
 * Categorized Liquid Glass App Library page matching the reference geometry:
 * full-width frosted search pill ("App Library"), 2-column square frosted glass folder
 * cards with crisp specular rims, 3 direct-launch squircles + 2×2 mini cluster, and
 * centered white category captions underneath.
 */
final class AppLibraryPage {
    interface Callbacks {
        void onLaunchApp(AppCatalog.AppItem item);
        void onLongPressApp(AppCatalog.AppItem item, View anchor);
        void onOpenSearch();
        void onOpenCategory(AppCatalog.Category cat, List<AppCatalog.AppItem> items);
    }

    private AppLibraryPage() { }

    static View build(Context c, GlassTheme theme, AppCatalog catalog, int topInset, int bottomInset,
                      Callbacks cb) {
        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(20);
        body.setPadding(side, topInset + theme.dp(14), side, bottomInset + theme.dp(28));

        // Full-width centered frosted search pill matching reference screenshot 3 (vector search glyph).
        LinearLayout searchPill = new LinearLayout(c);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER);
        searchPill.setBackground(theme.pillDrawable(searchPill));
        ImageView mag = new ImageView(c);
        int magPx = theme.dp(17);
        mag.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.SEARCH, 0xCCFFFFFF, magPx));
        searchPill.addView(mag, new LinearLayout.LayoutParams(magPx, magPx));
        TextView searchLabel = new TextView(c);
        searchLabel.setText(R.string.library_title);
        searchLabel.setTextSize(17);
        searchLabel.setTextColor(0xD8FFFFFF);
        LinearLayout.LayoutParams sllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sllp.leftMargin = theme.dp(8);
        searchPill.addView(searchLabel, sllp);
        GlassTheme.attachSpringFeedback(searchPill);
        searchPill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            cb.onOpenSearch();
        });
        body.addView(searchPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(46)));

        Map<AppCatalog.Category, List<AppCatalog.AppItem>> map = catalog.byCategory();
        List<AppCatalog.Category> active = new ArrayList<>();
        for (Map.Entry<AppCatalog.Category, List<AppCatalog.AppItem>> e : map.entrySet()) {
            if (!e.getValue().isEmpty()) active.add(e.getKey());
        }

        int colGap = theme.dp(18);
        int cardSide = Math.max(theme.dp(140), (theme.screenW - side * 2 - colGap) / 2);

        PackageManager pm = c.getPackageManager();
        for (int i = 0; i < active.size(); i += 2) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = theme.dp(i == 0 ? 22 : 18);

            AppCatalog.Category leftCat = active.get(i);
            row.addView(buildCategoryCard(c, pm, theme, cardSide, leftCat, map.get(leftCat), cb),
                    colParams(0));

            if (i + 1 < active.size()) {
                AppCatalog.Category rightCat = active.get(i + 1);
                row.addView(buildCategoryCard(c, pm, theme, cardSide, rightCat, map.get(rightCat), cb),
                        colParams(colGap));
            } else {
                row.addView(new View(c), colParams(colGap));
            }
            body.addView(row, rlp);
        }

        scroll.addView(body);
        return scroll;
    }

    private static LinearLayout.LayoutParams colParams(int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private static View buildCategoryCard(Context c, PackageManager pm, GlassTheme theme, int cardSide,
                                          AppCatalog.Category cat, List<AppCatalog.AppItem> items,
                                          Callbacks cb) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackground(theme.cardDrawable(card, 30));
        int pad = Math.round(cardSide * 0.085f);
        card.setPadding(pad, pad, pad, pad);

        int gap = Math.round(cardSide * 0.065f);
        int iconSize = (cardSide - pad * 2 - gap) / 2;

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
                    iconSize, () -> cb.onOpenCategory(cat, items));
        } else {
            fourth = new View(c);
        }
        LinearLayout.LayoutParams f4lp = new LinearLayout.LayoutParams(iconSize, iconSize);
        f4lp.leftMargin = gap;
        botRow.addView(fourth, f4lp);
        card.addView(botRow, brlp);

        card.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            cb.onOpenCategory(cat, items);
        });
        wrap.addView(card, new LinearLayout.LayoutParams(cardSide, cardSide));

        TextView name = new TextView(c);
        name.setText(cat.labelRes);
        name.setTextSize(12.5f);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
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
            iv.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), sizePx));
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
        int gap = Math.max(3, sizePx / 12);
        int mini = (sizePx - gap) / 2;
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
                    iv.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), mini));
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
}
