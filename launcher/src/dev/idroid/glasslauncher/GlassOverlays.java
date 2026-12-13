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
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Pure Liquid Glass full-screen overlays replacing stock Android dialogs on the Home Screen:
 * - Floating Glass Context Menu on icon long-press (icon spotlight + translucent action sheet)
 * - Expanded Glass Folder overlay with 3×3 grid & tap-to-rename title
 * - Expanded App Library Category overlay with 4-column grid
 * - Edit-mode dropdown glass menu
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

    /** Floating Glass Context Menu with highlighted app icon + translucent action card. */
    static View buildContextMenu(Context c, GlassTheme theme, AppCatalog.AppItem item,
                                 List<Action> actions, Runnable onDismiss) {
        FrameLayout overlay = new FrameLayout(c);
        overlay.setBackgroundColor(theme.scrimColor);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> onDismiss.run());

        LinearLayout center = new LinearLayout(c);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setClickable(false);

        int iconSize = theme.dp(74);
        ImageView icon = new ImageView(c);
        icon.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(c.getPackageManager()), iconSize));
        center.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

        TextView name = new TextView(c);
        name.setText(item.label);
        name.setTextSize(17);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(0xF7FFFFFF);
        name.setShadowLayer(6f, 0f, 2f, 0x80000000);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = theme.dp(10);
        nlp.bottomMargin = theme.dp(18);
        center.addView(name, nlp);

        LinearLayout menu = new LinearLayout(c);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(theme.modalDrawable(menu, 20));
        menu.setClickable(true);

        int glyphPx = theme.dp(19);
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
            row.setPadding(theme.dp(18), theme.dp(14), theme.dp(16), theme.dp(14));

            TextView lbl = new TextView(c);
            lbl.setText(act.label);
            lbl.setTextSize(15.5f);
            lbl.setTextColor(act.destructive ? theme.accentCoral : theme.textPrimary);
            row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            ImageView glyphView = new ImageView(c);
            glyphView.setImageDrawable(GlassGlyphs.icon(act.glyph,
                    act.destructive ? theme.accentCoral : theme.textSecondary, glyphPx));
            row.addView(glyphView, new LinearLayout.LayoutParams(glyphPx, glyphPx));

            row.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                onDismiss.run();
                act.run.run();
            });
            menu.addView(row);
        }

        center.addView(menu, new LinearLayout.LayoutParams(
                theme.dp(264), ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        overlay.addView(center, clp);

        animatePopIn(center);
        return overlay;
    }

    /** Full-screen frosted Glass Folder overlay (3×3 grid with tap-to-rename title). */
    static View buildFolderOverlay(Context c, GlassTheme theme, String titleText,
                                   List<AppCatalog.AppItem> items,
                                   boolean editableTitle,
                                   AppLibraryPage.Callbacks cb,
                                   java.util.function.Consumer<String> onRename,
                                   Runnable onDismiss) {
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
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xF7FFFFFF);
        title.setShadowLayer(8f, 0f, 2f, 0x80000000);
        title.setGravity(Gravity.CENTER);
        if (editableTitle && onRename != null) {
            title.setOnClickListener(v -> {
                EditText input = new EditText(c);
                input.setText(titleText);
                input.setSingleLine(true);
                LinearLayout box = new LinearLayout(c);
                int pad = theme.dp(20);
                box.setPadding(pad, theme.dp(8), pad, 0);
                box.addView(input, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                new AlertDialog.Builder(c)
                        .setTitle(R.string.folder_rename)
                        .setView(box)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.save, (d, w) -> {
                            String next = input.getText().toString().trim();
                            if (!next.isEmpty()) {
                                title.setText(next);
                                onRename.accept(next);
                            }
                        })
                        .show();
            });
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = theme.dp(20);
        wrap.addView(title, tlp);

        int cols = editableTitle ? 3 : 4;
        int cardW = Math.min(theme.screenW - theme.dp(44), theme.dp(editableTitle ? 316 : 344));
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.modalDrawable(card, 34));
        card.setClickable(true);
        int pad = theme.dp(18);
        card.setPadding(pad, pad, pad, pad);

        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);

        PackageManager pm = c.getPackageManager();
        int iconSize = theme.dp(editableTitle ? 62 : 56);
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
                    iv.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), iconSize));
                    cell.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

                    TextView lbl = new TextView(c);
                    lbl.setText(item.label);
                    lbl.setTextSize(11.5f);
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
        int maxH = Math.min(theme.screenH - theme.dp(210), theme.dp(editableTitle ? 330 : 420));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrap.addView(card, cardLp);
        scroll.getLayoutParams().height = items.size() > cols * 3 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT;

        overlay.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        animatePopIn(wrap);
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

        animatePopIn(menu);
        return overlay;
    }

    private static void animatePopIn(View target) {
        target.setScaleX(0.90f);
        target.setScaleY(0.90f);
        target.setAlpha(0f);
        target.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(190)
                .setInterpolator(new OvershootInterpolator(1.3f))
                .start();
    }
}
