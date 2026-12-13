// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

/**
 * Pure Liquid Glass interactive overlays & spring morph transitions (zero stock AlertDialogs):
 * - In-place lifted Context Menu anchored to the exact pressed icon coordinates
 * - Folder / Category overlay with spring zoom-morph directly from the folder icon's screen rect
 * - Live Home Customize bottom sheet (Default / Dark / Clear Glass / Tinted + Hue Swatches +
 *   Small/Large labels + live Liquid Wallpaper strip)
 * - Frosted Glass input & confirmation sheets
 */
final class GlassOverlays {
    static final class Action {
        final String label;
        final GlassGlyphs.Glyph glyph;
        final boolean destructive;
        final Runnable run;

        Action(String label, GlassGlyphs.Glyph glyph, boolean destructive, Runnable run) {
            this.label = label;
            this.glyph = glyph;
            this.destructive = destructive;
            this.run = run;
        }
    }

    private GlassOverlays() { }

    /**
     * In-place lifted Context Menu: displays the pressed icon right at its true screen position
     * with a soft spring lift while unfurling the Liquid Glass menu directly below or above it.
     */
    static View buildContextMenu(Context c, GlassTheme theme, AppCatalog.AppItem item,
                                 Rect anchorRect, List<Action> actions, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setBackgroundColor(theme.scrimColor);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        int menuW = theme.dp(256);
        int estMenuH = actions.size() * theme.dp(49) + theme.dp(12);
        int iconSize = anchorRect != null && anchorRect.width() > 0 ? anchorRect.width() : theme.dp(64);

        boolean hasAnchor = anchorRect != null && anchorRect.width() > 0;
        int ax = hasAnchor ? anchorRect.left : (theme.screenW - iconSize) / 2;
        int ay = hasAnchor ? anchorRect.top : (theme.screenH - estMenuH - iconSize) / 2;

        // Lifted highlighted icon right at its original Home/Dock location.
        ImageView liftedIcon = new ImageView(c);
        liftedIcon.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(c.getPackageManager()), iconSize));
        if (theme.iconStyle == GlassIconPack.ICON_STYLE_CLEAR_GLASS) {
            liftedIcon.setBackground(theme.clearIconPlate(liftedIcon, iconSize * 0.225f / (theme.dpf(1f))));
        }
        liftedIcon.setElevation(theme.dpf(12));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(iconSize, iconSize);
        ilp.leftMargin = ax;
        ilp.topMargin = ay;
        overlay.addView(liftedIcon, ilp);

        liftedIcon.setScaleX(1f);
        liftedIcon.setScaleY(1f);
        liftedIcon.animate().scaleX(1.12f).scaleY(1.12f).setDuration(220)
                .setInterpolator(new OvershootInterpolator(1.6f)).start();

        // Frosted glass action sheet placed cleanly below (or above if near Dock).
        LinearLayout menu = new LinearLayout(c);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(theme.modalDrawable(menu, 20));
        menu.setClickable(true);

        int glyphPx = theme.dp(18);
        for (int i = 0; i < actions.size(); i++) {
            final Action act = actions.get(i);
            if (i > 0) {
                View div = new View(c);
                div.setBackgroundColor(theme.dark ? 0x24FFFFFF : 0x1E000000);
                menu.addView(div, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f))));
            }
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(theme.dp(17), theme.dp(13), theme.dp(15), theme.dp(13));

            TextView lbl = new TextView(c);
            lbl.setText(act.label);
            lbl.setTextSize(15.5f);
            lbl.setTextColor(act.destructive ? theme.accentCoral : theme.textPrimary);
            row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            ImageView gv = new ImageView(c);
            gv.setImageDrawable(GlassGlyphs.icon(act.glyph,
                    act.destructive ? theme.accentCoral : theme.textSecondary, glyphPx));
            row.addView(gv, new LinearLayout.LayoutParams(glyphPx, glyphPx));

            row.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                onDismiss.run();
                act.run.run();
            });
            menu.addView(row);
        }

        int margin = theme.dp(16);
        int menuLeft = Math.max(margin, Math.min(theme.screenW - menuW - margin, ax + iconSize / 2 - menuW / 2));
        boolean placeAbove = (ay + iconSize + theme.dp(16) + estMenuH) > (theme.screenH - theme.dp(40));
        int menuTop = placeAbove
                ? Math.max(theme.dp(56), ay - estMenuH - theme.dp(14))
                : ay + iconSize + theme.dp(14);

        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(menuW, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.leftMargin = menuLeft;
        mlp.topMargin = menuTop;
        overlay.addView(menu, mlp);

        menu.setPivotX(Math.max(0, Math.min(menuW, (ax + iconSize / 2f) - menuLeft)));
        menu.setPivotY(placeAbove ? estMenuH : 0f);
        menu.setScaleX(0.78f);
        menu.setScaleY(0.78f);
        menu.setAlpha(0f);
        menu.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220)
                .setInterpolator(new OvershootInterpolator(1.35f)).start();

        return overlay;
    }

    /**
     * Zoom-morph Liquid Glass Folder / App Library Category overlay: springs directly out of
     * {@code originRect} into the centered frosted glass container.
     */
    static View buildFolderOverlay(Context c, GlassTheme theme, String titleText,
                                   List<AppCatalog.AppItem> items, boolean editableTitle,
                                   Rect originRect, AppLibraryPage.Callbacks cb,
                                   Consumer<String> onRename, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setBackgroundColor(theme.scrimColor);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setPadding(theme.dp(24), theme.dp(40), theme.dp(24), theme.dp(40));

        TextView title = new TextView(c);
        title.setText(titleText);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xF8FFFFFF);
        title.setShadowLayer(8f, 0f, 2f, 0x80000000);
        title.setGravity(Gravity.CENTER);
        if (editableTitle && onRename != null) {
            title.setOnClickListener(v -> {
                View prompt = buildTextPromptSheet(c, theme, c.getString(R.string.folder_rename),
                        titleText, "", false, next -> {
                            if (!next.trim().isEmpty()) {
                                title.setText(next.trim());
                                onRename.accept(next.trim());
                            }
                        }, () -> {
                            View p = overlay.findViewWithTag("nested_prompt");
                            if (p != null) overlay.removeView(p);
                        });
                prompt.setTag("nested_prompt");
                overlay.addView(prompt, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            });
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = theme.dp(20);
        wrap.addView(title, tlp);

        int cols = editableTitle ? 3 : 4;
        int cardW = Math.min(theme.screenW - theme.dp(44), theme.dp(editableTitle ? 320 : 348));
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.modalDrawable(card, 36));
        card.setClickable(true);
        int pad = theme.dp(20);
        card.setPadding(pad, pad, pad, pad);

        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);

        PackageManager pm = c.getPackageManager();
        int iconSize = theme.dp(editableTitle ? 64 : 58);
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = theme.dp(16);
            for (int col = 0; col < cols; col++) {
                int idx = i + col;
                if (idx < items.size()) {
                    AppCatalog.AppItem item = items.get(idx);
                    LinearLayout cell = new LinearLayout(c);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    cell.setPadding(theme.dp(3), 0, theme.dp(3), 0);

                    ImageView iv = new ImageView(c);
                    theme.bindIconView(iv, item, item.loadDrawable(pm), iconSize);
                    cell.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

                    TextView lbl = new TextView(c);
                    lbl.setText(item.label);
                    lbl.setTextSize(11.8f);
                    lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    lbl.setTextColor(theme.textPrimary);
                    lbl.setSingleLine(true);
                    lbl.setEllipsize(TextUtils.TruncateAt.END);
                    lbl.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    llp.topMargin = theme.dp(6);
                    cell.addView(lbl, llp);

                    GlassTheme.attachSpringFeedback(cell);
                    cell.setOnClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        onDismiss.run();
                        cb.onLaunchApp(item);
                    });
                    cell.setOnLongClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        onDismiss.run();
                        cb.onLongPressApp(item, iv);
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
        int maxH = Math.min(theme.screenH - theme.dp(220), theme.dp(editableTitle ? 336 : 428));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(card, new LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.getLayoutParams().height = items.size() > cols * 3 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT;

        overlay.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Zoom-morph spring entry directly from the tapped folder's screen center!
        if (originRect != null && originRect.width() > 0) {
            float dx = originRect.centerX() - theme.screenW * 0.5f;
            float dy = originRect.centerY() - theme.screenH * 0.5f;
            wrap.setTranslationX(dx * 0.65f);
            wrap.setTranslationY(dy * 0.65f);
            wrap.setScaleX(0.32f);
            wrap.setScaleY(0.32f);
            wrap.setAlpha(0f);
            wrap.animate()
                    .translationX(0f).translationY(0f)
                    .scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(270)
                    .setInterpolator(new OvershootInterpolator(1.1f))
                    .start();
        } else {
            animatePopIn(wrap);
        }
        return overlay;
    }

    /**
     * Live Home Customize bottom sheet: floats cleanly over the bottom third of the live Home
     * Screen so switching Default / Dark / Clear Glass / Tinted, tint color, Small/Large, or
     * Liquid Wallpapers updates the live Home Screen above in real time!
     */
    static View buildCustomizeSheet(Context c, GlassTheme theme, AppCatalog catalog, int bottomInset,
                                    Runnable onLiveChange, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        LinearLayout sheet = new LinearLayout(c);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(theme.modalDrawable(sheet, 32));
        sheet.setClickable(true);
        int pad = theme.dp(18);
        sheet.setPadding(pad, theme.dp(14), pad, bottomInset + theme.dp(16));

        // Subtle drag handle bar.
        View handle = new View(c);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setCornerRadius(theme.dp(4));
        hbg.setColor(0x55FFFFFF);
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(theme.dp(40), theme.dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = theme.dp(14);
        sheet.addView(handle, hlp);

        // Header row: "Customize" + Small/Large toggle + Done pill.
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(c);
        title.setText(R.string.edit_customize);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.textPrimary);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView sizeToggle = new TextView(c);
        boolean labels = catalog.showLabels();
        sizeToggle.setText(labels ? "Aa" : "AA");
        sizeToggle.setTextSize(13.5f);
        sizeToggle.setTypeface(Typeface.DEFAULT_BOLD);
        sizeToggle.setTextColor(labels ? theme.textPrimary : 0xFF0A84FF);
        sizeToggle.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        GradientDrawable stBg = new GradientDrawable();
        stBg.setCornerRadius(theme.dp(99));
        stBg.setColor(labels ? 0x26FFFFFF : 0x330A84FF);
        sizeToggle.setBackground(stBg);
        sizeToggle.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            catalog.setShowLabels(!catalog.showLabels());
            onLiveChange.run();
        });
        head.addView(sizeToggle);

        TextView done = new TextView(c);
        done.setText(R.string.done);
        done.setTextSize(14);
        done.setTypeface(Typeface.DEFAULT_BOLD);
        done.setTextColor(0xFFFFFFFF);
        done.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        GradientDrawable doneBg = new GradientDrawable();
        doneBg.setCornerRadius(theme.dp(99));
        doneBg.setColor(theme.accentBlue);
        done.setBackground(doneBg);
        done.setOnClickListener(v -> onDismiss.run());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = theme.dp(8);
        head.addView(done, dlp);
        sheet.addView(head);

        // 4-option Icon Style segmented row: Default | Dark | Clear Glass | Tinted.
        LinearLayout styleRow = new LinearLayout(c);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = theme.dp(14);

        int curStyle = catalog.iconStyle();
        int[] styleRes = {
                R.string.settings_icon_default,
                R.string.settings_icon_dark,
                R.string.settings_icon_clear,
                R.string.settings_icon_tinted
        };
        for (int i = 0; i < styleRes.length; i++) {
            final int st = i;
            TextView pill = new TextView(c);
            pill.setText(styleRes[i]);
            pill.setTextSize(12.5f);
            pill.setTypeface(st == curStyle ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            pill.setTextColor(st == curStyle ? 0xFFFFFFFF : theme.textSecondary);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setPadding(theme.dp(6), theme.dp(10), theme.dp(6), theme.dp(10));
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(theme.dp(14));
            pbg.setColor(st == curStyle ? 0x42FFFFFF : 0x18FFFFFF);
            if (st == curStyle) pbg.setStroke(theme.dp(1.2f), 0x88FFFFFF);
            pill.setBackground(pbg);
            pill.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                catalog.setIconStyle(st);
                GlassTheme.clearIconCache();
                onLiveChange.run();
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) plp.leftMargin = theme.dp(7);
            styleRow.addView(pill, plp);
        }
        sheet.addView(styleRow, srlp);

        // Tint hue swatches row when Tinted finish is active.
        if (curStyle == GlassIconPack.ICON_STYLE_TINTED) {
            LinearLayout tintRow = new LinearLayout(c);
            tintRow.setOrientation(LinearLayout.HORIZONTAL);
            tintRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.topMargin = theme.dp(12);
            int[] swatches = {0xFF38BDF8, 0xFF818CF8, 0xFFF472B6, 0xFFFB923C, 0xFF34D399, 0xFFE2E8F0};
            int curTint = catalog.iconTint();
            for (int col : swatches) {
                View dot = new View(c);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(col);
                if (col == curTint) gd.setStroke(theme.dp(2.5f), 0xFFFFFFFF);
                dot.setBackground(gd);
                dot.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    catalog.setIconTint(col);
                    GlassTheme.clearIconCache();
                    onLiveChange.run();
                });
                LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(theme.dp(30), theme.dp(30));
                swlp.leftMargin = theme.dp(6);
                swlp.rightMargin = theme.dp(6);
                tintRow.addView(dot, swlp);
            }
            sheet.addView(tintRow, trlp);
        }

        // Compact live Liquid Wallpaper switcher strip.
        HorizontalScrollView wpScroll = new HorizontalScrollView(c);
        wpScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout wpRow = new LinearLayout(c);
        wpRow.setOrientation(LinearLayout.HORIZONTAL);
        int curWp = catalog.wallpaperPreset();
        int[] presets = {
                LiquidWallpaper.WP_MIDNIGHT, LiquidWallpaper.WP_OCEAN,
                LiquidWallpaper.WP_AURORA, LiquidWallpaper.WP_OBSIDIAN,
                LiquidWallpaper.WP_SILVER, LiquidWallpaper.WP_SYSTEM
        };
        for (int preset : presets) {
            FrameLayout chip = new FrameLayout(c);
            ImageView pv = new ImageView(c);
            pv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (preset == LiquidWallpaper.WP_SYSTEM) {
                GradientDrawable sysBg = new GradientDrawable();
                sysBg.setColor(0xFF2D313B);
                sysBg.setCornerRadius(theme.dp(12));
                pv.setBackground(sysBg);
            } else {
                Bitmap bmp = LiquidWallpaper.renderPreview(preset, 100, 148);
                pv.setImageBitmap(bmp);
                pv.setClipToOutline(true);
                GradientDrawable mask = new GradientDrawable();
                mask.setColor(0xFF000000);
                mask.setCornerRadius(theme.dp(12));
                pv.setBackground(mask);
            }
            chip.addView(pv, new FrameLayout.LayoutParams(theme.dp(50), theme.dp(72)));
            if (preset == curWp) {
                View ring = new View(c);
                GradientDrawable rg = new GradientDrawable();
                rg.setCornerRadius(theme.dp(12));
                rg.setStroke(theme.dp(2.2f), 0xFFFFFFFF);
                ring.setBackground(rg);
                chip.addView(ring, new FrameLayout.LayoutParams(theme.dp(50), theme.dp(72)));
            }
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                catalog.setWallpaperPreset(preset);
                LiquidWallpaper.clear();
                onLiveChange.run();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = theme.dp(10);
            wpRow.addView(chip, clp);
        }
        wpScroll.addView(wpRow);
        LinearLayout.LayoutParams wslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wslp.topMargin = theme.dp(14);
        sheet.addView(wpScroll, wslp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = theme.dp(10);
        lp.rightMargin = theme.dp(10);
        lp.bottomMargin = theme.dp(8);
        overlay.addView(sheet, lp);

        sheet.setTranslationY(theme.dp(220));
        sheet.setAlpha(0f);
        sheet.animate().translationY(0f).alpha(1f).setDuration(250)
                .setInterpolator(new DecelerateInterpolator(2.0f)).start();
        return overlay;
    }

    /** Frosted Liquid Glass text input modal replacing stock AlertDialog prompts. */
    static View buildTextPromptSheet(Context c, GlassTheme theme, String titleText,
                                     String initialValue, String hint, boolean multiline,
                                     Consumer<String> onSave, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setBackgroundColor(theme.scrimColor);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.modalDrawable(card, 26));
        card.setClickable(true);
        int p = theme.dp(20);
        card.setPadding(p, p, p, p);

        TextView title = new TextView(c);
        title.setText(titleText);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.textPrimary);
        card.addView(title);

        EditText input = new EditText(c);
        input.setText(initialValue != null ? initialValue : "");
        input.setHint(hint);
        input.setHintTextColor(theme.textSecondary);
        input.setTextColor(theme.textPrimary);
        input.setTextSize(15.5f);
        input.setSingleLine(!multiline);
        if (multiline) {
            input.setMinLines(3);
            input.setGravity(Gravity.TOP | Gravity.START);
        }
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(theme.dark ? 0x28FFFFFF : 0x1E000000);
        ibg.setCornerRadius(theme.dp(14));
        input.setBackground(ibg);
        input.setPadding(theme.dp(14), theme.dp(11), theme.dp(14), theme.dp(11));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = theme.dp(14);
        card.addView(input, ilp);

        LinearLayout btns = new LinearLayout(c);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = theme.dp(16);

        TextView cancel = new TextView(c);
        cancel.setText(R.string.cancel);
        cancel.setTextSize(15);
        cancel.setTextColor(theme.textSecondary);
        cancel.setPadding(theme.dp(16), theme.dp(9), theme.dp(16), theme.dp(9));
        cancel.setOnClickListener(v -> {
            hideIme(c, input);
            onDismiss.run();
        });
        btns.addView(cancel);

        TextView save = new TextView(c);
        save.setText(R.string.save);
        save.setTextSize(15);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setTextColor(0xFFFFFFFF);
        save.setPadding(theme.dp(18), theme.dp(9), theme.dp(18), theme.dp(9));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setCornerRadius(theme.dp(99));
        sbg.setColor(theme.accentBlue);
        save.setBackground(sbg);
        save.setOnClickListener(v -> {
            hideIme(c, input);
            onDismiss.run();
            onSave.accept(input.getText().toString());
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = theme.dp(8);
        btns.addView(save, slp);
        card.addView(btns, blp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                Math.min(theme.screenW - theme.dp(48), theme.dp(332)),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        overlay.addView(card, clp);
        animatePopIn(card);

        input.requestFocus();
        input.postDelayed(() -> {
            InputMethodManager imm = c.getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 80);
        return overlay;
    }

    /** Dropdown glass menu anchored near the top-left "Edit" pill during Edit mode. */
    static View buildEditDropdown(Context c, GlassTheme theme, int topInset,
                                  List<Action> actions, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        LinearLayout menu = new LinearLayout(c);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(theme.modalDrawable(menu, 18));
        menu.setClickable(true);

        int glyphPx = theme.dp(18);
        for (int i = 0; i < actions.size(); i++) {
            final Action act = actions.get(i);
            if (i > 0) {
                View div = new View(c);
                div.setBackgroundColor(theme.dark ? 0x26FFFFFF : 0x20000000);
                menu.addView(div, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f))));
            }
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(theme.dp(16), theme.dp(13), theme.dp(16), theme.dp(13));

            TextView lbl = new TextView(c);
            lbl.setText(act.label);
            lbl.setTextSize(15);
            lbl.setTextColor(theme.textPrimary);
            row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            ImageView glyphView = new ImageView(c);
            glyphView.setImageDrawable(GlassGlyphs.icon(act.glyph, theme.textSecondary, glyphPx));
            row.addView(glyphView, new LinearLayout.LayoutParams(glyphPx, glyphPx));

            row.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                onDismiss.run();
                act.run.run();
            });
            menu.addView(row);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                theme.dp(248), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        lp.leftMargin = theme.dp(18);
        lp.topMargin = topInset + theme.dp(56);
        overlay.addView(menu, lp);

        menu.setPivotX(0f);
        menu.setPivotY(0f);
        animatePopIn(menu);
        return overlay;
    }

    private static void hideIme(Context c, View v) {
        InputMethodManager imm = c.getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private static void animatePopIn(View target) {
        target.setScaleX(0.88f);
        target.setScaleY(0.88f);
        target.setAlpha(0f);
        target.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(200)
                .setInterpolator(new OvershootInterpolator(1.3f))
                .start();
    }
}
