// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Full-screen host window for running an ARM64 virtual machine ({@link VmProfile}) through
 * {@link VmEngine} and {@link VncClient}, with a compact floating toolbar to open the OS Hub,
 * toggle the keyboard, send special keys, view live serial/QEMU logs, reset, or power off.
 */
public final class VmActivity extends Activity {
    static final String EXTRA_VM_ID = "vm_id";

    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;
    private VmProfile profile;
    private VmEngine engine;
    private VncClient vnc;
    private VmDisplayView display;
    private TextView statusBanner;
    private LinearLayout toolbar;
    private TextView togglePill;
    private boolean toolbarExpanded = true;
    private volatile boolean stopping;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(ThemePrefs.wrap(base)));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ui = new Ui(this);

        String id = getIntent() != null ? getIntent().getStringExtra(EXTRA_VM_ID) : null;
        profile = VmStore.find(this, id);
        if (profile == null) {
            Toast.makeText(this, R.string.vm_not_found, Toast.LENGTH_LONG).show();
            openHub();
            return;
        }
        OsHubPrefs.recordVmLaunch(this, profile);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);

        display = new VmDisplayView(this);
        root.addView(display, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        statusBanner = new TextView(this);
        statusBanner.setTextColor(Color.WHITE);
        statusBanner.setTextSize(14);
        statusBanner.setGravity(Gravity.CENTER);
        statusBanner.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        GradientDrawable bannerBg = new GradientDrawable();
        bannerBg.setColor(0xCC181A20);
        bannerBg.setCornerRadius(ui.dp(14));
        statusBanner.setBackground(bannerBg);
        statusBanner.setText(getString(R.string.vm_starting, profile.name));
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        root.addView(statusBanner, bannerLp);

        // Top floating control bar (collapsible into a tiny pill).
        LinearLayout topWrap = new LinearLayout(this);
        topWrap.setOrientation(LinearLayout.HORIZONTAL);
        topWrap.setGravity(Gravity.CENTER_VERTICAL);
        topWrap.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));

        togglePill = chip("OS", v -> {
            toolbarExpanded = !toolbarExpanded;
            toolbar.setVisibility(toolbarExpanded ? View.VISIBLE : View.GONE);
        });
        topWrap.addView(togglePill);

        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(chip(getString(R.string.hub_switch_short), v -> confirmOpenHub()));
        toolbar.addView(chip(getString(R.string.vm_btn_kbd), v -> toggleKeyboard()));
        toolbar.addView(chip(getString(R.string.vm_btn_keys), v -> showSpecialKeys()));
        toolbar.addView(chip(getString(R.string.vm_btn_console), v -> showConsoleDialog()));
        toolbar.addView(chip(getString(R.string.vm_btn_power), v -> showPowerMenu()));
        topWrap.addView(toolbar);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        barLp.topMargin = ui.dp(8);
        root.addView(topWrap, barLp);

        setContentView(root);
        startVm();
    }

    private TextView chip(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xB8181A20);
        bg.setCornerRadius(ui.dp(14));
        bg.setStroke(ui.dp(1), 0x44FFFFFF);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.dp(4);
        lp.rightMargin = ui.dp(4);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(click);
        return tv;
    }

    private void startVm() {
        final Context app = getApplicationContext();
        new Thread(() -> {
            // Free host memory from any running Apple guest before allocating multi-GB VM RAM.
            Kernel.shutdown(app);
            VmEngine eng = new VmEngine(app, profile, new VmEngine.Listener() {
                @Override public void onLogLine(String line) { }

                @Override
                public void onExited(int exitCode) {
                    if (stopping) return;
                    main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        statusBanner.setVisibility(View.VISIBLE);
                        statusBanner.setText(getString(R.string.vm_exited, exitCode));
                    });
                }
            });
            engine = eng;
            try {
                int port = eng.start();
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    statusBanner.setText(getString(R.string.vm_connecting,
                            eng.usingKvm() ? "KVM" : "QEMU MTTCG"));
                    VncClient c = new VncClient(port, new VncClient.Callback() {
                        @Override
                        public void onConnected(int width, int height) {
                            main.post(() -> {
                                statusBanner.setVisibility(View.GONE);
                                display.postInvalidate();
                            });
                        }

                        @Override
                        public void onFrameUpdated() {
                            display.postInvalidate();
                        }

                        @Override
                        public void onDisconnected(String reason) {
                            if (stopping) return;
                            main.post(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                statusBanner.setVisibility(View.VISIBLE);
                                statusBanner.setText(reason != null
                                        ? getString(R.string.vm_disconnected, reason)
                                        : getString(R.string.vm_stopped));
                            });
                        }
                    });
                    vnc = c;
                    display.setClient(c);
                    c.start();
                });
            } catch (IOException e) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    statusBanner.setVisibility(View.VISIBLE);
                    statusBanner.setText(getString(R.string.vm_start_failed, e.getMessage()));
                });
            }
        }, "vm-start").start();
    }

    private void toggleKeyboard() {
        display.requestFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }

    private void showSpecialKeys() {
        String[] labels = {
                "ESC / Back",
                "Home",
                "Tab",
                "Enter",
                "Ctrl + C",
                "Ctrl + Alt + Del"
        };
        Dialogs.builder(this)
                .setTitle(R.string.vm_btn_keys)
                .setItems(labels, (d, which) -> {
                    VncClient c = vnc;
                    if (c == null) return;
                    switch (which) {
                        case 0: tapKey(c, 0xFF1B); break;
                        case 1: tapKey(c, 0xFF50); break;
                        case 2: tapKey(c, 0xFF09); break;
                        case 3: tapKey(c, 0xFF0D); break;
                        case 4:
                            c.sendKey(0xFFE3, true);
                            tapKey(c, 'c');
                            c.sendKey(0xFFE3, false);
                            break;
                        case 5:
                            c.sendKey(0xFFE3, true);
                            c.sendKey(0xFFE9, true);
                            tapKey(c, 0xFFFF);
                            c.sendKey(0xFFE9, false);
                            c.sendKey(0xFFE3, false);
                            break;
                    }
                })
                .show();
    }

    private static void tapKey(VncClient c, int keysym) {
        c.sendKey(keysym, true);
        c.sendKey(keysym, false);
    }

    private void showConsoleDialog() {
        StringBuilder text = new StringBuilder();
        if (engine != null) {
            text.append("=== QEMU ===\n").append(engine.recentLogs());
            File serial = engine.serialLogFile();
            if (serial != null && serial.isFile()) {
                try {
                    byte[] raw = Files.readAllBytes(serial.toPath());
                    int start = Math.max(0, raw.length - 16384);
                    String s = new String(raw, start, raw.length - start, StandardCharsets.UTF_8);
                    if (!s.trim().isEmpty()) {
                        text.append("\n=== Serial (ttyAMA0) ===\n").append(s);
                    }
                } catch (IOException ignored) { }
            }
        }
        String content = text.length() == 0 ? getString(R.string.vm_console_empty) : text.toString();
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(content);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(11);
        tv.setTextColor(ui.textPrimary);
        tv.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        Dialogs.builder(this)
                .setTitle(R.string.vm_btn_console)
                .setView(sv)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void showPowerMenu() {
        String[] opts = {
                getString(R.string.vm_power_acpi),
                getString(R.string.vm_power_reset),
                getString(R.string.vm_power_force),
                getString(R.string.hub_switch_short)
        };
        Dialogs.builder(this)
                .setTitle(profile != null ? profile.name : getString(R.string.vm_btn_power))
                .setItems(opts, (d, which) -> {
                    if (which == 0 && engine != null) {
                        engine.sendPowerDown();
                    } else if (which == 1 && engine != null) {
                        engine.sendReset();
                    } else if (which == 2) {
                        shutdownAndOpenHub();
                    } else if (which == 3) {
                        confirmOpenHub();
                    }
                })
                .show();
    }

    private void confirmOpenHub() {
        if (engine == null || !engine.isRunning()) {
            openHub();
            return;
        }
        Dialogs.builder(this)
                .setTitle(R.string.hub_title)
                .setMessage(R.string.vm_leave_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.vm_power_force, (d, w) -> shutdownAndOpenHub())
                .show();
    }

    private void shutdownAndOpenHub() {
        stopping = true;
        if (vnc != null) vnc.stop();
        if (engine != null) engine.stop();
        openHub();
    }

    private void openHub() {
        startActivity(new Intent(this, OsHubActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    @Override
    public void onBackPressed() {
        confirmOpenHub();
    }

    @Override
    protected void onDestroy() {
        stopping = true;
        if (vnc != null) vnc.stop();
        if (engine != null) engine.stop();
        super.onDestroy();
    }
}
