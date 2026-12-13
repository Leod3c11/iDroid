// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The app's settings: what the launcher's shortcut opens (a long press on the app's icon,
 * res/xml/shortcuts.xml). Checking for a new version (UpdateCheck), reporting a problem on
 * GitHub, about the app, and the licenses. A task of its
 * own (AndroidManifest.xml), so that opening it leaves iOS's where it is.
 */
public final class SettingsActivity extends Activity {
    private enum Page { MAIN, ABOUT, LICENSES, TEXT }

    private Ui ui;
    private int WHITE, GREY, GREEN, RED;  // the palette (Ui), under the names the code reads
    static final String SITE = "https://idroid.run";
    static final String SOURCE = "https://github.com/" + UpdateCheck.REPO;

    private Page page = Page.MAIN;
    private String textAsset;  // the TEXT page's: an asset of the APK (the licenses)
    private String hint;       // a choice just made, said under the card it belongs to
    private TextView back, title;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView updateDetail, logsDetail, gpuTestDetail;
    private android.widget.ProgressBar backupBar;
    private TextView backupProgressText, backupProgressDetail;
    private boolean wasBackupRunning;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final BootDiagnostics diagnostics = new BootDiagnostics();
    private static final int PICK_DRIVER = 0x564B;
    private static final int EXPORT_SYSTEM = 0x4201;
    private static final int IMPORT_SYSTEM = 0x4202;
    private static final int EXPORT_FIRMWARE = 0x4203;
    private static final int IMPORT_FIRMWARE = 0x4204;
    private static final int PICK_SHARED_FOLDER = 0x4205;
    private static final int PICK_IMPORT_FILES = 0x4206;

    private final Runnable backupPoll = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            boolean running = BackupService.running();
            if (running) {
                if (page == Page.MAIN) {
                    if (!wasBackupRunning || backupBar == null) {
                        wasBackupRunning = true;
                        render();
                    } else {
                        updateBackupProgress();
                    }
                }
                mainHandler.postDelayed(this, 500);
            } else if (wasBackupRunning) {
                wasBackupRunning = false;
                if (page == Page.MAIN) render();
            }
        }
    };

    @Override protected void onStart() {
        super.onStart();
        diagnostics.resume();
        if (BackupService.running() || wasBackupRunning) {
            mainHandler.removeCallbacks(backupPoll);
            mainHandler.post(backupPoll);
        }
    }

    private boolean paused;

    @Override protected void onResume() {
        super.onResume();
        if (paused) {
            paused = false;
            if (body != null && page == Page.MAIN) render();
        }
    }

    @Override protected void onPause() {
        paused = true;
        super.onPause();
    }

    @Override protected void onStop() {
        mainHandler.removeCallbacks(backupPoll);
        diagnostics.pause();
        super.onStop();
    }
    private boolean checking, collecting, probingGpu;

    @Override
    protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_DRIVER) {
            if (result == RESULT_OK && data != null && data.getData() != null) importDriver(data.getData());
            return;
        }
        if (request == PICK_SHARED_FOLDER) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                SharedStorage.setSharedFolder(this, data.getData());
                render();
            }
            return;
        }
        if (request == PICK_IMPORT_FILES) {
            if (result == RESULT_OK && data != null) {
                java.util.List<android.net.Uri> uris = new java.util.ArrayList<>();
                android.content.ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        android.net.Uri u = clip.getItemAt(i).getUri();
                        if (u != null) uris.add(u);
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                if (!uris.isEmpty()) SharedStorage.importFilesToIos(this, uris);
            }
            return;
        }
        if (request == EXPORT_SYSTEM || request == IMPORT_SYSTEM
                || request == EXPORT_FIRMWARE || request == IMPORT_FIRMWARE) {
            if (result != RESULT_OK || data == null || data.getData() == null) return;
            android.net.Uri uri = data.getData();
            if (request == EXPORT_SYSTEM) {
                startBackup(() -> BackupService.startExportSystem(this, uri));
            } else if (request == IMPORT_SYSTEM) {
                confirmAndImportSystem(uri);
            } else if (request == EXPORT_FIRMWARE) {
                startBackup(() -> BackupService.startExportFirmware(this, uri));
            } else {
                startBackup(() -> BackupService.startImportFirmware(this, uri));
            }
            return;
        }
        InstallActivity.picked(this, request, result, data);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        WindowBrightness.apply(this);
        ui = new Ui(this);
        WHITE = ui.textPrimary;
        GREY = ui.textSecondary;
        GREEN = ui.ok;
        RED = ui.error;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        back = new TextView(this);
        back.setText("‹");
        back.setTextSize(34);
        back.setTextColor(GREEN);
        back.setPadding(dp(8), 0, dp(12), dp(4));
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> goBack());
        bar.addView(back);
        title = new TextView(this);
        title.setTextSize(28);
        title.setTextColor(WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);

        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        if (saved != null) {
            page = Page.valueOf(saved.getString("page", Page.MAIN.name()));
            textAsset = saved.getString("text");
        }
        if (Build.VERSION.SDK_INT >= 33) takeBack();
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page.name());
        out.putString("text", textAsset);
    }

    @android.annotation.TargetApi(33)
    private void takeBack() {
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {  // before Android 13
        goBack();
    }

    private void goBack() {
        switch (page) {
            case MAIN: finish(); return;
            case TEXT: go(Page.LICENSES); return;
            default: go(Page.MAIN);
        }
    }

    private void go(Page p) {
        page = p;
        hint = null;  // a choice's note belongs to the page it was made on
        render();
        scroll.scrollTo(0, 0);
    }

    private void render() {
        body.removeAllViews();
        updateDetail = logsDetail = gpuTestDetail = null;
        backupBar = null;
        backupProgressText = backupProgressDetail = null;
        switch (page) {
            case MAIN: main(); break;
            case ABOUT: about(); break;
            case LICENSES: licenses(); break;
            case TEXT: text(); break;
        }
    }

    // ---- the pages ----

    private void main() {
        title.setText(R.string.settings_title);
        LinearLayout g = group(null);
        updateDetail = row(g, getString(R.string.settings_update), getString(R.string.settings_version, version()), v -> checkUpdate());
        if (checking) updateDetail.setText(R.string.update_checking);
        g = group(getString(R.string.settings_device));
        Device current = Device.current(this);
        for (Device d : Device.listed()) {
            boolean now = d == current;
            String detail = d.system + " " + d.version + (now ? " · " + getString(R.string.settings_device_current) : "");
            row(g, d.name, detail, v -> { if (!now) switchTo(d); });
        }
        if (current.ios()) {
            row(g, getString(R.string.ipa_pick), getString(R.string.ipa_pick_detail, current.system),
                    v -> InstallActivity.pick(this));
            row(g, getString(R.string.ipa_history), getString(R.string.ipa_history_detail),
                    v -> { Installer.recover(this); InstallHistory.show(this); });
        }
        if (current == Device.PHONE && MainActivity.hasPip(this)) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            boolean on = prefs.getBoolean(MainActivity.PIP, false);
            ui.switchRow(g, getString(R.string.settings_pip),
                    getString(on ? R.string.settings_pip_on : R.string.settings_pip_off, current.words(current.kind)), on,
                    (button, checked) -> {
                        prefs.edit().putBoolean(MainActivity.PIP, checked).apply();
                        button.post(this::render);  // (not inside the switch's own callback)
                    });
        }
        if (current == Device.WATCH) {
            // On a wrist by default: a watch on its charger shows Nightstand mode when left alone.
            boolean on = BatteryLink.watchOnCharger(this);
            ui.switchRow(g, getString(R.string.settings_watch_charger),
                    getString(on ? R.string.settings_watch_charger_on : R.string.settings_watch_charger_off), on,
                    (button, checked) -> {
                        BatteryLink.setWatchOnCharger(this, checked);
                        button.post(this::render);
                    });
        }
        addBackupCard();
        if (current.ios()) {
            addSharedStorageCard();
        }
        if (current.ios() && AndroidAppBridge.isAvailable(this)) {
            addAndroidAppsCard();
        }
        if (Device.current(this) == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences(PhoneDisplay.PREFS, MODE_PRIVATE);
            PhoneDisplay display = new PhoneDisplay(prefs.getInt(PhoneDisplay.WIDTH, 390),
                    prefs.getInt(PhoneDisplay.SCALE, 3));
            LinearLayout screen = group(getString(R.string.phone_display));
            row(screen, getString(R.string.phone_zoom), getString(R.string.phone_points, display.points),
                    v -> chooseDisplay(prefs, display, true));
            row(screen, getString(R.string.phone_quality), display.scale + "× · " + display.mode(),
                    v -> chooseDisplay(prefs, display, false));
            // The default is worth knowing only while these still are; a choice just made says what it takes.
            ui.footer(screen, hint != null ? hint : getString(R.string.display_next_boot));
        }
        g = group(getString(R.string.panel_brightness));
        android.widget.SeekBar brightness = new android.widget.SeekBar(this);
        android.widget.Switch follow = WindowBrightness.controls(this, null, brightness);
        follow.setText(null);
        ui.controlRow(g, getString(R.string.panel_brightness_follow), null, follow, null);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        bar.leftMargin = bar.rightMargin = dp(16);
        bar.bottomMargin = dp(12);
        g.addView(brightness, bar);
        if (Gpu.hasHost(this)) {
            LinearLayout gpu = group(getString(R.string.settings_gpu_section));
            Gpu.DriverPreference driverPref = Gpu.DriverPreference.current(this);
            String driverLabel = driverPref == Gpu.DriverPreference.CUSTOM && Gpu.customDriverName(this) != null
                    ? Gpu.customDriverName(this) : getString(driverPref.label);
            String last = Gpu.lastActiveDriver(this);
            String driverDetail = last != null
                    ? getString(R.string.settings_gpu_driver_active, driverLabel, last) : driverLabel;
            if (Gpu.carriesShim(this)) {
                row(gpu, getString(R.string.settings_gpu_driver), driverDetail, v -> chooseGpuDriver(driverPref));
            }
            boolean showPanvk = Gpu.carriesPanvk(this) && (driverPref == Gpu.DriverPreference.PANVK
                    || (driverPref == Gpu.DriverPreference.AUTO && Gpu.isMaliDevice()));
            if (showPanvk) {
                Gpu.PanvkMode pMode = Gpu.PanvkMode.current(this);
                row(gpu, getString(R.string.settings_panvk_mode), getString(pMode.label),
                        v -> choosePanvkMode(pMode));
            }
            boolean showTurnip = Gpu.carriesTurnip(this) && (driverPref == Gpu.DriverPreference.TURNIP
                    || (driverPref == Gpu.DriverPreference.AUTO && !Gpu.isMaliDevice()));
            if (showTurnip) {
                Gpu.TurnipMode tMode = Gpu.TurnipMode.current(this);
                row(gpu, getString(R.string.settings_turnip_mode),
                        getString(R.string.settings_turnip_detail, getString(tMode.label)),
                        v -> chooseTurnipMode(tMode));
            }
            if (Gpu.carriesShim(this)) {
                String imported = Gpu.customDriverName(this);
                row(gpu, getString(R.string.settings_gpu_import),
                        imported != null ? getString(R.string.settings_gpu_import_current, imported)
                                : getString(R.string.settings_gpu_import_detail),
                        v -> pickCustomDriver());
                if (imported != null) {
                    row(gpu, getString(R.string.settings_gpu_clear_custom),
                            getString(R.string.settings_gpu_clear_custom_detail, imported),
                            v -> { Gpu.clearCustomDriver(this); render(); });
                }
            }
            gpuTestDetail = row(gpu, getString(R.string.settings_gpu_test),
                    getString(probingGpu ? R.string.settings_gpu_testing : R.string.settings_gpu_test_detail),
                    v -> testGpuDriver());
            if (current.ios() && !LauncherMode.isEnabled(this)) {
                boolean camOn = Gpu.isGuestCameraEnabled(this);
                ui.switchRow(gpu, getString(R.string.settings_guest_camera),
                        getString(camOn ? R.string.settings_guest_camera_on : R.string.settings_guest_camera_off),
                        camOn, (button, checked) -> {
                            Gpu.setGuestCameraEnabled(this, checked);
                            button.post(this::render);
                        });
            }
            ui.footer(gpu, Device.current(this).words(getString(R.string.settings_gpu_footer)));
        }
        if (Device.current(this) == Device.PHONE) {
            LinearLayout launcher = group(getString(R.string.launcher_section));
            boolean launcherOn = LauncherMode.isEnabled(this);
            ui.switchRow(launcher, getString(R.string.launcher_mode),
                    getString(launcherOn ? R.string.launcher_mode_on : R.string.launcher_mode_off), launcherOn,
                    (button, checked) -> {
                        LauncherMode.setEnabled(this, checked);
                        if (checked) AndroidAppBridge.ensureSettingsShortcut(this);
                        button.post(this::render);
                    });
            if (launcherOn) {
                boolean isDefault = LauncherMode.isDefaultHome(this);
                row(launcher, getString(R.string.launcher_set_home),
                        getString(isDefault ? R.string.launcher_set_home_active : R.string.launcher_set_home_choose),
                        v -> LauncherMode.openHomeSettings(this));
            }
            ui.footer(launcher, getString(R.string.launcher_footer));

            // The features of the running iOS, apart from how it is shown.
            LinearLayout guest = group(null);
            row(guest, getString(R.string.nav_title), getString(R.string.nav_detail), v -> {
                startActivity(new android.content.Intent(this, MainActivity.class)
                        .setAction(GuestQuickActions.ACTION)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
            });
            row(guest, getString(R.string.clip_title), getString(R.string.clip_detail), v -> GuestClipboard.menu(this));
        }
        g = group(null);
        row(g, getString(R.string.settings_feedback), getString(R.string.settings_feedback_detail), v -> feedback());
        logsDetail = row(g, getString(R.string.settings_logs), getString(R.string.settings_logs_detail), v -> shareLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        row(g, getString(R.string.diag_title), null, v -> diagnostics.show(this));
        row(g, getString(R.string.exit_title), getString(R.string.exit_detail), v -> ExitReport.preview(this));
        g = group(null);
        row(g, getString(R.string.settings_about), null, v -> go(Page.ABOUT));
        row(g, getString(R.string.settings_licenses), null, v -> go(Page.LICENSES));
    }

    private void addSharedStorageCard() {
        LinearLayout shared = group(getString(R.string.shared_section));
        boolean photoOn = SharedStorage.isPhotoSyncEnabled(this);
        int mediaCount = SharedStorage.syncedMediaCount(this);
        String photoDetail = photoOn
                ? (mediaCount > 0 ? getString(R.string.shared_photo_sync_on_count, mediaCount)
                        : getString(R.string.shared_photo_sync_on))
                : getString(R.string.shared_photo_sync_off);
        ui.switchRow(shared, getString(R.string.shared_photo_sync), photoDetail, photoOn,
                (button, checked) -> {
                    SharedStorage.setPhotoSyncEnabled(this, checked);
                    if (checked) SharedStorage.syncNowAsync(this, false);
                    button.post(this::render);
                });
        if (photoOn) {
            boolean heic = SharedStorage.isConvertHeicEnabled(this);
            ui.switchRow(shared, getString(R.string.shared_convert_heic),
                    getString(heic ? R.string.shared_convert_heic_on : R.string.shared_convert_heic_off), heic,
                    (button, checked) -> {
                        SharedStorage.setConvertHeicEnabled(this, checked);
                        button.post(this::render);
                    });
        }
        String folderName = SharedStorage.sharedFolderName(this);
        row(shared, getString(R.string.shared_folder),
                folderName != null ? getString(R.string.shared_folder_active, folderName)
                        : getString(R.string.shared_folder_detail),
                v -> pickSharedFolder());
        if (folderName != null) {
            row(shared, getString(R.string.shared_folder_clear),
                    getString(R.string.shared_folder_clear_detail, folderName),
                    v -> { SharedStorage.clearSharedFolder(this); render(); });
        }
        row(shared, getString(R.string.shared_send_to_ios), getString(R.string.shared_send_to_ios_detail),
                v -> pickFilesToSendToIos());
        int fileCount = SharedStorage.syncedFileCount(this);
        row(shared, getString(R.string.shared_sync_now),
                fileCount > 0 ? getString(R.string.shared_sync_now_count, mediaCount, fileCount)
                        : getString(R.string.shared_sync_now_detail),
                v -> SharedStorage.syncNowAsync(this, true));
        ui.footer(shared, getString(R.string.shared_footer));
    }

    private void pickSharedFolder() {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        launchPicker(i, PICK_SHARED_FOLDER);
    }

    private void pickFilesToSendToIos() {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launchPicker(i, PICK_IMPORT_FILES);
    }

    private void addAndroidAppsCard() {
        LinearLayout bridge = group(getString(R.string.bridge_section));
        int count = AndroidAppBridge.installedCount(this);
        String detail = count > 0
                ? getString(R.string.launcher_apps_detail_count, count)
                : getString(R.string.launcher_apps_detail);
        row(bridge, getString(R.string.launcher_apps), detail, v -> AndroidAppBridge.showPicker(this));
        row(bridge, getString(R.string.launcher_apps_quick), getString(R.string.launcher_apps_quick_detail),
                v -> AndroidAppBridge.showQuickAddPicker(this));
        row(bridge, getString(R.string.launcher_apps_rebuild), getString(R.string.launcher_apps_rebuild_detail),
                v -> AndroidAppBridge.rebuildInstalled(this));
        ui.footer(bridge, getString(R.string.bridge_footer));
    }

    private void addBackupCard() {
        LinearLayout backup = group(getString(R.string.backup_section));
        SystemBackup.Status s = SystemBackup.status;
        if (BackupService.running()) {
            wasBackupRunning = true;
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(16), dp(14), dp(16), dp(8));
            TextView opTitle = label(box, backupOpTitle(s.op), 16, WHITE);
            opTitle.setTypeface(Typeface.DEFAULT_BOLD);
            backupBar = ui.progress(box, dp(10));
            backupProgressText = label(box, "", 14, WHITE);
            backupProgressText.setPadding(0, dp(8), 0, 0);
            backupProgressDetail = label(box, "", 12, GREY);
            backupProgressDetail.setSingleLine(true);
            backupProgressDetail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            backup.addView(box);
            updateBackupProgress();
            row(backup, getString(android.R.string.cancel), getString(R.string.backup_cancel_detail),
                    v -> BackupService.cancel(this));
            mainHandler.removeCallbacks(backupPoll);
            mainHandler.postDelayed(backupPoll, 500);
            return;
        }
        if (s.phase == SystemBackup.Phase.DONE && s.op != null) {
            TextView banner = label(backup, getString(R.string.backup_done_banner, backupOpTitle(s.op)), 14, GREEN);
            banner.setPadding(dp(16), dp(12), dp(16), dp(8));
        } else if (s.phase == SystemBackup.Phase.FAILED && s.error != null) {
            TextView banner = label(backup, getString(R.string.backup_failed_banner, s.error), 14, RED);
            banner.setPadding(dp(16), dp(12), dp(16), dp(8));
        } else if (s.phase == SystemBackup.Phase.CANCELLED) {
            TextView banner = label(backup, getString(R.string.backup_cancelled_banner), 14, GREY);
            banner.setPadding(dp(16), dp(12), dp(16), dp(8));
        }
        if (Kernel.hasFirmware(this)) {
            row(backup, getString(R.string.backup_export_system), getString(R.string.backup_export_system_detail),
                    v -> pickExportSystem());
        }
        row(backup, getString(R.string.backup_import_system), getString(R.string.backup_import_system_detail),
                v -> pickImportSystem());
        if (FirmwareDownload.downloaded(this)) {
            row(backup, getString(R.string.backup_export_firmware), getString(R.string.backup_export_firmware_detail),
                    v -> pickExportFirmware());
        }
        row(backup, getString(R.string.backup_import_firmware), getString(R.string.backup_import_firmware_detail),
                v -> pickImportFirmware());
        ui.footer(backup, getString(R.string.backup_footer));
    }

    private void updateBackupProgress() {
        if (backupBar == null || backupProgressText == null || backupProgressDetail == null) return;
        SystemBackup.Status s = SystemBackup.status;
        boolean indet = s.phase == SystemBackup.Phase.SCANNING || s.phase == SystemBackup.Phase.VERIFYING
                || s.totalBytes <= 0;
        backupBar.setIndeterminate(indet);
        if (!indet) {
            int permille = (int) Math.min(1000, s.doneBytes * 1000 / s.totalBytes);
            backupBar.setProgress(permille);
            String line = Setup.bytes(s.doneBytes) + " / " + Setup.bytes(s.totalBytes) + " (" + (permille / 10) + "%)";
            if (s.speed > 0) line += " · " + Setup.bytes((long) s.speed) + "/s";
            backupProgressText.setText(line);
        } else if (s.phase == SystemBackup.Phase.SCANNING) {
            backupProgressText.setText(R.string.backup_scanning);
        } else if (s.phase == SystemBackup.Phase.VERIFYING) {
            backupProgressText.setText(R.string.backup_verifying);
        } else {
            backupProgressText.setText(Setup.bytes(s.doneBytes));
        }
        String det = s.detail != null ? s.detail : "";
        if (s.totalItems > 0) det = s.doneItems + "/" + s.totalItems + (det.isEmpty() ? "" : " · " + det);
        backupProgressDetail.setText(det);
    }

    private String backupOpTitle(SystemBackup.Operation op) {
        if (op == null) return getString(R.string.backup_section);
        switch (op) {
            case EXPORT_SYSTEM: return getString(R.string.backup_export_system);
            case IMPORT_SYSTEM: return getString(R.string.backup_import_system);
            case EXPORT_FIRMWARE: return getString(R.string.backup_export_firmware);
            case IMPORT_FIRMWARE: return getString(R.string.backup_import_firmware);
            default: return getString(R.string.backup_section);
        }
    }

    private boolean canStartBackup() {
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.backup_busy_download, android.widget.Toast.LENGTH_LONG).show();
            return false;
        }
        if (BackupService.running()) return false;
        return true;
    }

    private void pickExportSystem() {
        if (!canStartBackup()) return;
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("application/x-tar")
                .putExtra(android.content.Intent.EXTRA_TITLE, SystemBackup.defaultSystemArchiveName(this));
        launchPicker(i, EXPORT_SYSTEM);
    }

    private void pickImportSystem() {
        if (!canStartBackup()) return;
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        launchPicker(i, IMPORT_SYSTEM);
    }

    private void pickExportFirmware() {
        if (!canStartBackup()) return;
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        launchPicker(i, EXPORT_FIRMWARE);
    }

    private void pickImportFirmware() {
        if (!canStartBackup()) return;
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launchPicker(i, IMPORT_FIRMWARE);
    }

    private void launchPicker(android.content.Intent intent, int reqCode) {
        try {
            startActivityForResult(intent, reqCode);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, R.string.ipa_no_picker, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void confirmAndImportSystem(android.net.Uri uri) {
        if (!Kernel.hasFirmware(this)) {
            startBackup(() -> BackupService.startImportSystem(this, uri));
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.backup_import_confirm_title)
                .setMessage(R.string.backup_import_confirm_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.backup_import_confirm_ok,
                        (d, w) -> startBackup(() -> BackupService.startImportSystem(this, uri)))
                .show();
    }

    private void startBackup(Runnable starter) {
        if (!canStartBackup()) return;
        starter.run();
        wasBackupRunning = true;
        mainHandler.removeCallbacks(backupPoll);
        mainHandler.postDelayed(this::render, 120);
        mainHandler.postDelayed(backupPoll, 400);
    }

    private void chooseGpuDriver(Gpu.DriverPreference current) {
        java.util.List<Gpu.DriverPreference> options = new java.util.ArrayList<>();
        options.add(Gpu.DriverPreference.AUTO);
        if (Gpu.carriesPanvk(this)) options.add(Gpu.DriverPreference.PANVK);
        options.add(Gpu.DriverPreference.SYSTEM);
        if (Gpu.carriesTurnip(this)) options.add(Gpu.DriverPreference.TURNIP);
        if (Gpu.hasCustomDriver(this)) options.add(Gpu.DriverPreference.CUSTOM);
        String[] labels = new String[options.size()];
        int checked = 0;
        for (int i = 0; i < options.size(); i++) {
            Gpu.DriverPreference p = options.get(i);
            if (p == current) checked = i;
            labels[i] = p == Gpu.DriverPreference.CUSTOM && Gpu.customDriverName(this) != null
                    ? getString(p.label) + " (" + Gpu.customDriverName(this) + ")"
                    : getString(p.label);
        }
        ui.choose(getString(R.string.settings_gpu_driver), labels, checked, which -> {
            options.get(which).save(this);
            render();
        });
    }

    private void choosePanvkMode(Gpu.PanvkMode current) {
        Gpu.PanvkMode[] modes = Gpu.PanvkMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_panvk_mode), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    private void chooseTurnipMode(Gpu.TurnipMode current) {
        Gpu.TurnipMode[] modes = Gpu.TurnipMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_turnip_mode), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    private void pickCustomDriver() {
        android.content.Intent pick = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(pick, PICK_DRIVER);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, R.string.ipa_no_picker, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void importDriver(android.net.Uri uri) {
        android.widget.Toast.makeText(this, R.string.settings_gpu_importing, android.widget.Toast.LENGTH_SHORT).show();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String label = null;
            String err = null;
            try {
                label = Gpu.importCustomDriver(app, uri);
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final String okLabel = label;
            final String failErr = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (okLabel != null) {
                    android.widget.Toast.makeText(this, getString(R.string.settings_gpu_import_ok, okLabel),
                            android.widget.Toast.LENGTH_LONG).show();
                    render();
                } else {
                    android.widget.Toast.makeText(this, getString(R.string.settings_gpu_import_failed, failErr),
                            android.widget.Toast.LENGTH_LONG).show();
                }
            });
        }, "import-gpu-driver").start();
    }

    private void testGpuDriver() {
        if (probingGpu) return;
        probingGpu = true;
        if (gpuTestDetail != null) {
            gpuTestDetail.setText(R.string.settings_gpu_testing);
            gpuTestDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            Gpu.Probe outcome = Gpu.probe(app);
            String detail = Gpu.probeDetail(app, outcome);
            runOnUiThread(() -> {
                probingGpu = false;
                if (isFinishing() || isDestroyed()) return;
                render();
                new android.app.AlertDialog.Builder(this)
                        .setTitle(R.string.settings_gpu_test_title)
                        .setMessage(detail)
                        .setNeutralButton(R.string.gpu_copy, (d, w) -> {
                            android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("gpu-probe", detail));
                            android.widget.Toast.makeText(this, R.string.phantom_copied, android.widget.Toast.LENGTH_SHORT).show();
                        })
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        }, "gpu-probe-settings").start();
    }

    /**
     * Makes the app the other device: the one that runs is powered off, and the app opens
     * again as the other, at the guide's firmware step if that one has none yet. Not while a
     * firmware is downloaded or installed: that is the current device's.
     */
    private void switchTo(Device d) {
        if (DownloadService.running() || BackupService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.settings_device_switch, d.name))
                .setMessage(getString(R.string.settings_device_switch_detail, Device.current(this).name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        Kernel.switchTo(app, d);
                        runOnUiThread(() -> {
                            startActivity(new android.content.Intent(app, MainActivity.class)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
                            finish();
                        });
                    }, "switch device").start();
                })
                .show();
    }

    private void chooseDisplay(android.content.SharedPreferences prefs, PhoneDisplay current, boolean zoom) {
        int[] choices = zoom ? PhoneDisplay.WIDTHS : new int[]{2, 3};
        String[] labels = new String[choices.length];
        int checked = 0;
        for (int i = 0; i < choices.length; i++) {
            int n = choices[i];
            if (n == (zoom ? current.points : current.scale)) checked = i;
            PhoneDisplay mode = zoom ? new PhoneDisplay(n, current.scale) : new PhoneDisplay(current.points, n);
            labels[i] = zoom ? getString(R.string.phone_points, n) : n + "× · " + mode.mode();
        }
        ui.choose(getString(zoom ? R.string.phone_zoom : R.string.phone_quality), labels, checked, which -> {
            prefs.edit().putInt(zoom ? PhoneDisplay.WIDTH : PhoneDisplay.SCALE, choices[which]).apply();
            hint = getString(R.string.phone_next_boot);
            render();
        });
    }

    private void about() {
        title.setText(R.string.settings_about);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(0, dp(16), 0, dp(8));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        head.addView(icon, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView name = label(head, "iDroid", 24, WHITE);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0, dp(10), 0, 0);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        label(head, getString(R.string.settings_version, version()), 14, GREY).setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(head);

        paragraph(getString(R.string.about_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.about_site), "idroid.run", v -> UpdateCheck.open(this, SITE));
        row(g, getString(R.string.about_source), "github.com/" + UpdateCheck.REPO, v -> UpdateCheck.open(this, SOURCE));
        row(g, getString(R.string.about_releases), null, v -> UpdateCheck.open(this, SOURCE + "/releases"));
        paragraph(getString(R.string.about_firmware));
        paragraph(getString(R.string.about_trademark));
    }

    private void licenses() {
        title.setText(R.string.settings_licenses);
        paragraph(getString(R.string.licenses_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.licenses_gpl), "GPL-3.0-or-later", v -> showText("LICENSE"));
        if (hasAsset("NOTICES.txt"))
            row(g, getString(R.string.licenses_notices), null, v -> showText("NOTICES.txt"));

        g = group(getString(R.string.licenses_components));
        row(g, "reims-vgpu", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/reims-vgpu"));
        row(g, "metal2vulkan", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/metal2vulkan"));
        row(g, "Mesa PanVK (panvk-kbase-android)", "MIT, Mesa, GPL-2.0 WITH Linux-syscall-note",
                v -> UpdateCheck.open(this, "https://github.com/zenithblue-oss/panvk-kbase-android"));
        row(g, "go-apfs", "Apache-2.0", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-apfs"));
        row(g, "lzfse-cgo (LZFSE)", "MIT, BSD-3-Clause", v -> UpdateCheck.open(this, "https://github.com/blacktop/lzfse-cgo"));
        row(g, "go-plist", "BSD", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-plist"));
        row(g, "golang-lru", "MPL-2.0", v -> UpdateCheck.open(this, "https://github.com/hashicorp/golang-lru"));
        row(g, "Go", "BSD-3-Clause", v -> UpdateCheck.open(this, "https://go.dev/LICENSE"));
        row(g, getString(R.string.licenses_robot), "CC BY 3.0",
                v -> UpdateCheck.open(this, "https://developer.android.com/distribute/marketing-tools/brand-guidelines"));
    }

    private void showText(String asset) {
        textAsset = asset;
        go(Page.TEXT);
    }

    private void text() {
        title.setText("LICENSE".equals(textAsset) ? R.string.licenses_gpl : R.string.licenses_notices);
        TextView t = label(body, reflow(readAsset(textAsset)), 13, WHITE);
        t.setTextIsSelectable(true);
    }

    /**
     * A license file's lines, broken for a terminal's 80 columns, made into paragraphs that the
     * screen breaks: a line goes on the one before it unless it is blank, or indented (a
     * paragraph's or a section's start), or the one before is blank or a part's heading
     * ("== name", scripts/build-apk.sh).
     */
    static String reflow(String text) {
        StringBuilder out = new StringBuilder();
        String before = "";
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            boolean joins = !before.trim().isEmpty() && !line.trim().isEmpty() && !line.startsWith(" ")
                    && !line.startsWith("\t") && !line.startsWith("==") && !before.startsWith("==");
            if (joins) out.append(' ').append(line.trim());
            else out.append(out.length() > 0 ? "\n" : "").append(line.trim());
            before = line;
        }
        return out.toString();
    }

    // ---- what the rows do ----

    private void checkUpdate() {
        if (checking) return;
        checking = true;
        if (updateDetail != null) {
            updateDetail.setText(R.string.update_checking);
            updateDetail.setTextColor(GREY);
        }
        UpdateCheck.check(this, (newer, error) -> {
            checking = false;
            if (isFinishing() || isDestroyed()) return;
            if (updateDetail != null) {
                if (error != null) {
                    updateDetail.setText(getString(R.string.update_failed, error));
                    updateDetail.setTextColor(RED);
                } else if (newer == null) {
                    updateDetail.setText(getString(R.string.update_latest, version()));
                    updateDetail.setTextColor(GREEN);
                } else {
                    updateDetail.setText(getString(R.string.update_available, newer.version));
                    updateDetail.setTextColor(GREEN);
                }
            }
            if (newer != null) UpdateCheck.offer(this, newer, false);
        });
    }

    /** The logs in an archive (LogShare), made on a thread of its own, then the share sheet. */
    private void shareLogs() {
        if (collecting) return;
        collecting = true;
        if (logsDetail != null) {
            logsDetail.setText(R.string.logs_collecting);
            logsDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            java.io.File zip = null;
            String error = null;
            try {
                zip = LogShare.collect(app);
            } catch (IOException | RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            final java.io.File z = zip;
            final String err = error;
            runOnUiThread(() -> {
                collecting = false;
                if (isFinishing() || isDestroyed()) return;
                if (logsDetail != null) {
                    logsDetail.setText(z != null ? getString(R.string.settings_logs_detail) : getString(R.string.logs_failed, err));
                    logsDetail.setTextColor(z != null ? GREY : RED);
                }
                if (z != null) LogShare.share(this, z);
            });
        }, "logs").start();
    }

    /**
     * GitHub's chooser of what to open: the bug form (ISSUE_TEMPLATE/bug.yml), or Discussions
     * for a question or an idea. Not issues/new with a text, which opens a blank issue past the
     * form. The device's facts reach the report in the logs' device.txt.
     */
    private void feedback() {
        UpdateCheck.open(this, SOURCE + "/issues/new/choose");
    }

    /** This device and app, as a Markdown list: the logs' device.txt. */
    static String device(android.content.Context c) {
        StringBuilder s = new StringBuilder();
        s.append("- iDroid: ").append(UpdateCheck.currentVersion(c)).append('\n');
        s.append("- Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) s.append("- SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        else s.append("- Hardware: ").append(Build.HARDWARE).append('\n');
        s.append("- Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append("- ROM: ").append(Build.DISPLAY).append('\n');
        s.append("- Kernel: ").append(Setup.kernelRelease()).append('\n');
        s.append("- Memory: ").append(Setup.bytes(Setup.totalMemory(c))).append('\n');
        Setup.CpuCheck cpu = Setup.checkCpu();
        String missing = cpu.missingRequired;
        s.append("- CPU: ").append(missing == null ? "ok" : missing.isEmpty() ? "not arm64" : "missing " + missing)
                .append(cpu.emulated == null ? "" : ", in software: " + cpu.emulated).append('\n');
        s.append("- Setup: ").append(Setup.needed(c) ? "not done" : "done")
                .append(", firmware ").append(Kernel.hasFirmware(c) ? "installed" : "not installed").append('\n');
        String lastGpu = Gpu.lastActiveDriver(c);
        s.append("- GPU: pref=").append(Gpu.DriverPreference.current(c).name())
                .append(", panvk_mode=").append(Gpu.PanvkMode.current(c).name())
                .append(", last=").append(lastGpu != null ? lastGpu : "none")
                .append(", mali=").append(Gpu.isMaliDevice())
                .append(", camera=").append(Gpu.isGuestCameraEnabled(c) ? "on" : "off").append('\n');
        return s.toString();
    }

    private String version() {
        return UpdateCheck.currentVersion(this);
    }

    // ---- the pieces ----

    private int dp(float v) {
        return ui.dp(v);
    }

    private TextView label(LinearLayout parent, CharSequence s, float sp, int color) {
        return ui.label(parent, s, sp, color);
    }

    private void paragraph(CharSequence s) {
        ui.paragraph(body, s);
    }

    /** A card of rows, with a heading above it if one is given. */
    private LinearLayout group(String heading) {
        return ui.card(body, heading);
    }

    /** A row of a card: its label, a line under it if given (returned, to change), and a chevron. */
    private TextView row(LinearLayout group, String label, String detail, View.OnClickListener click) {
        return ui.row(group, label, detail, click);
    }

    private boolean hasAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return getString(R.string.licenses_missing, name);
        }
    }
}
