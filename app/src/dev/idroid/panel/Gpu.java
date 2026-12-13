// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Hardware rendering (gpu/README.md): the GPU's host, a process of this app beside iOS's.
 * The package carries it as three native libraries, the one place an app may execute a
 * file from: libgpuhost.so (gpu-host), libreims_vgpu.so (the library it holds the device
 * of) and libreims_vgpu_compile.so (the library's shader compile helper). iOS's side, the
 * Metal bundle, is among the package's assets and goes into the root at every boot, so
 * the two ends are always of one build.
 */
final class Gpu {
    private static final String TAG = "iDroid";
    /** The host's socket, in the abstract namespace: this app's processes alone may connect. */
    private static final String SOCKET = "@dev.idroid.panel.gpu";
    /** The Metal bundle: the phone's, the watch's, and macOS's (Contents/MacOS layout). */
    private static final String BUNDLE = "assets/gpu/reims-graphics.bundle/";
    private static final String WATCH_BUNDLE = "assets/gpu-watch/reims-graphics.bundle/";
    private static final String MAC_BUNDLE = "assets/gpu-mac/reims-graphics.bundle/";
    /** The GPU's host, as the package carries it. */
    static final String HOST = "libgpuhost.so";
    static final String[] PROGRAMS = {HOST, "libreims_vgpu_compile.so", "libidroidrelay.so"};

    private Gpu() { }

    /** Bundled Mesa Turnip (Adreno KGSL) and Mesa PanVK (ARM Mali kbase) drivers, plus the loader shim. */
    static final String TURNIP = "libvulkan_freedreno.so";
    static final String PANVK = "libvulkan_panfrost.so";
    private static final String SHIM = "libidroid_vulkan.so";
    /** Beside the root: the driver the last host that took a device had. */
    private static final String DRIVER = "gpu-driver";
    /** App-private directory storing a user-imported custom Vulkan ICD (.so). */
    private static final String CUSTOM_DIR = "gpu-custom";
    private static final String PREF_DRIVER = "gpu_driver_pref";
    private static final String PREF_CUSTOM_SO = "gpu_custom_so";
    private static final String PREF_CUSTOM_NAME = "gpu_custom_name";
    private static final String PREF_GUEST_CAMERA = "guest_camera_enabled";

    enum DriverPreference {
        AUTO(R.string.settings_gpu_driver_auto),
        PANVK(R.string.settings_gpu_driver_panvk),
        SYSTEM(R.string.settings_gpu_driver_system),
        TURNIP(R.string.settings_gpu_driver_turnip),
        CUSTOM(R.string.settings_gpu_driver_custom);

        final int label;

        DriverPreference(int label) { this.label = label; }

        static DriverPreference current(Context c) {
            String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE)
                    .getString(PREF_DRIVER, AUTO.name());
            try { return valueOf(saved); }
            catch (IllegalArgumentException e) { return AUTO; }
        }

        void save(Context c) {
            c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                    .putString(PREF_DRIVER, name()).apply();
        }
    }

    enum TurnipMode {
        SAFE(R.string.settings_turnip_safe, "TU_DEBUG=noubwc"),
        UBWC_HINT(R.string.settings_turnip_ubwc_hint, "TU_DEBUG=", "FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"),
        UBWC(R.string.settings_turnip_ubwc, "TU_DEBUG="),
        SYSMEM(R.string.settings_turnip_sysmem, "TU_DEBUG=sysmem,noubwc");

        private static final String PREF = "turnip_mode";
        final int label;
        private final String[] env;

        TurnipMode(int label, String... env) {
            this.label = label;
            this.env = env;
        }

        static TurnipMode current(Context c) {
            String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF, SAFE.name());
            try { return valueOf(saved); }
            catch (IllegalArgumentException e) { return SAFE; }
        }

        void save(Context c) {
            c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putString(PREF, name()).apply();
        }
    }

    /**
     * Mesa PanVK (ARM Mali / Immortalis kbase) runtime modes.
     * - FAST: zero-copy Android WSI via libadrenotools (automatically verified and retried with
     *   --driver-direct if the Android linker bypasses libadrenotools), Tiler OOM IR enabled,
     *   full VK_EXT_shader_tile_image + VK_EXT_attachment_feedback_loop_layout.
     * - DIRECT: explicit Direct ICD (--driver-direct) + Tiler OOM IR + shader_tile_image.
     * - SAFE_RENDERPASS: disables feedback_loop/tile_image so metal2vulkan uses the proven
     *   own-inputs VkRenderPass + rasterization_order path.
     * - DIRECT_SAFE: Direct ICD + own-inputs VkRenderPass.
     * - EXACT_COMPAT: Direct ICD + own-inputs VkRenderPass + exact BC decode + no Tiler IR.
     */
    enum PanvkMode {
        FAST(R.string.settings_panvk_fast, false, "PANVK_KBASE_TILER_IR=1"),
        DIRECT(R.string.settings_panvk_direct, true, "PANVK_KBASE_TILER_IR=1"),
        SAFE_RENDERPASS(R.string.settings_panvk_safe, false, "PANVK_KBASE_TILER_IR=1", "M2V_NO_FEEDBACK_LOOP=1"),
        DIRECT_SAFE(R.string.settings_panvk_direct_safe, true, "PANVK_KBASE_TILER_IR=1", "M2V_NO_FEEDBACK_LOOP=1"),
        EXACT_COMPAT(R.string.settings_panvk_exact, true, "M2V_NO_FEEDBACK_LOOP=1",
                "PANVK_KBASE_TILER_IR=0", "PANVK_BC_MODE=exact", "PANVK_BC_AFRC=0");

        private static final String PREF = "panvk_mode";
        final int label;
        final boolean direct;
        private final String[] env;

        PanvkMode(int label, boolean direct, String... env) {
            this.label = label;
            this.direct = direct;
            this.env = env;
        }

        static PanvkMode current(Context c) {
            String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF, FAST.name());
            try { return valueOf(saved); }
            catch (IllegalArgumentException e) { return FAST; }
        }

        void save(Context c) {
            c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putString(PREF, name()).apply();
        }
    }

    private enum DriverChoice {
        SYSTEM("system"),
        PANVK("panvk"),
        TURNIP("turnip"),
        CUSTOM("custom");

        final String key;
        DriverChoice(String key) { this.key = key; }
    }

    private static final class Attempt {
        final DriverChoice choice;
        final boolean forceDirect;

        Attempt(DriverChoice choice, boolean forceDirect) {
            this.choice = choice;
            this.forceDirect = forceDirect;
        }

        String label() {
            return choice.key + (forceDirect ? " (direct ICD)" : "");
        }
    }

    /** True when the device carries an ARM Mali/Immortalis GPU node or MediaTek Dimensity Mali SoC. */
    static boolean isMaliDevice() {
        if (new File("/dev/mali0").exists()) return true;
        String hw = (Build.HARDWARE != null ? Build.HARDWARE : "").toLowerCase(Locale.ROOT);
        if (hw.contains("mali") || hw.startsWith("mt6") || hw.startsWith("mt8")) return true;
        if (Build.VERSION.SDK_INT >= 31) {
            String soc = (Build.SOC_MODEL != null ? Build.SOC_MODEL : "").toLowerCase(Locale.ROOT);
            String mfr = (Build.SOC_MANUFACTURER != null ? Build.SOC_MANUFACTURER : "").toLowerCase(Locale.ROOT);
            if (mfr.contains("mediatek") || soc.startsWith("mt6") || soc.startsWith("mt8")) return true;
        }
        return false;
    }

    /**
     * MediaTek MT6899's Mali-G720 Android 17 gralloc buffers fail PanVK's
     * AHardwareBuffer import in the default display queue. Ask the allocator for
     * CPU-write-capable buffers on this exact platform; other Mali devices keep the
     * zero-copy allocation policy they already use.
     */
    private static boolean needsPanvkCpuWriteDisplay() {
        if (Build.VERSION.SDK_INT < 37 || !isMaliDevice()) return false;
        String soc = Build.SOC_MODEL == null ? "" : Build.SOC_MODEL.toLowerCase(Locale.ROOT);
        return soc.contains("mt6899");
    }

    static boolean hasHost(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, HOST).exists();
    }

    static boolean carriesShim(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, SHIM).exists();
    }

    static boolean carriesTurnip(Context c) {
        File libs = new File(c.getApplicationInfo().nativeLibraryDir);
        return new File(libs, TURNIP).exists() && new File(libs, SHIM).exists();
    }

    static boolean carriesPanvk(Context c) {
        File libs = new File(c.getApplicationInfo().nativeLibraryDir);
        return new File(libs, PANVK).exists() && new File(libs, SHIM).exists();
    }

    static File customDriverFile(Context c) {
        String file = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF_CUSTOM_SO, null);
        if (file == null || file.isEmpty() || file.contains("/") || file.contains("..")) return null;
        File f = new File(new File(c.getFilesDir(), CUSTOM_DIR), file);
        return f.isFile() && f.length() > 64 ? f : null;
    }

    static boolean hasCustomDriver(Context c) {
        return carriesShim(c) && customDriverFile(c) != null;
    }

    static String customDriverName(Context c) {
        File f = customDriverFile(c);
        if (f == null) return null;
        String name = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF_CUSTOM_NAME, null);
        return name != null && !name.isEmpty() ? name : f.getName();
    }

    static void clearCustomDriver(Context c) {
        File dir = new File(c.getFilesDir(), CUSTOM_DIR);
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        SharedPreferences prefs = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = prefs.edit().remove(PREF_CUSTOM_SO).remove(PREF_CUSTOM_NAME);
        if (DriverPreference.current(c) == DriverPreference.CUSTOM) ed.putString(PREF_DRIVER, DriverPreference.AUTO.name());
        ed.apply();
    }

    /**
     * Imports a custom arm64 Vulkan driver (.so or adrenotools/.adpkg .zip) into app-private
     * storage and selects DriverPreference.CUSTOM. Returns the display name of the imported driver.
     */
    static String importCustomDriver(Context c, Uri uri) throws IOException {
        if (uri == null) throw new IOException("No file selected");
        String sourceName = Installer.displayName(c, uri);
        if (sourceName == null || sourceName.trim().isEmpty()) sourceName = "custom_vulkan.so";
        byte[] raw;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open selected file");
            raw = readBounded(in, 96 << 20);
        }
        if (raw.length < 64) throw new IOException("Selected file is too small");

        byte[] elfBytes = null;
        String soName = null;
        String metaName = null;
        if (raw[0] == 'P' && raw[1] == 'K') {
            try (ZipInputStream zin = new ZipInputStream(new java.io.ByteArrayInputStream(raw))) {
                for (ZipEntry e; (e = zin.getNextEntry()) != null; ) {
                    if (e.isDirectory()) continue;
                    String entry = e.getName();
                    String base = entry.contains("/") ? entry.substring(entry.lastIndexOf('/') + 1) : entry;
                    if ("meta.json".equalsIgnoreCase(base)) {
                        byte[] meta = readBounded(zin, 65536);
                        try {
                            org.json.JSONObject obj = new org.json.JSONObject(new String(meta, StandardCharsets.UTF_8));
                            String n = obj.optString("name", "").trim();
                            String v = obj.optString("driverVersion", "").trim();
                            if (!n.isEmpty()) metaName = v.isEmpty() ? n : n + " (" + v + ")";
                        } catch (org.json.JSONException ignored) { }
                    } else if (base.endsWith(".so")) {
                        byte[] candidate = readBounded(zin, 96 << 20);
                        if (!isArm64Elf(candidate)) continue;
                        boolean preferred = base.toLowerCase(Locale.ROOT).contains("vulkan");
                        boolean currentPreferred = soName != null && soName.toLowerCase(Locale.ROOT).contains("vulkan");
                        if (elfBytes == null || (preferred && !currentPreferred)
                                || (preferred == currentPreferred && candidate.length > elfBytes.length)) {
                            elfBytes = candidate;
                            soName = base;
                        }
                    }
                }
            }
            if (elfBytes == null) throw new IOException("ZIP archive contains no arm64 Vulkan .so driver");
        } else if (isArm64Elf(raw)) {
            elfBytes = raw;
            soName = sourceName.endsWith(".so") ? sourceName : "libvulkan_custom.so";
        } else {
            throw new IOException("Not a valid arm64 ELF .so or driver ZIP package");
        }

        String safeName = soName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!safeName.endsWith(".so")) safeName += ".so";
        File dir = new File(c.getFilesDir(), CUSTOM_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create driver directory");
        File[] existing = dir.listFiles();
        if (existing != null) for (File old : existing) old.delete();
        File dst = new File(dir, safeName);
        File tmp = new File(dir, safeName + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(elfBytes);
        }
        tmp.setReadable(true, false);
        tmp.setExecutable(true, false);
        tmp.setWritable(false, false);
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("Cannot place driver file");
        }
        String label = metaName != null ? metaName : safeName;
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putString(PREF_CUSTOM_SO, safeName)
                .putString(PREF_CUSTOM_NAME, label)
                .putString(PREF_DRIVER, DriverPreference.CUSTOM.name())
                .apply();
        return label;
    }

    private static boolean isArm64Elf(byte[] b) {
        if (b == null || b.length < 20) return false;
        if (b[0] != 0x7f || b[1] != 'E' || b[2] != 'L' || b[3] != 'F') return false;
        if (b[4] != 2 || b[5] != 1) return false; // ELFCLASS64, little-endian
        int machine = (b[18] & 0xff) | ((b[19] & 0xff) << 8);
        return machine == 183; // EM_AARCH64
    }

    /**
     * Whether the guest camera provider + cameracaptured daemon should run.
     * Defaults to off on Mali devices where cameracaptured prewarms thousands of compute
     * pipelines at boot and contends with backboardd on the GPU; users can toggle it anytime.
     */
    static boolean isGuestCameraEnabled(Context c) {
        SharedPreferences prefs = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
        if (prefs.contains(PREF_GUEST_CAMERA)) return prefs.getBoolean(PREF_GUEST_CAMERA, false);
        return !isMaliDevice();
    }

    static void setGuestCameraEnabled(Context c, boolean enabled) {
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putBoolean(PREF_GUEST_CAMERA, enabled).apply();
    }

    /** Last recorded working driver key ("panvk", "turnip", "custom", "system"), or null. */
    static String lastActiveDriver(Context c) {
        List<String> lines = Kernel.lines(new File(Kernel.home(c), DRIVER));
        return lines.isEmpty() ? null : lines.get(0);
    }

    /**
     * Starts the host and returns ikernel's options for a boot that draws with it; none
     * where there is no host to start (a package built without it, a file `no-gpu` beside
     * the root, a GPU the library does not take): iOS then draws on the CPU.
     */
    static List<String> start(Context c, File home, PhoneDisplay display) {
        String libs = c.getApplicationInfo().nativeLibraryDir;
        File host = new File(libs, HOST);
        if (!host.exists() || new File(home, "no-gpu").exists()) return Collections.emptyList();
        File dir = new File(home, "gpu"), log = new File(home, "gpu-host.log");
        new File(dir, "tmp").mkdirs();
        try {
            Device device = Device.current(c);
            File bundleDst = new File(home, "root/System/Library/Extensions/reims-graphics.bundle");
            String bundleAsset = device == Device.WATCH ? WATCH_BUNDLE : device == Device.MAC ? MAC_BUNDLE : BUNDLE;
            if (!installBundle(c, bundleAsset, bundleDst)) {
                boolean hasMacBundle = device == Device.MAC
                        && new File(bundleDst, "Contents/MacOS/reims-graphics").exists();
                if (!hasMacBundle) return Collections.emptyList();
            }
            log.delete();
            boolean watch = Device.current(c) == Device.WATCH;
            boolean stuck = false;
            for (int pass = 0; pass < (watch ? 2 : 1) && !stuck; pass++)
            for (Attempt attempt : attempts(c, home)) {
                boolean small = pass == 1;
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driverArgs(c, attempt));
                if (attempt.choice == DriverChoice.PANVK && needsPanvkCpuWriteDisplay())
                    cmd.add("--display-cpu-write");
                List<String> flags = Kernel.lines(new File(home, "gpu-host.args"));
                if (flags.isEmpty()) cmd.add("-v"); else cmd.addAll(flags);
                if (device == Device.MAC) {
                    int[] geom = Device.macPanelGeometry(c);
                    Collections.addAll(cmd, "--mode", geom[0] + "x" + geom[1]);
                } else if (display != null) {
                    Collections.addAll(cmd, "--mode", display.mode());
                } else if (device != Device.WATCH) {
                    int[] panel = panel(home);
                    if (panel != null)
                        Collections.addAll(cmd, "--mode", panel[0] + "x" + panel[1]);
                }
                Collections.addAll(cmd, "--display", libs + "/libidroidrelay.so", SOCKET);
                long from = log.length();
                Process p = launch(cmd, dir, log, small);
                if (listens(p, log, from, SOCKET)) {
                    if (!attempt.forceDirect && !confirmedCustomDriver(log, from, attempt.choice)) {
                        Log.w(TAG, "GPU driver " + attempt.label()
                                + " did not intercept vendor HAL; retrying with Direct ICD");
                        boolean ended = end(p);
                        if (!ended) { stuck = true; break; }
                        continue;
                    }
                    Log.i(TAG, "the GPU's host is up (" + attempt.label()
                            + (small ? ", for the apps alone" : "") + ")");
                    remember(c, home, attempt.choice);
                    List<String> o = options(c, home);
                    if (small) Collections.addAll(o, "--gpu-not", "backboardd");
                    return o;
                }
                boolean ended = end(p);
                Log.w(TAG, "the GPU's host did not start with " + attempt.label());
                if (!ended) { stuck = true; break; }
            }
            Log.w(TAG, "no GPU's host (files/gpu-host.log): drawing on the CPU");
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "no GPU's host: drawing on the CPU", e);
        }
        return Collections.emptyList();
    }

    /** APPS: for the apps alone, the window server compositing on the CPU (the second pass of `start`). */
    enum Probe { YES, APPS, NO_HOST, REFUSED }

    /**
     * Can this device's GPU draw for iOS? Runs gpu-host on a dedicated probe socket with the
     * selected driver order and records the result to files/gpu-probe.log.
     */
    static Probe probe(Context c) {
        File host = new File(c.getApplicationInfo().nativeLibraryDir, HOST);
        if (!host.exists()) return Probe.NO_HOST;
        File home = Kernel.home(c);
        File dir = new File(home, "gpu"), log = new File(home, "gpu-probe.log");
        new File(dir, "tmp").mkdirs();
        log.delete();
        try {
            boolean watch = Device.current(c) == Device.WATCH;
            boolean stuck = false;
            for (int pass = 0; pass < (watch ? 2 : 1) && !stuck; pass++)
            for (Attempt attempt : attempts(c, null)) {
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driverArgs(c, attempt));
                Collections.addAll(cmd, "-v", SOCKET + "-probe");
                long from = log.length();
                Process p = launch(cmd, dir, log, pass == 1);
                boolean up = listens(p, log, from, SOCKET + "-probe");
                boolean matched = up && (attempt.forceDirect || confirmedCustomDriver(log, from, attempt.choice));
                boolean ended = end(p);
                if (matched) {
                    remember(c, home, attempt.choice);
                    return pass == 1 ? Probe.APPS : Probe.YES;
                }
                if (up && !matched) {
                    Log.w(TAG, "probe: " + attempt.label() + " fell back to vendor HAL; trying next");
                }
                if (!ended) { stuck = true; break; }
            }
            Log.w(TAG, "the GPU's host did not start (files/gpu-probe.log)");
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "the GPU's host did not start", e);
        }
        return Probe.REFUSED;
    }

    /**
     * Ordered list of driver attempts to try. For PanVK/custom drivers configured in adrenotools
     * mode, appends an immediate Direct ICD retry right after the adrenotools attempt so Android 17
     * linker-namespace changes never silently drop back to the vendor driver.
     */
    private static List<Attempt> attempts(Context c, File home) {
        DriverPreference pref = DriverPreference.current(c);
        List<DriverChoice> choices = new ArrayList<>();
        switch (pref) {
            case PANVK:
                if (carriesPanvk(c)) choices.add(DriverChoice.PANVK);
                choices.add(DriverChoice.SYSTEM);
                break;
            case TURNIP:
                if (carriesTurnip(c)) choices.add(DriverChoice.TURNIP);
                choices.add(DriverChoice.SYSTEM);
                break;
            case CUSTOM:
                if (hasCustomDriver(c)) choices.add(DriverChoice.CUSTOM);
                choices.add(DriverChoice.SYSTEM);
                break;
            case SYSTEM:
                choices.add(DriverChoice.SYSTEM);
                break;
            case AUTO:
            default:
                if (isMaliDevice() && carriesPanvk(c)) {
                    choices.add(DriverChoice.PANVK);
                    choices.add(DriverChoice.SYSTEM);
                } else {
                    boolean turnip = carriesTurnip(c);
                    boolean lastTurnip = turnip && home != null
                            && Kernel.lines(new File(home, DRIVER)).equals(Arrays.asList("turnip", stamp(c)));
                    choices.add(lastTurnip ? DriverChoice.TURNIP : DriverChoice.SYSTEM);
                    if (turnip) choices.add(lastTurnip ? DriverChoice.SYSTEM : DriverChoice.TURNIP);
                }
                break;
        }
        List<Attempt> out = new ArrayList<>();
        for (DriverChoice ch : choices) {
            if (ch == DriverChoice.PANVK) {
                PanvkMode mode = PanvkMode.current(c);
                if (mode.direct) {
                    out.add(new Attempt(ch, true));
                } else {
                    out.add(new Attempt(ch, false));
                    out.add(new Attempt(ch, true));
                }
            } else if (ch == DriverChoice.CUSTOM) {
                out.add(new Attempt(ch, false));
                out.add(new Attempt(ch, true));
            } else {
                out.add(new Attempt(ch, false));
            }
        }
        return out;
    }

    private static List<String> driverArgs(Context c, Attempt attempt) {
        List<String> o = new ArrayList<>();
        String libs = c.getApplicationInfo().nativeLibraryDir;
        switch (attempt.choice) {
            case SYSTEM:
                return o;
            case TURNIP:
                for (String env : TurnipMode.current(c).env) Collections.addAll(o, "--env", env);
                Collections.addAll(o, "--driver", libs + "/" + TURNIP);
                if (attempt.forceDirect) o.add("--driver-direct");
                return o;
            case PANVK:
                for (String env : PanvkMode.current(c).env) Collections.addAll(o, "--env", env);
                Collections.addAll(o, "--driver", libs + "/" + PANVK);
                if (attempt.forceDirect) o.add("--driver-direct");
                return o;
            case CUSTOM: {
                File f = customDriverFile(c);
                if (f != null) {
                    Collections.addAll(o, "--driver", f.getPath());
                    if (attempt.forceDirect) o.add("--driver-direct");
                }
                return o;
            }
        }
        return o;
    }

    /** Verifies via reims-vgpu's Vulkan device line that a custom driver actually intercepted Vulkan. */
    private static boolean confirmedCustomDriver(File log, long from, DriverChoice choice) {
        if (choice == DriverChoice.SYSTEM) return true;
        String slice = readSlice(log, from, 65536).toLowerCase(Locale.ROOT);
        int idx = slice.indexOf("reims-vgpu: vulkan device:");
        if (idx < 0) return true;
        int end = slice.indexOf('\n', idx);
        String line = end > idx ? slice.substring(idx, end) : slice.substring(idx);
        if (choice == DriverChoice.PANVK) return line.contains("panvk") || line.contains("mesa");
        if (choice == DriverChoice.TURNIP) return line.contains("turnip") || line.contains("freedreno") || line.contains("mesa");
        // For user-imported custom drivers, ensure we did not silently stay on a vendor driver when
        // libidroid_vulkan tried adrenotools; custom ARM/PanVK/Turnip builds carry Mesa/custom names.
        return !line.contains("driver arm ") || slice.contains("loaded as direct icd");
    }

    /** Records the driver that took the device, with this package's and this system's stamp. */
    private static void remember(Context c, File home, DriverChoice choice) {
        if (home == null) return;
        String record = choice.key + "\n" + stamp(c) + "\n";
        try (OutputStream out = new FileOutputStream(new File(home, DRIVER))) {
            out.write(record.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "cannot record the GPU's driver", e);
        }
    }

    /** This package's install (its last update) and this system's build, the drivers' both. */
    private static String stamp(Context c) {
        long installed = 0;
        try {
            installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            Log.w(TAG, "no package info", e);
        }
        return installed + " " + Build.FINGERPRINT;
    }

    /**
     * Ends a host that did not take the device, and waits for it, so that its socket is free for
     * the next: SIGTERM first, which ends a host that has not started at once (gpu-host.cpp,
     * exit_on_sigterm), then SIGKILL after 3 s, waited for 3 s more. False where it has not ended
     * then (inside a call to the GPU's driver, which a SIGKILL waits for): its socket may still be
     * taken, and the caller tries no other host, so that iOS boots on the CPU without waiting.
     */
    private static boolean end(Process p) throws InterruptedException {
        p.destroy();
        if (p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) return true;
        p.destroyForcibly();
        return p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** The host started in `dir`, its output added to `log`, its caches (compiled pipelines) under HOME. */
    private static Process launch(List<String> cmd, File dir, File log, boolean small) throws IOException {
        ProcessBuilder b = new ProcessBuilder(cmd)
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        b.environment().put("HOME", dir.getPath());
        if (small) b.environment().put("M2V_SMALL_FLOOR", "1");
        b.environment().put("M2V_SHIFT_TEXEL_OFFSET", "1");
        b.environment().put("TMPDIR", new File(dir, "tmp").getPath());
        return b.start();
    }

    /**
     * Whether the host listens on `socket` within 15 s, once it has its device, and is still
     * running then. A host that ends, even after saying it listens, or a driver the library
     * refuses (which it says, and then ends), is no. `from`: the log's length before the host
     * started, so that only its own output counts, however fast it comes.
     */
    private static boolean listens(Process p, File log, long from, String socket)
            throws InterruptedException {
        String ready = "gpu-host: listening on " + socket + "\n";
        for (int i = 0; i < 150; i++) {
            boolean said = says(log, from, ready);
            if (!p.isAlive()) return false;
            if (said) return true;
            Thread.sleep(100);
        }
        return false;
    }

    /**
     * The panel the guest draws, from the identity the firmware's preparation wrote
     * (kernel/identity.cpp), or null where there is none or it is the default's.
     */
    private static int[] panel(File home) {
        int w = 0, h = 0;
        for (String line : Kernel.lines(new File(home, "root/System/Library/Caches/idroid/identity"))) {
            try {
                if (line.startsWith("panel_width=")) w = Integer.parseInt(line.substring(12).trim());
                else if (line.startsWith("panel_height=")) h = Integer.parseInt(line.substring(13).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    /** The probe's own log, kept short enough to read and paste from setup or settings. */
    static String probeDetail(Context c, Probe outcome) {
        StringBuilder detail = new StringBuilder();
        if (outcome != Probe.NO_HOST) {
            File log = new File(Kernel.home(c), "gpu-probe.log");
            try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
                byte[] b = new byte[(int) Math.min(r.length(), 65536)];
                r.readFully(b);
                for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
                    line = line.trim();
                    if (!line.contains("the device is below the runtime floor: it lacks")
                            && !line.contains("the device is below the runtime's floor: it lacks")
                            && !line.startsWith("reims-vgpu: Vulkan device:")
                            && !line.startsWith("libidroid_vulkan:")
                            && !line.startsWith("gpu-host:")) continue;
                    int limit = Math.min(1024, 4096 - detail.length() - (detail.length() > 0 ? 1 : 0));
                    if (limit < 2) break;
                    if (detail.length() > 0) detail.append('\n');
                    detail.append(line.length() > limit ? line.substring(0, limit - 1) + "…" : line);
                    if (detail.length() >= 4096) break;
                }
            } catch (IOException e) {
                // A missing or unreadable log is a finding too, not another probe.
            }
        }
        return outcome.name() + "\n" + (detail.length() == 0
                ? c.getString(R.string.gpu_detail_missing) : detail.toString());
    }

    /** What scripts/boot-gpu.sh gives ikernel, and why, is said there. */
    private static List<String> options(Context c, File home) {
        List<String> o = new ArrayList<>();
        Collections.addAll(o, "--gpu", SOCKET);
        File cameraProvider = new File(home, "root/System/Library/MediaCapture/ISP.mediacapture");
        if (!cameraProvider.isFile() || LauncherMode.isEnabled(c) || !isGuestCameraEnabled(c))
            Collections.addAll(o, "--gpu-not", "cameracaptured");
        if (Device.current(c) != Device.MAC) {
            Collections.addAll(o, "--guest-env", "CA_DISABLE_PRECOMPILED_PIPELINES=1",
                    "--guest-env", "CA_DISABLE_COMPRESSED_CG_IMAGES=1");
        }
        Collections.addAll(o, "--guest-env", "RB_DISABLE_GPU=1",
                "--guest-env", "CA_DISABLE_COMPUTE_BLUR=1",
                "--guest-env", "CA_DISABLE_BACKDROP_COMPUTE=1");
        // iOS draws as often as this screen refreshes, up to the rate the system allows.
        float allowed = allowedRate(c, false);
        if (allowed >= 10) Collections.addAll(o, "--refresh", String.valueOf(Math.round(allowed)));
        return o;
    }

    /**
     * The rate the default display may refresh at: the highest mode at its current
     * resolution at or under the peak the system allows (`saver`: capped at 60 Hz,
     * which battery saver holds the panel to while it is on). 0 with no display.
     * `peak_refresh_rate` is a per-user System setting, read for this app's user,
     * and unset there is no known cap.
     */
    static float allowedRate(Context c, boolean saver) {
        float allowed = 0;
        Display d = c.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) return 0;
        float peak = Settings.System.getFloat(c.getContentResolver(), "peak_refresh_rate", 0);
        if (saver) peak = Math.min(peak == 0 ? 60 : peak, 60);
        float active = d.getMode().getRefreshRate();
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == d.getMode().getPhysicalWidth()
                    && m.getPhysicalHeight() == d.getMode().getPhysicalHeight()
                    && (peak == 0 || m.getRefreshRate() <= peak + 1))
                allowed = Math.max(allowed, m.getRefreshRate());
        if (allowed == 0) allowed = peak == 0 ? active : Math.min(active, peak);
        return allowed;
    }

    /** The bundle's files (those under `from` in the package) into `to`, where they differ; false where the package has none. */
    private static boolean installBundle(Context c, String from, File to) throws IOException {
        boolean any = false;
        try (ZipFile apk = new ZipFile(c.getApplicationInfo().sourceDir)) {
            for (Enumeration<? extends ZipEntry> all = apk.entries(); all.hasMoreElements(); ) {
                ZipEntry e = all.nextElement();
                if (e.isDirectory() || !e.getName().startsWith(from)) continue;
                any = true;
                File f = new File(to, e.getName().substring(from.length()));
                if (!f.getCanonicalPath().startsWith(to.getCanonicalPath() + File.separator)) continue;
                f.getParentFile().mkdirs();
                try (InputStream in = apk.getInputStream(e)) {
                    byte[] bytes = readAll(in);
                    if (f.exists() && f.length() == bytes.length && Arrays.equals(bytes, readAll(f))) continue;
                    File fresh = new File(f.getPath() + ".new");
                    try (OutputStream out = new FileOutputStream(fresh)) {
                        out.write(bytes);
                    }
                    if (!fresh.renameTo(f)) throw new IOException("cannot put " + f + " in place");
                }
            }
        }
        return any;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int total = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            total += n;
            if (total > maxBytes) throw new IOException("File exceeds " + (maxBytes >> 20) + " MiB limit");
            all.write(buf, 0, n);
        }
        return all.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) all.write(buf, 0, n);
        return all.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static String readSlice(File log, long from, int maxBytes) {
        try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
            r.seek(Math.min(from, r.length()));
            byte[] b = new byte[(int) Math.min(r.length() - r.getFilePointer(), maxBytes)];
            r.readFully(b);
            return new String(b, StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            return "";
        }
    }

    private static boolean says(File log, long from, String what) {
        return readSlice(log, from, 65536).contains(what);
    }
}
