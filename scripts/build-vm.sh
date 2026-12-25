#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds a self-contained static aarch64 qemu-system-aarch64 binary (packaged in the APK as
# lib/arm64-v8a/libqemu_aarch64.so) plus gzip-compressed EDK2 AAVMF UEFI firmware
# (assets/vm/QEMU_EFI.fd.gz) and license notices (build/vm/LICENSES.txt).
#
# Must run on an aarch64 Linux host (e.g. GitHub Actions ubuntu-24.04-arm), using Alpine 3.23's
# musl static toolchain inside Docker when invoked from a non-Alpine host.
set -eu

REPO=$(cd "$(dirname "$0")/.." && pwd)
QEMU_VER="10.2.4"
SLIRP_VER="4.8.0"

if [ "${1:-}" != "--inside-alpine" ]; then
  arch=$(uname -m)
  if [ "$arch" != "aarch64" ] && [ "$arch" != "arm64" ]; then
    echo "build-vm.sh: needs an aarch64 Linux host (got $arch)" >&2
    exit 1
  fi
  if [ ! -f /etc/alpine-release ]; then
    command -v docker >/dev/null || { echo "build-vm.sh: needs docker on non-Alpine hosts" >&2; exit 1; }
    exec docker run --rm \
      -v "$REPO:/src" \
      -w /src \
      -e "JOBS=${JOBS:-$(nproc)}" \
      alpine:3.23 sh scripts/build-vm.sh --inside-alpine
  fi
fi

JOBS="${JOBS:-$(nproc)}"
OUT="$REPO/build/vm"
WORK="/tmp/idroid-vm-build"
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK" "$OUT"

apk add --no-cache \
  build-base git ninja meson python3 py3-pip pkgconf perl bash flex bison curl tar xz gzip \
  linux-headers \
  glib-dev glib-static \
  pixman-dev pixman-static \
  zlib-dev zlib-static \
  pcre2-dev pcre2-static \
  libffi-dev \
  gettext-dev gettext-static \
  util-linux-dev util-linux-static \
  aavmf

# 1. Build static libslirp with SLIRP_RESOLV_CONF override so guest networking works on Android
#    (Android has no /etc/resolv.conf; VmEngine writes the phone's active DNS servers to a file
#    and points SLIRP_RESOLV_CONF at it).
cd "$WORK"
curl -fsSL "https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v${SLIRP_VER}/libslirp-v${SLIRP_VER}.tar.gz" \
  | tar -xz
cd "libslirp-v${SLIRP_VER}"
python3 -c '
p = "src/slirp.c"
s = open(p, "r", encoding="utf-8").read()
old = "#define RESOLV_CONF_PATH \"/etc/resolv.conf\""
new = """static inline const char *slirp_resolv_conf(void) {
    const char *p = getenv("SLIRP_RESOLV_CONF");
    return (p && p[0]) ? p : "/etc/resolv.conf";
}
#define RESOLV_CONF_PATH slirp_resolv_conf()"""
assert old in s, "RESOLV_CONF_PATH macro not found in libslirp"
open(p, "w", encoding="utf-8").write(s.replace(old, new, 1))
'
meson setup build \
  --prefix=/usr/local \
  --default-library=static \
  --buildtype=release \
  -Dstatic=true
ninja -C build -j "$JOBS" install
export PKG_CONFIG_PATH="/usr/local/lib/pkgconfig:/usr/local/lib64/pkgconfig:${PKG_CONFIG_PATH:-}"

# 2. Build static aarch64 qemu-system-aarch64 (TCG + KVM + VNC + VirtIO + SLIRP + internal FDT).
cd "$WORK"
curl -fsSL "https://download.qemu.org/qemu-${QEMU_VER}.tar.xz" | tar -xJ
cd "qemu-${QEMU_VER}"
mkdir -p build
cd build
../configure \
  --target-list=aarch64-softmmu \
  --static \
  --enable-tcg \
  --enable-kvm \
  --enable-vnc \
  --enable-slirp \
  --enable-fdt=internal \
  --disable-werror \
  --disable-docs \
  --disable-tools \
  --disable-guest-agent \
  --disable-user \
  --disable-gtk \
  --disable-sdl \
  --disable-curses \
  --disable-spice \
  --disable-opengl \
  --disable-virglrenderer \
  --disable-linux-io-uring \
  --disable-seccomp \
  --disable-cap-ng \
  --disable-numa \
  --disable-xen \
  --disable-brlapi \
  --disable-smartcard \
  --disable-usb-redir \
  --disable-libusb \
  --disable-vde \
  --disable-nettle \
  --disable-gcrypt \
  --disable-gnutls \
  --disable-capstone \
  --disable-pie \
  --disable-plugins \
  --extra-cflags="-O2" \
  --extra-ldflags="-static -no-pie -Wl,-z,max-page-size=16384"

ninja -j "$JOBS" qemu-system-aarch64
strip --strip-all qemu-system-aarch64
cp qemu-system-aarch64 "$OUT/libqemu_aarch64.so"
chmod 755 "$OUT/libqemu_aarch64.so"

# Verify it is truly static (no PT_INTERP / dynamic dependencies).
if readelf -l "$OUT/libqemu_aarch64.so" | grep -q 'INTERP'; then
  echo "build-vm.sh: error: libqemu_aarch64.so is not statically linked" >&2
  exit 1
fi

# 3. Package EDK2 AAVMF UEFI firmware (gzipped; ~64 MiB zero-padded raw -> ~1.2 MiB compressed).
EFI_SRC=""
for cand in \
  /usr/share/aavmf/QEMU_EFI.fd \
  /usr/share/AAVMF/AAVMF_CODE.fd \
  /usr/share/qemu/edk2-aarch64-code.fd \
  /usr/share/edk2/aarch64/QEMU_EFI.fd; do
  if [ -f "$cand" ]; then EFI_SRC="$cand"; break; fi
done
if [ -z "$EFI_SRC" ]; then
  EFI_SRC=$(find /usr/share -maxdepth 4 \( -name 'QEMU_EFI.fd' -o -name 'AAVMF_CODE.fd' -o -name 'edk2-aarch64-code.fd' \) 2>/dev/null | head -1 || true)
fi
if [ -z "$EFI_SRC" ] || [ ! -f "$EFI_SRC" ]; then
  echo "build-vm.sh: missing AAVMF UEFI firmware" >&2
  exit 1
fi
gzip -9 -c "$EFI_SRC" > "$OUT/QEMU_EFI.fd.gz"

# 4. Collect license notices for NOTICES.txt.
{
  echo "== QEMU ${QEMU_VER} (GPL-2.0-or-later)"
  cat "$WORK/qemu-${QEMU_VER}/COPYING"
  echo
  echo "== libslirp ${SLIRP_VER} (BSD-3-Clause)"
  cat "$WORK/libslirp-v${SLIRP_VER}/COPYRIGHT"
  echo
  echo "== EDK2 AAVMF UEFI Firmware (BSD-2-Clause-Patent)"
  echo "AAVMF (QEMU_EFI.fd) is distributed under the BSD-2-Clause-Patent license from the TianoCore EDK2 project (https://github.com/tianocore/edk2)."
  echo
} > "$OUT/LICENSES.txt"

ls -lh "$OUT/libqemu_aarch64.so" "$OUT/QEMU_EFI.fd.gz" "$OUT/LICENSES.txt"
