// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Tabbed multi-OS launcher Hub letting the user choose between:
 * <ul>
 *   <li><b>Apple:</b> iOS, iPadOS, macOS, watchOS, tvOS, and HomeView (native {@code ikernel}).</li>
 *   <li><b>Android ROM:</b> imported Android {@code .img} / GSI / {@code .zip} ROMs via hybrid
 *       KVM/AVF + QEMU ARM64.</li>
 *   <li><b>Other OS:</b> ARM64 Linux ({@code .img}, {@code .qcow2}, {@code .iso}) and custom VMs.</li>
 * </ul>
 */
public final class OsHubActivity extends Activity {
    private static final int REQ_IMPORT_ANDROID = 0x5101;
    private static final int REQ_IMPORT_OTHER = 0x5102;
    private static final int REQ_ATTACH_KERNEL = 0x5103;
    private static final int REQ_ATTACH_INITRD = 0x5104;
    private static final int REQ_ATTACH_ISO = 0x5105;

    private Ui ui;
    private int currentTab;
    private int appliedThemeMode = ThemePrefs.SYSTEM;
    private boolean appliedMonet;
    private LinearLayout tabBar;
    private LinearLayout body;
    private VmAccel.Probe accelProbe;
    private String editingProfileId;

    private volatile boolean importing;
    private volatile String importStage = "";
    private volatile long importDone;
    private volatile long importTotal;
    private boolean switchingApple;

    @Override
    protected void attachBaseContext(Context base) {
        appliedThemeMode = ThemePrefs.mode(base);
        appliedMonet = ThemePrefs.monet(base);
        super.attachBaseContext(AppLanguage.wrap(ThemePrefs.wrap(base)));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (ThemePrefs.monet(this)) setTheme(R.style.Theme_Idroid_Monet);
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        accelProbe = VmAccel.probe(this);
        currentTab = savedInstanceState != null
                ? savedInstanceState.getInt("tab", OsHubPrefs.lastTab(this))
                : OsHubPrefs.lastTab(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        // Top bar: title + Settings icon button.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setMinimumHeight(ui.dp(64));
        top.setPadding(ui.dp(20), ui.dp(8), ui.dp(12), ui.dp(4));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.hub_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ui.textPrimary);
        titleCol.addView(title);
        top.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView settingsBtn = new ImageView(this);
        settingsBtn.setImageResource(R.drawable.ic_ui_home_device);
        settingsBtn.setColorFilter(ui.textPrimary);
        settingsBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        settingsBtn.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        settingsBtn.setContentDescription(getString(R.string.settings_title));
        settingsBtn.setBackground(new RippleDrawable(
                ColorStateList.valueOf((ui.textPrimary & 0x00FFFFFF) | 0x22000000),
                null, new ColorDrawable(ui.textPrimary)));
        settingsBtn.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        top.addView(settingsBtn, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        root.addView(top);

        // 3-tab segmented selector bar: Apple | Android ROM | Other OS.
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(10));
        root.addView(tabBar);

        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(28));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", currentTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isFinishing() && (AppLanguage.needsRefresh(this)
                || appliedThemeMode != ThemePrefs.mode(this)
                || appliedMonet != ThemePrefs.monet(this))) {
            recreate();
            return;
        }
        render();
    }

    private void selectTab(int tab) {
        if (currentTab == tab) return;
        currentTab = tab;
        OsHubPrefs.setLastTab(this, tab);
        render();
    }

    private void render() {
        renderTabs();
        body.removeAllViews();

        if (importing) {
            renderImportProgress();
            return;
        }
        if (switchingApple) {
            LinearLayout card = ui.card(body, null);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
            ui.label(box, getString(R.string.hub_switching, Device.current(this).name), 15, ui.textPrimary);
            ProgressBar bar = ui.progress(box, ui.dp(10));
            bar.setIndeterminate(true);
            ui.addGroupItem(card, box);
            return;
        }

        switch (currentTab) {
            case OsHubPrefs.TAB_APPLE:
                renderAppleTab();
                break;
            case OsHubPrefs.TAB_ANDROID:
                renderVmTab(VmProfile.Category.ANDROID_ROM);
                break;
            default:
                renderVmTab(VmProfile.Category.OTHER_OS);
                break;
        }

        // Common launch preference card at the bottom of every tab.
        LinearLayout prefCard = ui.card(body, null);
        boolean autoBoot = OsHubPrefs.autoBootLast(this);
        ui.switchRow(prefCard,
                getString(R.string.hub_auto_boot),
                getString(autoBoot ? R.string.hub_auto_boot_on : R.string.hub_auto_boot_off),
                autoBoot,
                (btn, checked) -> {
                    OsHubPrefs.setAutoBootLast(this, checked);
                    btn.post(this::render);
                });
    }

    private void renderTabs() {
        tabBar.removeAllViews();
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(ui.card);
        pillBg.setCornerRadius(ui.dp(22));
        pill.setBackground(pillBg);

        int[] labels = {R.string.hub_tab_apple, R.string.hub_tab_android, R.string.hub_tab_other};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean active = (i == currentTab);
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setTypeface(active
                    ? Typeface.DEFAULT_BOLD
                    : Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setTextColor(active ? ui.onAccent : ui.textSecondary);
            tv.setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10));
            if (active) {
                GradientDrawable selBg = new GradientDrawable();
                selBg.setColor(ui.accent);
                selBg.setCornerRadius(ui.dp(18));
                tv.setBackground(selBg);
            }
            tv.setOnClickListener(v -> selectTab(idx));
            pill.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        tabBar.addView(pill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void renderImportProgress() {
        LinearLayout card = ui.card(body, null);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        ui.label(box, importStage, 15, ui.textPrimary);
        ProgressBar bar = ui.progress(box, ui.dp(12));
        boolean indet = importTotal <= 0;
        bar.setIndeterminate(indet);
        if (!indet) {
            int permille = (int) Math.min(1000, importDone * 1000L / importTotal);
            bar.setProgress(permille);
            ui.label(box, Setup.bytes(importDone) + " / " + Setup.bytes(importTotal)
                    + " (" + (permille / 10) + "%)", 13, ui.textSecondary);
        } else if (importDone > 0) {
            ui.label(box, Setup.bytes(importDone), 13, ui.textSecondary);
        }
        ui.addGroupItem(card, box);
    }

    // ---- Apple tab ----

    private void renderAppleTab() {
        Device current = Device.current(this);
        LinearLayout card = ui.card(body, getString(R.string.hub_apple_section));
        for (Device d : Device.listed()) {
            boolean installed = d.installed(this);
            boolean active = (d == current);
            String state = active && installed
                    ? getString(R.string.hub_apple_active)
                    : installed
                    ? getString(R.string.hub_apple_installed)
                    : getString(R.string.hub_apple_not_installed);
            String title = d.system + " " + d.version + " · " + d.name;
            ui.row(card, title, state, v -> launchAppleDevice(d));
        }
        ui.footer(card, getString(R.string.hub_apple_footer));
    }

    private void launchAppleDevice(Device target) {
        if (DownloadService.running() || BackupService.running()) {
            Toast.makeText(this, R.string.settings_device_busy, Toast.LENGTH_LONG).show();
            return;
        }
        Device current = Device.current(this);
        OsHubPrefs.recordAppleLaunch(this, target);
        if (target == current) {
            openActiveApple();
            return;
        }
        switchingApple = true;
        render();
        final Context app = getApplicationContext();
        new Thread(() -> {
            Kernel.switchTo(app, target);
            runOnUiThread(() -> {
                switchingApple = false;
                if (isFinishing() || isDestroyed()) return;
                openActiveApple();
            });
        }, "hub-switch-apple").start();
    }

    private void openActiveApple() {
        Intent i = Setup.needed(this)
                ? new Intent(this, SetupActivity.class)
                : new Intent(this, MainActivity.class).putExtra(OsHubPrefs.EXTRA_SKIP_HUB, true);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    // ---- Android ROM & Other OS tabs ----

    private void renderVmTab(VmProfile.Category category) {
        boolean isAndroid = (category == VmProfile.Category.ANDROID_ROM);

        // Virtualization engine status card.
        LinearLayout engineCard = ui.card(body, getString(R.string.vm_engine_section));
        String specs = getString(R.string.vm_engine_specs,
                accelProbe.hostCores, Setup.bytes(accelProbe.hostRamMb * 1024L * 1024L));
        ui.row(engineCard, accelProbe.summary(this), specs, null);

        // Actions card: Import image (+ blank disk for Other OS).
        LinearLayout actions = ui.card(body, getString(
                isAndroid ? R.string.vm_android_section : R.string.vm_other_section));
        ui.row(actions,
                getString(isAndroid ? R.string.vm_android_import : R.string.vm_other_import),
                getString(isAndroid ? R.string.vm_android_import_detail : R.string.vm_other_import_detail),
                v -> launchFilePicker(isAndroid ? REQ_IMPORT_ANDROID : REQ_IMPORT_OTHER));
        if (!isAndroid) {
            ui.row(actions,
                    getString(R.string.vm_other_create_blank),
                    getString(R.string.vm_other_create_blank_detail),
                    v -> createBlankDiskVm());
        }

        // Imported VM profiles list.
        List<VmProfile> profiles = VmStore.loadByCategory(this, category);
        if (profiles.isEmpty()) {
            LinearLayout emptyBox = new LinearLayout(this);
            emptyBox.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            ui.label(emptyBox, getString(
                    isAndroid ? R.string.vm_android_empty : R.string.vm_other_empty), 14, ui.textSecondary);
            ui.addGroupItem(actions, emptyBox);
        } else {
            for (VmProfile p : profiles) {
                String mode = p.bootMode == VmProfile.BootMode.DIRECT_KERNEL
                        ? getString(R.string.vm_boot_kernel)
                        : getString(R.string.vm_boot_uefi);
                long size = VmStore.diskUsageBytes(this, p);
                String meta = getString(R.string.vm_profile_meta,
                        mode, p.ramMb, p.cpuCores, Setup.bytes(size));
                if (p.detectedKind != null && !p.detectedKind.isEmpty()) {
                    meta = p.detectedKind + " · " + meta;
                }
                ui.row(actions, p.name, meta, v -> showProfileMenu(p));
            }
        }
        ui.footer(actions, getString(isAndroid ? R.string.vm_android_footer : R.string.vm_other_footer));
    }

    private void createBlankDiskVm() {
        String id = VmStore.newId();
        File vmDir = VmStore.vmDir(this, id);
        try {
            File disk = ImagePrep.createSparseRawDisk(new File(vmDir, "disk.img"), 8L << 30);
            VmProfile p = new VmProfile(id, "ARM64 VM", VmProfile.Category.OTHER_OS);
            p.diskPath = disk.getPath();
            p.diskFormat = "raw";
            p.detectedKind = "Blank 8 GB disk";
            p.bootMode = VmProfile.BootMode.UEFI;
            VmStore.save(this, p);
            render();
            showProfileMenu(p);
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.vm_import_failed, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void showProfileMenu(VmProfile p) {
        String bootLabel = p.bootMode == VmProfile.BootMode.DIRECT_KERNEL
                ? getString(R.string.vm_boot_kernel)
                : getString(R.string.vm_boot_uefi);
        String accelLabel = p.accelMode == VmProfile.AccelMode.KVM
                ? getString(R.string.vm_accel_kvm)
                : p.accelMode == VmProfile.AccelMode.TCG
                ? getString(R.string.vm_accel_tcg)
                : getString(R.string.vm_accel_auto);

        String[] items = {
                getString(R.string.vm_action_start),
                getString(R.string.vm_action_boot_img) + (p.hasKernel() ? " ✓" : ""),
                getString(R.string.vm_action_initrd) + (p.initrdPath != null ? " ✓" : ""),
                getString(R.string.vm_action_iso) + (p.isoPath != null ? " ✓" : ""),
                getString(R.string.vm_action_ram, p.ramMb),
                getString(R.string.vm_action_cpus, p.cpuCores),
                getString(R.string.vm_action_resolution, p.displayWidth, p.displayHeight),
                getString(R.string.vm_action_boot_mode, bootLabel),
                getString(R.string.vm_action_accel, accelLabel),
                getString(R.string.vm_action_cmdline),
                getString(R.string.vm_action_rename),
                getString(R.string.vm_action_delete)
        };
        Dialogs.builder(this)
                .setTitle(p.name)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: startVmProfile(p); break;
                        case 1:
                            editingProfileId = p.id;
                            launchFilePicker(REQ_ATTACH_KERNEL);
                            break;
                        case 2:
                            editingProfileId = p.id;
                            launchFilePicker(REQ_ATTACH_INITRD);
                            break;
                        case 3:
                            editingProfileId = p.id;
                            launchFilePicker(REQ_ATTACH_ISO);
                            break;
                        case 4: pickRam(p); break;
                        case 5: pickCpus(p); break;
                        case 6: pickResolution(p); break;
                        case 7:
                            p.bootMode = p.bootMode == VmProfile.BootMode.UEFI
                                    ? VmProfile.BootMode.DIRECT_KERNEL
                                    : VmProfile.BootMode.UEFI;
                            VmStore.save(this, p);
                            render();
                            showProfileMenu(p);
                            break;
                        case 8: pickAccel(p); break;
                        case 9: editCmdline(p); break;
                        case 10: renameProfile(p); break;
                        case 11: confirmDeleteProfile(p); break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startVmProfile(VmProfile p) {
        if (!accelProbe.qemuAvailable) {
            Toast.makeText(this, R.string.vm_accel_missing, Toast.LENGTH_LONG).show();
            return;
        }
        if (p.needsDirectKernel() && !p.hasKernel()) {
            Dialogs.builder(this)
                    .setTitle(p.name)
                    .setMessage(R.string.vm_need_kernel_hint)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.vm_action_boot_img, (d, w) -> {
                        editingProfileId = p.id;
                        launchFilePicker(REQ_ATTACH_KERNEL);
                    })
                    .show();
            return;
        }
        OsHubPrefs.recordVmLaunch(this, p);
        Intent i = new Intent(this, VmActivity.class);
        i.putExtra(VmActivity.EXTRA_VM_ID, p.id);
        startActivity(i);
    }

    private void pickRam(VmProfile p) {
        int[] vals = {1024, 2048, 3072, 4096, 6144};
        String[] labels = {"1024 MB (1 GB)", "2048 MB (2 GB)", "3072 MB (3 GB)", "4096 MB (4 GB)", "6144 MB (6 GB)"};
        Dialogs.builder(this)
                .setTitle(getString(R.string.vm_action_ram, p.ramMb))
                .setItems(labels, (d, which) -> {
                    p.ramMb = vals[which];
                    VmStore.save(this, p);
                    render();
                    showProfileMenu(p);
                })
                .show();
    }

    private void pickCpus(VmProfile p) {
        int[] vals = {1, 2, 4, 6};
        String[] labels = {"1 vCPU", "2 vCPUs", "4 vCPUs", "6 vCPUs"};
        Dialogs.builder(this)
                .setTitle(getString(R.string.vm_action_cpus, p.cpuCores))
                .setItems(labels, (d, which) -> {
                    p.cpuCores = vals[which];
                    VmStore.save(this, p);
                    render();
                    showProfileMenu(p);
                })
                .show();
    }

    private void pickResolution(VmProfile p) {
        int[][] res = {{720, 1280}, {1080, 1920}, {1280, 720}, {1600, 900}, {1920, 1080}};
        String[] labels = {
                "720 × 1280 (Portrait HD)",
                "1080 × 1920 (Portrait FHD)",
                "1280 × 720 (Landscape HD)",
                "1600 × 900 (Landscape)",
                "1920 × 1080 (Landscape FHD)"
        };
        Dialogs.builder(this)
                .setTitle(getString(R.string.vm_action_resolution, p.displayWidth, p.displayHeight))
                .setItems(labels, (d, which) -> {
                    p.displayWidth = res[which][0];
                    p.displayHeight = res[which][1];
                    VmStore.save(this, p);
                    render();
                    showProfileMenu(p);
                })
                .show();
    }

    private void pickAccel(VmProfile p) {
        VmProfile.AccelMode[] modes = {VmProfile.AccelMode.AUTO, VmProfile.AccelMode.KVM, VmProfile.AccelMode.TCG};
        String[] labels = {
                getString(R.string.vm_accel_auto),
                getString(R.string.vm_accel_kvm),
                getString(R.string.vm_accel_tcg)
        };
        Dialogs.builder(this)
                .setTitle(R.string.vm_engine_section)
                .setItems(labels, (d, which) -> {
                    p.accelMode = modes[which];
                    VmStore.save(this, p);
                    render();
                    showProfileMenu(p);
                })
                .show();
    }

    private void editCmdline(VmProfile p) {
        EditText input = new EditText(this);
        input.setText(p.cmdline != null ? p.cmdline : "");
        input.setTextColor(ui.textPrimary);
        input.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        Dialogs.builder(this)
                .setTitle(R.string.vm_action_cmdline)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    p.cmdline = input.getText().toString().trim();
                    VmStore.save(this, p);
                    render();
                })
                .show();
    }

    private void renameProfile(VmProfile p) {
        EditText input = new EditText(this);
        input.setText(p.name);
        input.setSingleLine(true);
        input.setTextColor(ui.textPrimary);
        input.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        Dialogs.builder(this)
                .setTitle(R.string.vm_action_rename)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String s = input.getText().toString().trim();
                    if (!s.isEmpty()) {
                        p.name = s;
                        VmStore.save(this, p);
                        render();
                    }
                })
                .show();
    }

    private void confirmDeleteProfile(VmProfile p) {
        Dialogs.danger(Dialogs.builder(this)
                .setTitle(R.string.vm_action_delete)
                .setMessage(getString(R.string.vm_delete_confirm, p.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    VmStore.delete(this, p.id);
                    render();
                })
                .show());
    }

    private void launchFilePicker(int reqCode) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, reqCode);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.ipa_no_picker, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (request == REQ_IMPORT_ANDROID || request == REQ_IMPORT_OTHER) {
            VmProfile.Category cat = (request == REQ_IMPORT_ANDROID)
                    ? VmProfile.Category.ANDROID_ROM
                    : VmProfile.Category.OTHER_OS;
            runImport(uri, cat);
        } else if (request == REQ_ATTACH_KERNEL || request == REQ_ATTACH_INITRD || request == REQ_ATTACH_ISO) {
            VmProfile p = VmStore.find(this, editingProfileId);
            if (p != null) runAttach(p, uri, request);
        }
    }

    private void runImport(Uri uri, VmProfile.Category category) {
        importing = true;
        importStage = getString(R.string.vm_import_copying);
        importDone = 0;
        importTotal = ImagePrep.querySize(this, uri);
        render();

        final Context app = getApplicationContext();
        new Thread(() -> {
            String id = VmStore.newId();
            File vmDir = VmStore.vmDir(app, id);
            try {
                ImagePrep.ImportResult r = ImagePrep.importImage(app, uri, vmDir, (stage, done, total) -> {
                    importStage = stage;
                    importDone = done;
                    importTotal = total;
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) render(); });
                });
                VmProfile p = new VmProfile(id, r.displayName, category);
                if (r.diskFile != null) p.diskPath = r.diskFile.getPath();
                if (r.isoFile != null) p.isoPath = r.isoFile.getPath();
                if (r.kernelFile != null) p.kernelPath = r.kernelFile.getPath();
                if (r.initrdFile != null) p.initrdPath = r.initrdFile.getPath();
                p.diskFormat = r.diskFormat;
                p.detectedKind = r.detectedKind;
                p.bootMode = (r.kernelFile != null || r.suggestDirectKernel)
                        ? VmProfile.BootMode.DIRECT_KERNEL
                        : VmProfile.BootMode.UEFI;

                // Automatically create a 4 GB sparse userdata disk for Android ROMs.
                if (category == VmProfile.Category.ANDROID_ROM) {
                    File userdata = ImagePrep.createSparseRawDisk(new File(vmDir, "userdata.img"), 4L << 30);
                    p.userdataPath = userdata.getPath();
                } else if (p.diskPath == null && p.isoPath != null) {
                    // ISO-only Linux import: pair with a blank 8 GB virtual disk so installation works.
                    File blank = ImagePrep.createSparseRawDisk(new File(vmDir, "disk.img"), 8L << 30);
                    p.diskPath = blank.getPath();
                    p.diskFormat = "raw";
                }
                VmStore.save(app, p);
                runOnUiThread(() -> {
                    importing = false;
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, getString(R.string.vm_import_done, p.name, p.detectedKind),
                            Toast.LENGTH_LONG).show();
                    render();
                });
            } catch (IOException | RuntimeException e) {
                VmStore.deleteTree(vmDir);
                runOnUiThread(() -> {
                    importing = false;
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, getString(R.string.vm_import_failed, e.getMessage()),
                            Toast.LENGTH_LONG).show();
                    render();
                });
            }
        }, "vm-import").start();
    }

    private void runAttach(VmProfile p, Uri uri, int request) {
        importing = true;
        importStage = getString(R.string.vm_import_copying);
        importDone = 0;
        importTotal = ImagePrep.querySize(this, uri);
        render();

        final Context app = getApplicationContext();
        File vmDir = VmStore.vmDir(app, p.id);
        new Thread(() -> {
            try {
                ImagePrep.Progress cb = (stage, done, total) -> {
                    importStage = stage;
                    importDone = done;
                    importTotal = total;
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) render(); });
                };
                if (request == REQ_ATTACH_KERNEL) {
                    ImagePrep.ImportResult res = new ImagePrep.ImportResult();
                    ImagePrep.importKernelOrBoot(app, uri, vmDir, res, cb);
                    if (res.kernelFile != null) p.kernelPath = res.kernelFile.getPath();
                    if (res.initrdFile != null) p.initrdPath = res.initrdFile.getPath();
                    p.bootMode = VmProfile.BootMode.DIRECT_KERNEL;
                } else if (request == REQ_ATTACH_INITRD) {
                    File initrd = ImagePrep.importInitrd(app, uri, vmDir, cb);
                    p.initrdPath = initrd.getPath();
                } else {
                    ImagePrep.ImportResult res = ImagePrep.importImage(app, uri, vmDir, cb);
                    if (res.isoFile != null) p.isoPath = res.isoFile.getPath();
                }
                VmStore.save(app, p);
                runOnUiThread(() -> {
                    importing = false;
                    if (isFinishing() || isDestroyed()) return;
                    render();
                    showProfileMenu(p);
                });
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> {
                    importing = false;
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, getString(R.string.vm_import_failed, e.getMessage()),
                            Toast.LENGTH_LONG).show();
                    render();
                });
            }
        }, "vm-attach").start();
    }
}
