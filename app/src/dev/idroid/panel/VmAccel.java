// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Method;

/**
 * Probes host virtualization capabilities for running ARM64 VMs (Android ROMs and Linux images):
 * <ul>
 *   <li>Direct {@code /dev/kvm} access (available on rooted or permissive kernels).</li>
 *   <li>Android Virtualization Framework (AVF / pKVM) hardware capability on Android 14+ via
 *       {@code android.system.virtualmachine.VirtualMachineManager} reflection, noting whether
 *       the privileged {@code MANAGE_VIRTUAL_MACHINE} permission is held.</li>
 *   <li>Bundled {@code libqemu_aarch64.so} availability for rootless QEMU ARM64 MTTCG fallback.</li>
 * </ul>
 */
final class VmAccel {
    static final String QEMU_LIB = "libqemu_aarch64.so";

    static final class Probe {
        final boolean qemuAvailable;
        final boolean kvmExists;
        final boolean kvmAccessible;
        final boolean avfPresent;
        final boolean avfHardwareSupported;
        final boolean avfPermitted;
        final int hostCores;
        final long hostRamMb;

        Probe(boolean qemuAvailable, boolean kvmExists, boolean kvmAccessible,
              boolean avfPresent, boolean avfHardwareSupported, boolean avfPermitted,
              int hostCores, long hostRamMb) {
            this.qemuAvailable = qemuAvailable;
            this.kvmExists = kvmExists;
            this.kvmAccessible = kvmAccessible;
            this.avfPresent = avfPresent;
            this.avfHardwareSupported = avfHardwareSupported;
            this.avfPermitted = avfPermitted;
            this.hostCores = hostCores;
            this.hostRamMb = hostRamMb;
        }

        boolean canUseKvm() {
            return kvmAccessible;
        }

        String summary(Context c) {
            if (!qemuAvailable) return c.getString(R.string.vm_accel_missing);
            if (kvmAccessible) return c.getString(R.string.vm_accel_kvm_ready);
            if (avfHardwareSupported) {
                return avfPermitted
                        ? c.getString(R.string.vm_accel_avf_ready)
                        : c.getString(R.string.vm_accel_avf_restricted);
            }
            if (kvmExists) return c.getString(R.string.vm_accel_kvm_denied);
            return c.getString(R.string.vm_accel_tcg_only);
        }
    }

    private VmAccel() { }

    static File qemuBinary(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, QEMU_LIB);
    }

    static Probe probe(Context c) {
        File qemu = qemuBinary(c);
        boolean qemuAvailable = qemu.isFile() && qemu.canExecute();

        File kvm = new File("/dev/kvm");
        boolean kvmExists = kvm.exists();
        boolean kvmAccessible = false;
        if (kvmExists) {
            try (FileInputStream in = new FileInputStream(kvm)) {
                kvmAccessible = true;
            } catch (IOException | SecurityException ignored) { }
        }

        boolean avfPresent = false;
        boolean avfHardwareSupported = false;
        boolean avfPermitted = false;
        if (Build.VERSION.SDK_INT >= 34) {
            avfPermitted = c.checkSelfPermission("android.permission.MANAGE_VIRTUAL_MACHINE")
                    == PackageManager.PERMISSION_GRANTED;
            try {
                Class<?> vmmClass = Class.forName("android.system.virtualmachine.VirtualMachineManager");
                Object vmm = c.getSystemService(vmmClass);
                if (vmm != null) {
                    avfPresent = true;
                    Method caps = vmmClass.getMethod("getCapabilities");
                    Object val = caps.invoke(vmm);
                    if (val instanceof Integer && ((Integer) val) != 0) {
                        avfHardwareSupported = true;
                    }
                }
            } catch (Throwable ignored) { }
        }

        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        long ramMb = Math.max(1024L, Setup.totalMemory(c) / (1024L * 1024L));
        return new Probe(qemuAvailable, kvmExists, kvmAccessible,
                avfPresent, avfHardwareSupported, avfPermitted, cores, ramMb);
    }
}
