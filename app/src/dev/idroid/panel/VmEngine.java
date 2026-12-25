// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Spawns and controls the bundled static ARM64 {@code libqemu_aarch64.so} engine for running
 * Android ROM images (GSI/AOSP) and Linux ARM64 VMs.
 *
 * <p>Uses {@code -accel kvm} when available and enabled, otherwise rootless multi-threaded
 * ARM64 TCG ({@code -accel tcg,thread=multi,tb-size=256 -cpu max,pauth-impdef=on}), with
 * {@code virtio-gpu-pci} served over loopback VNC and QMP on a private Unix socket.
 */
final class VmEngine {
    private static final String TAG = "iDroidVm";
    private static final String EFI_ASSET = "vm/QEMU_EFI.fd.gz";
    private static final long EFI_SIZE = 64L * 1024L * 1024L;

    interface Listener {
        void onLogLine(String line);
        void onExited(int exitCode);
    }

    private final Context app;
    private final VmProfile profile;
    private final File vmDir;
    private final File qmpSocket;
    private final File serialLog;
    private final Listener listener;

    private volatile Process process;
    private volatile int vncPort;
    private volatile boolean usingKvm;
    private final StringBuilder logRing = new StringBuilder();

    VmEngine(Context context, VmProfile profile, Listener listener) {
        this.app = context.getApplicationContext();
        this.profile = profile;
        this.vmDir = VmStore.vmDir(app, profile.id);
        this.qmpSocket = new File(vmDir, "qmp.sock");
        this.serialLog = new File(vmDir, "serial.log");
        this.listener = listener;
    }

    int vncPort() { return vncPort; }
    boolean usingKvm() { return usingKvm; }
    boolean isRunning() {
        Process p = process;
        return p != null && p.isAlive();
    }

    String recentLogs() {
        synchronized (logRing) {
            return logRing.toString();
        }
    }

    File serialLogFile() {
        return serialLog;
    }

    /** Starts QEMU and returns the loopback VNC TCP port once the process has launched. */
    int start() throws IOException {
        File qemu = VmAccel.qemuBinary(app);
        if (!qemu.isFile() || !qemu.canExecute()) {
            throw new IOException(app.getString(R.string.vm_accel_missing));
        }

        VmAccel.Probe probe = VmAccel.probe(app);
        usingKvm = (profile.accelMode == VmProfile.AccelMode.KVM && probe.canUseKvm())
                || (profile.accelMode == VmProfile.AccelMode.AUTO && probe.canUseKvm());

        int port = pickFreeVncPort();
        int vncDisplay = port - 5900;
        vncPort = port;

        File resolv = writeResolvConf();
        qmpSocket.delete();
        if (serialLog.exists()) serialLog.delete();

        List<String> cmd = new ArrayList<>();
        cmd.add(qemu.getPath());
        cmd.add("-nodefaults");
        cmd.add("-M");
        cmd.add("virt,highmem=on");
        if (usingKvm) {
            cmd.add("-accel");
            cmd.add("kvm");
            cmd.add("-cpu");
            cmd.add("host");
        } else {
            cmd.add("-accel");
            cmd.add("tcg,thread=multi,tb-size=256");
            cmd.add("-cpu");
            // impdef PAC avoids expensive software QARMA5 hashing on every ARM64 function call.
            cmd.add("max,pauth-impdef=on");
        }
        cmd.add("-smp");
        cmd.add(String.valueOf(profile.cpuCores));
        cmd.add("-m");
        cmd.add(profile.ramMb + "M");

        if (profile.bootMode == VmProfile.BootMode.DIRECT_KERNEL && profile.hasKernel()) {
            cmd.add("-kernel");
            cmd.add(profile.kernelPath);
            if (profile.initrdPath != null && !profile.initrdPath.isEmpty() && new File(profile.initrdPath).isFile()) {
                cmd.add("-initrd");
                cmd.add(profile.initrdPath);
            }
            if (profile.cmdline != null && !profile.cmdline.trim().isEmpty()) {
                cmd.add("-append");
                cmd.add(profile.cmdline.trim());
            }
        } else {
            File efiCode = ensureEfiCode();
            File efiVars = ensureEfiVars();
            cmd.add("-drive");
            cmd.add("if=pflash,format=raw,readonly=on,file=" + efiCode.getPath());
            cmd.add("-drive");
            cmd.add("if=pflash,format=raw,file=" + efiVars.getPath());
        }

        // Display + input (virtio-gpu-pci + USB HID works in UEFI, Linux, and Android).
        cmd.add("-device");
        cmd.add("virtio-gpu-pci,xres=" + profile.displayWidth + ",yres=" + profile.displayHeight);
        cmd.add("-device");
        cmd.add("qemu-xhci,id=xhci");
        cmd.add("-device");
        cmd.add("usb-kbd,bus=xhci.0");
        cmd.add("-device");
        cmd.add("usb-tablet,bus=xhci.0");

        // Primary disk (system.img / root disk).
        if (profile.diskPath != null && !profile.diskPath.isEmpty() && new File(profile.diskPath).isFile()) {
            String fmt = resolveFormat(profile.diskPath, profile.diskFormat);
            cmd.add("-drive");
            cmd.add("if=none,id=hd0,file=" + profile.diskPath + ",format=" + fmt);
            cmd.add("-device");
            cmd.add("virtio-blk-pci,drive=hd0,bootindex=1");
        }

        // Secondary writable disk (e.g. Android userdata.img).
        if (profile.userdataPath != null && !profile.userdataPath.isEmpty() && new File(profile.userdataPath).isFile()) {
            cmd.add("-drive");
            cmd.add("if=none,id=hd1,file=" + profile.userdataPath + ",format=raw");
            cmd.add("-device");
            cmd.add("virtio-blk-pci,drive=hd1");
        }

        // Optional ISO installer.
        if (profile.isoPath != null && !profile.isoPath.isEmpty() && new File(profile.isoPath).isFile()) {
            cmd.add("-device");
            cmd.add("virtio-scsi-pci,id=scsi0");
            cmd.add("-drive");
            cmd.add("if=none,id=cd0,media=cdrom,readonly=on,file=" + profile.isoPath);
            cmd.add("-device");
            cmd.add("scsi-cd,drive=cd0,bus=scsi0.0,bootindex=2");
        }

        // Networking via SLIRP user-mode stack (no root required).
        cmd.add("-netdev");
        cmd.add("user,id=net0");
        cmd.add("-device");
        cmd.add("virtio-net-pci,netdev=net0");

        // RNG entropy source so Linux/Android boot doesn't stall waiting for random pool.
        cmd.add("-object");
        cmd.add("rng-random,filename=/dev/urandom,id=rng0");
        cmd.add("-device");
        cmd.add("virtio-rng-pci,rng=rng0");

        // Localhost VNC display + QMP control socket + serial log.
        cmd.add("-vnc");
        cmd.add("127.0.0.1:" + vncDisplay);
        cmd.add("-qmp");
        cmd.add("unix:" + qmpSocket.getPath() + ",server=on,wait=off");
        cmd.add("-serial");
        cmd.add("file:" + serialLog.getPath());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(vmDir);
        pb.redirectErrorStream(true);
        pb.environment().put("SLIRP_RESOLV_CONF", resolv.getPath());
        pb.environment().put("TMPDIR", vmDir.getPath());

        appendLog("Starting QEMU (" + (usingKvm ? "KVM" : "TCG MTTCG") + ") on VNC 127.0.0.1:" + port);
        Process p = pb.start();
        process = p;

        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = br.readLine()) != null; ) {
                    appendLog(line);
                }
            } catch (IOException ignored) { }
            int code = -1;
            try { code = p.waitFor(); } catch (InterruptedException ignored) { }
            appendLog("QEMU exited with code " + code);
            if (listener != null) listener.onExited(code);
        }, "qemu-log");
        reader.setDaemon(true);
        reader.start();

        return port;
    }

    void sendPowerDown() {
        if (!sendQmp("{\"execute\":\"system_powerdown\"}")) {
            stop();
        }
    }

    void sendReset() {
        sendQmp("{\"execute\":\"system_reset\"}");
    }

    void stop() {
        sendQmp("{\"execute\":\"quit\"}");
        Process p = process;
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                p.destroyForcibly();
            }
        }
    }

    private boolean sendQmp(String jsonCmd) {
        if (!qmpSocket.exists()) return false;
        try (LocalSocket sock = new LocalSocket()) {
            sock.connect(new LocalSocketAddress(qmpSocket.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            sock.setSoTimeout(1500);
            OutputStream out = sock.getOutputStream();
            out.write("{\"execute\":\"qmp_capabilities\"}\n".getBytes(StandardCharsets.UTF_8));
            out.write((jsonCmd + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            Log.d(TAG, "QMP command failed: " + e.getMessage());
            return false;
        }
    }

    private File ensureEfiCode() throws IOException {
        File dst = new File(VmStore.baseDir(app), "QEMU_EFI.fd");
        if (dst.isFile() && dst.length() == EFI_SIZE) return dst;
        File tmp = new File(dst.getPath() + ".tmp");
        try (InputStream raw = app.getAssets().open(EFI_ASSET);
             GZIPInputStream gz = new GZIPInputStream(raw);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[128 * 1024];
            long written = 0;
            for (int n; (n = gz.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                written += n;
            }
            out.flush();
            if (written < EFI_SIZE) {
                try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw")) {
                    raf.setLength(EFI_SIZE);
                }
            }
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) throw new IOException("Cannot finalize QEMU_EFI.fd");
        return dst;
    }

    private File ensureEfiVars() throws IOException {
        File vars = new File(vmDir, "OVMF_VARS.fd");
        if (!vars.isFile() || vars.length() != EFI_SIZE) {
            ImagePrep.createSparseRawDisk(vars, EFI_SIZE);
        }
        return vars;
    }

    private File writeResolvConf() throws IOException {
        Set<String> servers = new LinkedHashSet<>();
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            Network active = cm != null ? cm.getActiveNetwork() : null;
            LinkProperties lp = active != null ? cm.getLinkProperties(active) : null;
            if (lp != null) {
                for (InetAddress addr : lp.getDnsServers()) {
                    String host = addr.getHostAddress();
                    if (host != null && !host.contains(":")) servers.add(host);
                }
            }
        } catch (RuntimeException ignored) { }
        servers.add("1.1.1.1");
        servers.add("8.8.8.8");

        StringBuilder sb = new StringBuilder();
        for (String s : servers) sb.append("nameserver ").append(s).append('\n');
        File f = new File(vmDir, "resolv.conf");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    private static String resolveFormat(String path, String configured) {
        if ("qcow2".equals(configured) || "raw".equals(configured)) return configured;
        return path.toLowerCase(java.util.Locale.ROOT).endsWith(".qcow2") ? "qcow2" : "raw";
    }

    private static int pickFreeVncPort() throws IOException {
        for (int port = 5901; port <= 5999; port++) {
            try (ServerSocket ss = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                return ss.getLocalPort();
            } catch (IOException ignored) { }
        }
        throw new IOException("No free loopback VNC port available");
    }

    private void appendLog(String line) {
        synchronized (logRing) {
            logRing.append(line).append('\n');
            if (logRing.length() > 32768) {
                logRing.delete(0, logRing.length() - 24576);
            }
        }
        if (listener != null) listener.onLogLine(line);
    }
}
