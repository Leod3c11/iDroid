// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Configuration for one ARM64 virtual machine profile (either an Android ROM image or a Linux /
 * custom OS image). Stored as JSON in {@link VmStore}.
 */
final class VmProfile {
    enum Category { ANDROID_ROM, OTHER_OS }
    enum BootMode { UEFI, DIRECT_KERNEL }
    enum AccelMode { AUTO, KVM, TCG }

    final String id;
    String name;
    Category category;
    String diskPath;      // Primary disk (.img / .qcow2): Android system.img or OS root disk
    String userdataPath;  // Optional secondary writable disk (Android userdata.img)
    String isoPath;       // Optional installer CD-ROM (.iso)
    String kernelPath;    // Optional direct-boot ARM64 kernel (Image / vmlinuz)
    String initrdPath;    // Optional direct-boot ramdisk / initrd
    String cmdline;       // Kernel command line for DIRECT_KERNEL mode
    String diskFormat;    // "auto", "raw", or "qcow2"
    String detectedKind;  // Human-readable hint from ImagePrep (e.g. "Android ext4", "QCOW2", "GPT")
    BootMode bootMode;
    AccelMode accelMode;
    int ramMb;
    int cpuCores;
    int displayWidth;
    int displayHeight;
    long createdAt;

    VmProfile(String id, String name, Category category) {
        this.id = id;
        this.name = name;
        this.category = category;
        this.diskFormat = "auto";
        this.bootMode = BootMode.UEFI;
        this.accelMode = AccelMode.AUTO;
        if (category == Category.ANDROID_ROM) {
            this.ramMb = 3072;
            this.cpuCores = 4;
            this.displayWidth = 720;
            this.displayHeight = 1280;
            this.cmdline = "console=ttyAMA0 androidboot.hardware=ranchu androidboot.selinux=permissive "
                    + "root=/dev/vda rw rootwait init=/init";
        } else {
            this.ramMb = 2048;
            this.cpuCores = 4;
            this.displayWidth = 1280;
            this.displayHeight = 720;
            this.cmdline = "console=ttyAMA0 root=/dev/vda rw rootwait";
        }
        this.createdAt = System.currentTimeMillis();
    }

    boolean hasDiskOrIso() {
        return (diskPath != null && !diskPath.isEmpty()) || (isoPath != null && !isoPath.isEmpty());
    }

    boolean needsDirectKernel() {
        return bootMode == BootMode.DIRECT_KERNEL;
    }

    boolean hasKernel() {
        return kernelPath != null && !kernelPath.isEmpty() && new java.io.File(kernelPath).isFile();
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("category", category.name());
        if (diskPath != null) o.put("diskPath", diskPath);
        if (userdataPath != null) o.put("userdataPath", userdataPath);
        if (isoPath != null) o.put("isoPath", isoPath);
        if (kernelPath != null) o.put("kernelPath", kernelPath);
        if (initrdPath != null) o.put("initrdPath", initrdPath);
        if (cmdline != null) o.put("cmdline", cmdline);
        if (diskFormat != null) o.put("diskFormat", diskFormat);
        if (detectedKind != null) o.put("detectedKind", detectedKind);
        o.put("bootMode", bootMode.name());
        o.put("accelMode", accelMode.name());
        o.put("ramMb", ramMb);
        o.put("cpuCores", cpuCores);
        o.put("displayWidth", displayWidth);
        o.put("displayHeight", displayHeight);
        o.put("createdAt", createdAt);
        return o;
    }

    static VmProfile fromJson(JSONObject o) throws JSONException {
        String id = o.getString("id");
        String name = o.optString("name", "VM");
        Category cat = Category.OTHER_OS;
        try { cat = Category.valueOf(o.optString("category", "OTHER_OS")); } catch (IllegalArgumentException ignored) { }
        VmProfile p = new VmProfile(id, name, cat);
        p.diskPath = optNonEmpty(o, "diskPath");
        p.userdataPath = optNonEmpty(o, "userdataPath");
        p.isoPath = optNonEmpty(o, "isoPath");
        p.kernelPath = optNonEmpty(o, "kernelPath");
        p.initrdPath = optNonEmpty(o, "initrdPath");
        String cmd = o.optString("cmdline", "");
        if (!cmd.isEmpty()) p.cmdline = cmd;
        p.diskFormat = o.optString("diskFormat", "auto");
        p.detectedKind = optNonEmpty(o, "detectedKind");
        try { p.bootMode = BootMode.valueOf(o.optString("bootMode", "UEFI")); } catch (IllegalArgumentException ignored) { }
        try { p.accelMode = AccelMode.valueOf(o.optString("accelMode", "AUTO")); } catch (IllegalArgumentException ignored) { }
        p.ramMb = clamp(o.optInt("ramMb", p.ramMb), 512, 8192);
        p.cpuCores = clamp(o.optInt("cpuCores", p.cpuCores), 1, 8);
        p.displayWidth = clamp(o.optInt("displayWidth", p.displayWidth), 360, 2560);
        p.displayHeight = clamp(o.optInt("displayHeight", p.displayHeight), 360, 2560);
        p.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        return p;
    }

    private static String optNonEmpty(JSONObject o, String key) {
        String v = o.optString(key, "");
        return v.isEmpty() ? null : v;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
