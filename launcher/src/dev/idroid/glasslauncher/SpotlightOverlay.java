// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Spotlight quick search overlay with frosted glass search pill, live filtering,
 * most-used suggestions, and backdrop blur.
 */
final class SpotlightOverlay extends FrameLayout {
    interface Callbacks {
        void onLaunch(AppCatalog.AppItem item);
        void onDismiss();
    }

    private final AppCatalog catalog;
    private final GlassTheme theme;
    private final Callbacks callbacks;
    private final EditText searchInput;
    private final LinearLayout resultsBox;
    private final TextView sectionTitle;
    private final TextView clearBtn;
    private List<AppCatalog.AppItem> currentMatches = new ArrayList<>();

    SpotlightOverlay(Context c, GlassTheme theme, AppCatalog catalog, int topInset, int bottomInset,
                     Callbacks cb) {
        super(c);
        this.catalog = catalog;
        this.theme = theme;
        this.callbacks = cb;

        setBackgroundColor(theme.scrimColor);
        setClickable(true);
        setOnClickListener(v -> dismiss());

        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = theme.dp(18);
        content.setPadding(side, topInset + theme.dp(16), side, bottomInset + theme.dp(16));

        LinearLayout searchBar = new LinearLayout(c);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackground(theme.modalDrawable(searchBar, 24));
        searchBar.setPadding(theme.dp(16), theme.dp(4), theme.dp(10), theme.dp(4));
        searchBar.setClickable(true);

        ImageView glassIcon = new ImageView(c);
        int magPx = theme.dp(18);
        glassIcon.setImageDrawable(GlassGlyphs.icon(GlassGlyphs.Glyph.SEARCH, theme.textSecondary, magPx));
        searchBar.addView(glassIcon, new LinearLayout.LayoutParams(magPx, magPx));

        searchInput = new EditText(c);
        searchInput.setHint(R.string.search_hint);
        searchInput.setHintTextColor(theme.textSecondary);
        searchInput.setTextColor(theme.textPrimary);
        searchInput.setTextSize(16);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, theme.dp(42), 1);
        ilp.leftMargin = theme.dp(10);
        searchBar.addView(searchInput, ilp);

        clearBtn = new TextView(c);
        clearBtn.setText("✕");
        clearBtn.setTextSize(15);
        clearBtn.setTextColor(theme.textSecondary);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setVisibility(GONE);
        clearBtn.setOnClickListener(v -> searchInput.setText(""));
        searchBar.addView(clearBtn, new LinearLayout.LayoutParams(theme.dp(36), theme.dp(36)));

        content.addView(searchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.modalDrawable(card, 28));
        int cp = theme.dp(16);
        card.setPadding(cp, theme.dp(14), cp, cp);
        card.setClickable(true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = theme.dp(14);

        sectionTitle = new TextView(c);
        sectionTitle.setTextSize(12);
        sectionTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sectionTitle.setTextColor(theme.textSecondary);
        sectionTitle.setAllCaps(true);
        sectionTitle.setLetterSpacing(0.06f);
        card.addView(sectionTitle);

        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        resultsBox = new LinearLayout(c);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(resultsBox);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = theme.dp(10);
        card.addView(scroll, slp);

        content.addView(card, clp);
        addView(content, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override
            public void afterTextChanged(Editable s) {
                String q = s.toString().trim();
                clearBtn.setVisibility(q.isEmpty() ? GONE : VISIBLE);
                updateResults(q);
            }
        });

        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (!currentMatches.isEmpty()) {
                launchItem(currentMatches.get(0));
                return true;
            }
            return false;
        });

        updateResults("");
    }

    void focusKeyboard() {
        searchInput.requestFocus();
        searchInput.postDelayed(() -> {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
        }, 60);
    }

    void hideKeyboard() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
    }

    private void dismiss() {
        hideKeyboard();
        callbacks.onDismiss();
    }

    private void launchItem(AppCatalog.AppItem item) {
        hideKeyboard();
        callbacks.onDismiss();
        callbacks.onLaunch(item);
    }

    private void updateResults(String query) {
        resultsBox.removeAllViews();
        Context c = getContext();
        PackageManager pm = c.getPackageManager();
        String q = query.toLowerCase(Locale.getDefault());

        if (q.isEmpty()) {
            sectionTitle.setText(R.string.search_suggested);
            currentMatches = catalog.suggestions(8);
            renderGrid(c, pm, currentMatches);
            return;
        }

        sectionTitle.setText(R.string.library_all);
        List<AppCatalog.AppItem> matches = new ArrayList<>();
        for (AppCatalog.AppItem item : catalog.all()) {
            if (item.labelLower.contains(q) || item.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                matches.add(item);
                if (matches.size() >= 16) break;
            }
        }
        currentMatches = matches;
        if (matches.isEmpty()) {
            TextView empty = new TextView(c);
            empty.setText(R.string.search_empty);
            empty.setTextSize(14);
            empty.setTextColor(theme.textSecondary);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, theme.dp(18), 0, theme.dp(18));
            resultsBox.addView(empty);
            return;
        }
        renderGrid(c, pm, matches);
    }

    private void renderGrid(Context c, PackageManager pm, List<AppCatalog.AppItem> items) {
        int iconSize = theme.dp(56);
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
                    cell.setPadding(theme.dp(4), theme.dp(2), theme.dp(4), theme.dp(2));

                    ImageView iv = new ImageView(c);
                    iv.setImageBitmap(theme.renderThemedIcon(item, item.loadDrawable(pm), iconSize));
                    cell.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

                    TextView label = new TextView(c);
                    label.setText(item.label);
                    label.setTextSize(11.5f);
                    label.setTextColor(theme.textPrimary);
                    label.setSingleLine(true);
                    label.setEllipsize(TextUtils.TruncateAt.END);
                    label.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    llp.topMargin = theme.dp(5);
                    cell.addView(label, llp);

                    GlassTheme.attachSpringFeedback(cell);
                    cell.setOnClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        launchItem(item);
                    });
                    row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                } else {
                    row.addView(new View(c), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
            }
            resultsBox.addView(row, rlp);
        }
    }
}
